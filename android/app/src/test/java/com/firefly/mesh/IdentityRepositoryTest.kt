package com.firefly.mesh

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.nativebridge.FireflyCoreBridge
import com.firefly.mesh.nativebridge.NativeIdentity
import com.firefly.mesh.qr.ContactQrCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdentityRepositoryTest {

    private class FakeCoreBridge : FireflyCoreBridge {
        private var counter = 1

        override fun generateIdentity(): NativeIdentity {
            val seed = counter++
            val signPk = ByteArray(32) { (it + seed).toByte() }
            val signSk = ByteArray(64) { (it + seed + 10).toByte() }
            val boxPk = ByteArray(32) { (it + seed + 50).toByte() }
            val boxSk = ByteArray(32) { (it + seed + 90).toByte() }
            return NativeIdentity(
                deviceId = deriveDeviceId(signPk, boxPk),
                signPublicKey = signPk,
                signSecretKey = signSk,
                boxPublicKey = boxPk,
                boxSecretKey = boxSk
            )
        }

        override fun deriveDeviceId(signPublicKey: ByteArray, boxPublicKey: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(signPublicKey)
            md.update(boxPublicKey)
            return md.digest().take(16).joinToString("") { "%02x".format(it) }
        }

        override fun computeSafetyNumber(
            aSignPk: ByteArray,
            aBoxPk: ByteArray,
            bSignPk: ByteArray,
            bBoxPk: ByteArray
        ): String = "11111 22222 33333 44444 55555 66666 77777 88888 99999 00000 12345 67890"

        override fun generateUuidV4(): String = UUID.randomUUID().toString()
    }

    private lateinit var db: FireflyDatabase
    private lateinit var wrapper: InMemoryAesGcmKeyWrapper
    private lateinit var core: FakeCoreBridge
    private lateinit var repo: IdentityRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            FireflyDatabase::class.java
        ).allowMainThreadQueries().build()
        wrapper = InMemoryAesGcmKeyWrapper()
        core = FakeCoreBridge()
        repo = IdentityRepository(db, wrapper, core)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun createWrapUnwrapContactLifecycleAndAccountWipe() = runTest {
        val profile = repo.createOfflineIdentity(
            username = "Alice",
            relayEnabled = false,
            discoverable = true
        )
        assertEquals("Alice", profile.username)
        assertFalse(profile.relayEnabled)
        assertTrue(profile.discoverable)

        // Persisted secret keys must be encrypted ciphertext, not raw secret bytes.
        val expectedSignSk = ByteArray(64) { (it + 1 + 10).toByte() }
        val expectedBoxSk = ByteArray(32) { (it + 1 + 90).toByte() }
        assertFalse(profile.signSecretCiphertext.contentEquals(expectedSignSk))
        assertFalse(profile.boxSecretCiphertext.contentEquals(expectedBoxSk))

        val unwrapped = repo.loadUnwrappedIdentity()
        assertNotNull(unwrapped)
        assertArrayEquals(expectedSignSk, unwrapped!!.signSecretKey)
        assertArrayEquals(expectedBoxSk, unwrapped.boxSecretKey)

        // Update relay preference.
        repo.updateRelayPreference(relayEnabled = true, discoverable = false)
        val updated = repo.profileFlow.first()
        assertTrue(updated!!.relayEnabled)
        assertFalse(updated.discoverable)

        // Add contact from QR (second fake identity).
        val bob = core.generateIdentity()
        val bobQr = ContactQrCodec.encode(bob.deviceId, "Bob", bob.signPublicKey, bob.boxPublicKey)
        val added = repo.addContactFromQr(bobQr)
        assertTrue(added.isSuccess)
        assertEquals("Bob", added.getOrThrow().displayName)
        assertFalse(added.getOrThrow().verified)

        // Reject adding self via QR.
        val selfQr = ContactQrCodec.encode(
            profile.deviceId, profile.username, profile.signPublicKey, profile.boxPublicKey
        )
        assertTrue(repo.addContactFromQr(selfQr).isFailure)

        // Verify, block, check table counts, and remove.
        repo.setContactVerified(bob.deviceId, true)
        repo.setContactBlocked(bob.deviceId, true)
        val bobRow = repo.contactsFlow.first().single()
        assertTrue(bobRow.verified)
        assertTrue(bobRow.blocked)

        val counts = repo.getTableCounts()
        assertEquals(10, counts.size)
        assertEquals(1, counts["profiles"])
        assertEquals(1, counts["contacts"])

        repo.removeContact(bob.deviceId)
        assertTrue(repo.contactsFlow.first().isEmpty())

        // Full local account deletion wipes DB and key material.
        repo.deleteLocalAccount()
        assertNull(repo.profileFlow.first())
        assertEquals(0, repo.getTableCounts()["profiles"])
    }
}
