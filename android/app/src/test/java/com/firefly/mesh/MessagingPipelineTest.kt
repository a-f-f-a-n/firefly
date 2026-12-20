package com.firefly.mesh

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.MessagingRepository
import com.firefly.mesh.data.db.DeliveryReceiptEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.OutgoingQueueEntity
import com.firefly.mesh.mesh.BlePeerSnapshot
import com.firefly.mesh.mesh.MeshEngineController
import com.firefly.mesh.mesh.MeshNodeEngine
import com.firefly.mesh.mesh.MeshTransport
import com.firefly.mesh.nativebridge.DeliveredMessageDto
import com.firefly.mesh.nativebridge.FireflyCoreBridge
import com.firefly.mesh.nativebridge.NativeEventBridge
import com.firefly.mesh.nativebridge.NativeIdentity
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.nativebridge.NativeSendResult
import com.firefly.mesh.nativebridge.NativeStorageBridge
import com.firefly.mesh.nativebridge.NativeTransportBridge
import com.firefly.mesh.nativebridge.NodeConfigDto
import com.firefly.mesh.nativebridge.PeerRecordDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
class MessagingPipelineTest {

    private class FakeCoreBridge : FireflyCoreBridge {
        override fun generateIdentity(): NativeIdentity {
            val signPk = ByteArray(32) { (it + 1).toByte() }
            val signSk = ByteArray(64) { (it + 11).toByte() }
            val boxPk = ByteArray(32) { (it + 21).toByte() }
            val boxSk = ByteArray(32) { (it + 31).toByte() }
            return NativeIdentity(deriveDeviceId(signPk, boxPk), signPk, signSk, boxPk, boxSk)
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
        ): String = "12345 67890 12345 67890 12345 67890 12345 67890 12345 67890 12345 67890"

        override fun generateUuidV4(): String = UUID.randomUUID().toString()
    }

    private class FakeMeshTransport : MeshTransport {
        override val discoveredPeers: StateFlow<List<BlePeerSnapshot>> = MutableStateFlow(emptyList())
        override val isAdvertising: StateFlow<Boolean> = MutableStateFlow(false)
        override val isScanning: StateFlow<Boolean> = MutableStateFlow(false)
        override val lastError: StateFlow<String?> = MutableStateFlow(null)
        var started = false

        override fun setCallbacks(
            onPeerConnected: (PeerRecordDto) -> Unit,
            onPeerDisconnected: (String) -> Unit,
            onPacketReceived: (String, ByteArray) -> Unit,
            createLocalBeacon: () -> ByteArray
        ) = Unit

        override fun start(localDeviceId: String, displayName: String, discoverable: Boolean, relayEnabled: Boolean) {
            started = true
        }

        override fun stop() {
            started = false
        }

        override fun updatePreferences(discoverable: Boolean, relayEnabled: Boolean) = Unit
        override fun setScanning(enabled: Boolean) = Unit
        override fun connectPeer(addressOrId: String) = Unit
        override fun disconnectPeer(addressOrId: String) = Unit
        override fun sendPacket(peerId: String, packet: ByteArray): Boolean = true
        override fun connectedPeers(): Array<PeerRecordDto> = emptyArray()
    }

    private class FakeMeshNodeEngine(private val db: FireflyDatabase) : MeshNodeEngine {
        var eventBridge: NativeEventBridge? = null
        var recoverCalled = false
        var markedReadIds = mutableListOf<String>()
        var destroyed = false

        override fun initNode(
            identity: NativeIdentity,
            config: NodeConfigDto,
            storageBridge: NativeStorageBridge?,
            transportBridge: NativeTransportBridge,
            eventBridge: NativeEventBridge?
        ): Long {
            this.eventBridge = eventBridge
            return 42L
        }

        override fun destroyNode(handle: Long) {
            destroyed = true
        }

        override fun recoverFromStorage(handle: Long) {
            recoverCalled = true
        }

        override fun updateConfig(handle: Long, config: NodeConfigDto) = Unit
        override fun addContact(
            handle: Long, deviceId: String, signPk: ByteArray, boxPk: ByteArray,
            displayName: String, verified: Boolean, blocked: Boolean
        ): Int = 0
        override fun blockContact(handle: Long, deviceId: String, blocked: Boolean): Int = 0
        override fun removeContact(handle: Long, deviceId: String): Int = 0

        override fun sendTextMessage(handle: Long, recipientId: String, text: String): NativeSendResult {
            val id = "msg-${UUID.randomUUID()}"
            db.outgoingQueueDao().upsertSync(
                OutgoingQueueEntity(
                    messageId = id,
                    recipientId = recipientId,
                    serializedPacket = byteArrayOf(1, 2, 3),
                    state = 0,
                    createdAtMs = 1_000L,
                    expiresAtMs = 86_400_000L,
                    maxHops = 8,
                    isReceipt = false,
                    ackedMessageId = "",
                    sequenceNumber = 1L,
                    forwardedPeersCsv = "relay_a,relay_b"
                )
            )
            return NativeSendResult(0, id, null)
        }

        override fun markMessageRead(handle: Long, messageId: String): Int {
            markedReadIds.add(messageId)
            return 0
        }

        override fun createPeerBeacon(handle: Long, batteryPercent: Int): ByteArray = byteArrayOf(1)
        override fun onPeerConnected(handle: Long, peer: PeerRecordDto) = Unit
        override fun onPeerDisconnected(handle: Long, peerId: String) = Unit
        override fun onPacketReceived(handle: Long, fromPeerId: String, rawBytes: ByteArray) = Unit
        override fun tick(handle: Long) = Unit
        override fun getStats(handle: Long): NativeNodeStats = NativeNodeStats()
    }

    private lateinit var db: FireflyDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var transport: FakeMeshTransport
    private lateinit var engine: FakeMeshNodeEngine
    private lateinit var controller: MeshEngineController
    private lateinit var repo: MessagingRepository
    private lateinit var identityRepo: IdentityRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, FireflyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        identityRepo = IdentityRepository(db, InMemoryAesGcmKeyWrapper(), FakeCoreBridge())
        transport = FakeMeshTransport()
        engine = FakeMeshNodeEngine(db)
        controller = MeshEngineController(
            context = context,
            db = db,
            identityRepository = identityRepo,
            transport = transport,
            engine = engine,
            scope = scope
        )
        repo = MessagingRepository(db, controller)
    }

    @After
    fun tearDown() {
        controller.stop()
        scope.cancel()
        db.close()
    }

    @Test
    fun endToEndSendStateTransitionsIncomingUnreadDetailsAndDelete() = runTest {
        val profile = identityRepo.createOfflineIdentity("Alice", relayEnabled = true, discoverable = true)
        controller.start()
        assertTrue(engine.recoverCalled)
        assertTrue(transport.started)

        // Blank and > 4096-byte payloads rejected.
        assertTrue(repo.sendMessage("bob_id", "   ").isFailure)
        assertTrue(repo.sendMessage("bob_id", "x".repeat(4097)).isFailure)

        // Send valid message and verify state updates via NativeEventBridge.
        val sendRes = repo.sendMessage("bob_id", "Hello over BLE!")
        assertTrue(sendRes.isSuccess)
        val sentMsg = sendRes.getOrThrow()
        assertEquals(0, db.messageDao().getMessage(sentMsg.messageId)?.state)

        engine.eventBridge?.onMessageStateChanged(sentMsg.messageId, 2) // Relayed
        assertEquals(2, db.messageDao().getMessage(sentMsg.messageId)?.state)
        engine.eventBridge?.onMessageStateChanged(sentMsg.messageId, 3) // Delivered
        assertEquals(3, db.messageDao().getMessage(sentMsg.messageId)?.state)

        db.deliveryReceiptDao().insert(
            DeliveryReceiptEntity(
                ackedMessageId = sentMsg.messageId,
                fromDeviceId = "bob_id",
                receivedAtMs = 2_000L,
                observedHopCount = 2,
                isRead = false
            )
        )
        val details = repo.getMessageDetails(sentMsg.messageId)
        assertNotNull(details)
        assertEquals(listOf("relay_a", "relay_b"), details!!.forwardedPeers)
        assertEquals(8, details.maxHops)
        assertEquals(1, details.receipts.size)

        // Incoming message increments unread count when conversation is inactive.
        controller.setActiveConversation(null)
        db.messageDao().upsert(
            com.firefly.mesh.data.db.MessageEntity(
                messageId = "in-1",
                conversationId = "bob_id",
                senderId = "bob_id",
                recipientId = profile.deviceId,
                body = "Reply 1",
                isOutgoing = false,
                state = 3,
                hopCount = 1,
                createdAtMs = 3_000L,
                receivedAtMs = 3_100L,
                expiresAtMs = 90_000L,
                sequenceNumber = 1L
            )
        )
        engine.eventBridge?.onMessageReceived(
            DeliveredMessageDto("in-1", "bob_id", profile.deviceId, "Reply 1", 3_000L, 3_100L, 1, 1L)
        )
        assertEquals(1, db.conversationDao().getConversation("bob_id")?.unreadCount)

        // Mark conversation read clears unread and notifies native engine.
        repo.markConversationRead("bob_id")
        Thread.sleep(100)
        assertEquals(0, db.conversationDao().getConversation("bob_id")?.unreadCount)
        assertTrue(engine.markedReadIds.contains("in-1"))

        // Incoming message when conversation IS active keeps unread at 0.
        controller.setActiveConversation("bob_id")
        engine.eventBridge?.onMessageReceived(
            DeliveredMessageDto("in-2", "bob_id", profile.deviceId, "Reply 2", 4_000L, 4_100L, 1, 2L)
        )
        assertEquals(0, db.conversationDao().getConversation("bob_id")?.unreadCount)

        // Delete single message then delete whole conversation.
        repo.deleteMessage(sentMsg.messageId)
        assertNull(db.messageDao().getMessage(sentMsg.messageId))

        repo.deleteConversation("bob_id")
        assertTrue(repo.conversationsFlow.first().isEmpty())
    }
}
