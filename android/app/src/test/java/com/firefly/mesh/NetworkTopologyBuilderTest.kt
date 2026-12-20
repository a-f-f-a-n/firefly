package com.firefly.mesh

import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import com.firefly.mesh.mesh.BlePeerSnapshot
import com.firefly.mesh.mesh.NetworkTopologyBuilder
import com.firefly.mesh.mesh.PeerConnectionState
import com.firefly.mesh.nativebridge.NativeNodeStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTopologyBuilderTest {

    @Test
    fun buildsProtocolVisibleDirectAndIndirectTopologyAndStats() {
        val localId = "local_00"
        val bobId = "bob_01"
        val carolId = "carol_02"
        val remoteSenderId = "dave_03"

        val livePeers = listOf(
            BlePeerSnapshot(
                address = "AA:BB:CC:DD:EE:01",
                deviceId = bobId,
                displayName = "Bob Raw",
                rssiDbm = -58,
                connectionState = PeerConnectionState.CONNECTED,
                relayEnabled = true,
                lastSeenMs = 5_000L
            )
        )
        val savedPeers = listOf(
            PeerEntity(carolId, "Carol", -82, connected = false, relayEnabled = false, lastSeenMs = 2_000L)
        )
        val contacts = listOf(
            ContactEntity(bobId, "Bob Verified", ByteArray(32), ByteArray(32), "11111", true, false, 1_000L)
        )
        val relayQueue = listOf(
            RelayQueueEntity(
                messageId = "r1",
                senderId = remoteSenderId,
                recipientId = "unknown_dest",
                previousHopId = bobId,
                serializedPacket = byteArrayOf(1, 2, 3),
                sizeBytes = 3L,
                receivedAtMs = 4_000L,
                expiresAtMs = 90_000L,
                hopCount = 1,
                maxHops = 8,
                forwardedPeersCsv = ""
            )
        )
        val events = listOf(
            NetworkEventEntity(1, 1_000L, "peer_connected", "Bob connected", bobId, ""),
            NetworkEventEntity(2, 2_000L, "relayed", "Relayed r1", bobId, "r1"),
            NetworkEventEntity(3, 3_000L, "malformed", "Bad packet", "", "")
        )

        val graph = NetworkTopologyBuilder.build(
            localDeviceId = localId,
            localName = "Alice",
            localRelayEnabled = true,
            livePeers = livePeers,
            savedPeers = savedPeers,
            contacts = contacts,
            relayQueue = relayQueue,
            pendingOutgoingCount = 2,
            stats = NativeNodeStats(messagesRelayed = 37L),
            averageHopCount = 2.4,
            recentEvents = events
        )

        val localNode = graph.nodes.firstOrNull { it.isLocal }
        assertNotNull(localNode)
        assertEquals(0, localNode!!.hopDistance)

        val bobNode = graph.nodes.firstOrNull { it.id == bobId }
        assertNotNull(bobNode)
        assertEquals("Bob Verified", bobNode!!.label)
        assertTrue(bobNode.isConnected)
        assertEquals(1, bobNode.hopDistance)

        val carolNode = graph.nodes.firstOrNull { it.id == carolId }
        assertNotNull(carolNode)
        assertFalse(carolNode!!.isConnected)
        assertEquals(1, carolNode.hopDistance)

        // Indirect node observed through Bob's relay traffic.
        val indirectSender = graph.nodes.firstOrNull { it.id == remoteSenderId }
        assertNotNull(indirectSender)
        assertEquals(2, indirectSender!!.hopDistance)
        assertTrue(graph.edges.any { it.fromId == bobId && it.toId == remoteSenderId && !it.isDirect })
        assertTrue(graph.edges.any { it.fromId == localId && it.toId == bobId && it.isDirect && it.isActive })

        assertEquals(1, graph.stats.connectedPeers)
        assertEquals(4, graph.stats.knownNodes) // Bob, Carol, dave_03, unknown_dest
        assertEquals(37L, graph.stats.messagesRelayed)
        assertEquals(2, graph.stats.pendingMessages)
        assertEquals(2.4, graph.stats.averageHopCount, 0.001)
        assertEquals(2, graph.stats.routeChanges)
        assertEquals(2, graph.recentRouteEvents.size)
    }
}
