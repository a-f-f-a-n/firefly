package com.firefly.mesh

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.firefly.mesh.data.RoomStorageBridge
import com.firefly.mesh.data.StorageMaintenance
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.ConversationEntity
import com.firefly.mesh.data.db.DeliveryReceiptEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.MessageEntity
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.OutgoingQueueEntity
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.data.db.ProfileEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import com.firefly.mesh.data.db.SeenMessageEntity
import com.firefly.mesh.nativebridge.DeliveredMessageDto
import com.firefly.mesh.nativebridge.OutgoingRecordDto
import com.firefly.mesh.nativebridge.PeerRecordDto
import com.firefly.mesh.nativebridge.ReceiptRecordDto
import com.firefly.mesh.nativebridge.RelayRecordDto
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FireflyDatabaseTest {

    private lateinit var db: FireflyDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            FireflyDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun allTenTablesCrudAndClearAllTables() = runTest {
        db.profileDao().upsert(
            ProfileEntity("p1", "Alice", ByteArray(32), ByteArray(16), ByteArray(12),
                ByteArray(32), ByteArray(16), ByteArray(12), false, true, 1000L)
        )
        db.contactDao().upsert(
            ContactEntity("c1", "Bob", ByteArray(32), ByteArray(32), "12345 67890", true, false, 1000L)
        )
        db.conversationDao().upsert(
            ConversationEntity("conv1", "c1", "Bob", "hi", 1000L, 1)
        )
        db.messageDao().upsert(
            MessageEntity("m1", "conv1", "p1", "c1", "hi", true, 0, 0, 1000L, 0L, 5000L, 1L)
        )
        db.outgoingQueueDao().upsert(
            OutgoingQueueEntity("m1", "c1", byteArrayOf(1, 2, 3), 1, 1000L, 5000L, 8, false, "", 1L, "r1,r2")
        )
        db.relayQueueDao().upsert(
            RelayQueueEntity("m2", "s1", "r1", "p0", byteArrayOf(4, 5, 6, 7), 4L, 1000L, 5000L, 1, 8, "p0")
        )
        db.seenMessageDao().upsert(SeenMessageEntity("m1", 5000L, 1000L))
        db.peerDao().upsert(PeerEntity("r1", "Relay1", -60, true, true, 1000L))
        db.deliveryReceiptDao().insert(
            DeliveryReceiptEntity(ackedMessageId = "m1", fromDeviceId = "c1", receivedAtMs = 2000L, observedHopCount = 1, isRead = false)
        )
        db.networkEventDao().insert(
            NetworkEventEntity(timestampMs = 1000L, category = "test", detail = "ok", peerId = "r1", messageId = "m1")
        )

        assertNotNull(db.profileDao().getProfileSync())
        assertEquals(1, db.contactDao().listContactsSync().size)
        assertEquals(1, db.conversationDao().countSync())
        assertEquals(1, db.messageDao().countSync())
        assertEquals(1, db.outgoingQueueDao().listAllSync().size)
        assertEquals(4L, db.relayQueueDao().totalRelayBytes())
        assertEquals(1L, db.seenMessageDao().count())
        assertEquals(1, db.peerDao().listPeersSync().size)
        assertEquals(1, db.deliveryReceiptDao().listAllSync().size)
        assertEquals(1, db.networkEventDao().listAllSync().size)

        db.clearAllTables()
        assertNull(db.profileDao().getProfileSync())
        assertEquals(0, db.contactDao().listContactsSync().size)
        assertEquals(0L, db.relayQueueDao().totalRelayBytes())
        assertEquals(0L, db.seenMessageDao().count())
    }

    @Test
    fun storageMaintenanceRecoversSendingAndPurgesExpired() = runTest {
        db.outgoingQueueDao().upsert(
            OutgoingQueueEntity("sending_live", "c1", byteArrayOf(1), 1, 1000L, 9000L, 8, false, "", 1L, "")
        )
        db.outgoingQueueDao().upsert(
            OutgoingQueueEntity("sending_exp", "c1", byteArrayOf(2), 1, 1000L, 4000L, 8, false, "", 2L, "")
        )
        db.relayQueueDao().upsert(
            RelayQueueEntity("relay_exp", "s1", "r1", "p0", byteArrayOf(1, 2), 2L, 1000L, 4000L, 0, 8, "")
        )
        db.relayQueueDao().upsert(
            RelayQueueEntity("relay_live", "s1", "r1", "p0", byteArrayOf(3, 4), 2L, 1000L, 9000L, 0, 8, "")
        )
        db.seenMessageDao().upsert(SeenMessageEntity("seen_exp", 4000L, 1000L))
        db.seenMessageDao().upsert(SeenMessageEntity("seen_live", 9000L, 1000L))

        StorageMaintenance(db).recoverAndPurge(nowMs = 5000L)

        assertEquals(0, db.outgoingQueueDao().getByIdSync("sending_live")?.state) // Queued
        assertEquals(5, db.outgoingQueueDao().getByIdSync("sending_exp")?.state)  // Expired
        assertNull(db.relayQueueDao().getByIdSync("relay_exp"))
        assertNotNull(db.relayQueueDao().getByIdSync("relay_live"))
        assertEquals(1L, db.seenMessageDao().count())
    }

    @Test
    fun roomStorageBridgeOperationsRoundTrip() {
        val bridge = RoomStorageBridge(db)
        assertTrue(bridge.upsertContact("c1", ByteArray(32) { 1 }, ByteArray(32) { 2 }, "Bob", true, false))
        assertEquals("Bob", bridge.getContact("c1")?.displayName)
        assertEquals(1, bridge.listContacts().size)

        val out = OutgoingRecordDto("m1", "c1", byteArrayOf(9, 8), 0, 100L, 5000L, 8, false, "", 1L, arrayOf("p1", "p2"))
        assertTrue(bridge.upsertOutgoing(out))
        assertArrayEquals(arrayOf("p1", "p2"), bridge.getOutgoing("m1")?.forwardedPeers)

        val relay = RelayRecordDto("r1", "s1", "d1", "p1", byteArrayOf(1, 2, 3), 3L, 100L, 5000L, 1, 8, arrayOf("p2"))
        assertTrue(bridge.upsertRelay(relay))
        assertEquals(3L, bridge.totalRelayBytes())
        assertTrue(bridge.removeRelay("r1"))
        assertEquals(0L, bridge.totalRelayBytes())

        assertTrue(bridge.markMessageSeen("s1", 2000L, 100L))
        assertTrue(bridge.markMessageSeen("s2", 9000L, 200L))
        assertTrue(bridge.hasSeenMessage("s1"))
        assertEquals(1L, bridge.purgeExpiredSeen(3000L))
        assertTrue(bridge.evictOldestSeen())
        assertFalse(bridge.hasSeenMessage("s2"))

        assertTrue(bridge.saveReceivedMessage(DeliveredMessageDto("dm1", "c1", "me", "hi", 100L, 200L, 1, 1L)))
        assertEquals("hi", bridge.getReceivedMessage("dm1")?.textBody)
        assertTrue(bridge.saveReceipt(ReceiptRecordDto("m1", "c1", 250L, 1, false)))
        assertEquals(1, bridge.listReceipts().size)
        assertTrue(bridge.upsertPeer(PeerRecordDto("p1", "Peer1", -55, true, true, 300L)))
        assertEquals(-55, bridge.getPeer("p1")?.rssiDbm)
        assertTrue(bridge.appendNetworkEvent(400L, "info", "ok", "p1", "m1"))
        assertEquals(1, bridge.listNetworkEvents().size)

        bridge.clearAll()
        assertEquals(0, bridge.listContacts().size)
        assertEquals(0, bridge.listNetworkEvents().size)
    }
}
