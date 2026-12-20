package com.firefly.mesh

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.firefly.mesh.data.GroupRepository
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.GroupMessageEntity
import com.firefly.mesh.data.db.ProfileEntity
import com.firefly.mesh.qr.GroupQrCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.SecureRandom

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupQrAndRepositoryTest {

    private lateinit var db: FireflyDatabase
    private lateinit var wrapper: InMemoryAesGcmKeyWrapper
    private lateinit var repo: GroupRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            FireflyDatabase::class.java
        ).allowMainThreadQueries().build()
        wrapper = InMemoryAesGcmKeyWrapper()
        repo = GroupRepository(db, wrapper)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun groupQrCodecRoundTripAndValidation() {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val uri = GroupQrCodec.encode("grp-123", "Trail Crew 🏕️", epoch = 2, groupKey = key, creatorDeviceId = "alice01")
        val decoded = GroupQrCodec.decode(uri)
        assertTrue(decoded.isSuccess)
        val parsed = decoded.getOrThrow()
        assertEquals("grp-123", parsed.groupId)
        assertEquals("Trail Crew 🏕️", parsed.name)
        assertEquals(2, parsed.epoch)
        assertEquals("alice01", parsed.creatorDeviceId)
        assertArrayEquals(key, parsed.groupKey)

        assertTrue(GroupQrCodec.decode("https://bad.example").isFailure)
        assertTrue(GroupQrCodec.decode("firefly://group/v1?gid=g&n=X&e=0&k=AAAA&c=a").isFailure)
    }

    @Test
    fun groupLifecycleWrappedKeysOrderingSyncRotationAndLeave() = runTest {
        db.profileDao().upsert(
            ProfileEntity("alice_id", "Alice", ByteArray(32), ByteArray(16), ByteArray(12),
                ByteArray(32), ByteArray(16), ByteArray(12), true, true, 1_000L)
        )
        val bob = ContactEntity("bob_id", "Bob", ByteArray(32), ByteArray(32), "11111", true, false, 1_000L)
        val carol = ContactEntity("carol_id", "Carol", ByteArray(32), ByteArray(32), "22222", true, false, 1_000L)

        val group = repo.createGroup("Basecamp", listOf(bob))
        assertEquals(1, group.epoch)
        assertEquals(32 + 16, group.wrappedKeyCiphertext.size) // AES-GCM 16B tag appended

        repo.inviteMember(group.groupId, carol)
        assertEquals(3, repo.observeMembers(group.groupId).first().size)

        val inviteQr = repo.buildGroupInviteQr(group.groupId).getOrThrow()
        val parsedQr = GroupQrCodec.decode(inviteQr).getOrThrow()
        assertEquals(group.groupId, parsedQr.groupId)
        assertEquals(32, parsedQr.groupKey.size)

        // Send messages and verify Lamport clock increments.
        val m1 = repo.sendGroupMessage(group.groupId, "First").getOrThrow()
        val m2 = repo.sendGroupMessage(group.groupId, "Second").getOrThrow()
        assertTrue(m2.lamportClock > m1.lamportClock)

        // Ingest synced messages (with 1 duplicate and 1 out-of-order clock).
        val inserted = repo.ingestSyncedMessages(
            group.groupId,
            listOf(
                m1, // duplicate
                GroupMessageEntity("sync-1", group.groupId, "bob_id", "Bob", 1, 1, 1, "Bob early", 0, 500L, 1_500L),
                GroupMessageEntity("sync-2", group.groupId, "carol_id", "Carol", 1, 1, 10, "Carol late", 0, 2_000L, 2_100L)
            )
        )
        assertEquals(2, inserted)
        val ordered = repo.observeMessages(group.groupId).first()
        assertEquals(4, ordered.size)
        assertEquals("sync-2", ordered.last().messageId)

        // Remove member rotates epoch key cleanly.
        val oldCiphertext = db.groupDao().getGroup(group.groupId)!!.wrappedKeyCiphertext.clone()
        repo.removeMemberAndRotateKey(group.groupId, "bob_id")
        val rotated = db.groupDao().getGroup(group.groupId)!!
        assertEquals(2, rotated.epoch)
        assertFalse(rotated.wrappedKeyCiphertext.contentEquals(oldCiphertext))
        assertEquals(2, repo.observeMembers(group.groupId).first().size)

        // Leave group deletes group state completely.
        repo.leaveGroup(group.groupId)
        assertNull(db.groupDao().getGroup(group.groupId))
        assertTrue(repo.observeMessages(group.groupId).first().isEmpty())
    }
}
