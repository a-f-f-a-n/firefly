package com.firefly.mesh.mesh

import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.settings.NetworkGraphSnapshot
import com.firefly.mesh.settings.NetworkHealthStats
import com.firefly.mesh.settings.TopologyEdge
import com.firefly.mesh.settings.TopologyNode
import java.util.Locale

object NetworkTopologyBuilder {
    private val ROUTE_EVENT_CATEGORIES = setOf(
        "peer_connected",
        "peer_disconnected",
        "relayed",
        "low_battery_suspend",
        "low_battery_resume"
    )
    private const val MAX_RECENT_ROUTE_EVENTS = 25

    fun build(
        localDeviceId: String,
        localName: String,
        localRelayEnabled: Boolean,
        livePeers: List<BlePeerSnapshot>,
        savedPeers: List<PeerEntity>,
        contacts: List<ContactEntity>,
        relayQueue: List<RelayQueueEntity>,
        pendingOutgoingCount: Int,
        stats: NativeNodeStats,
        averageHopCount: Double,
        recentEvents: List<NetworkEventEntity>
    ): NetworkGraphSnapshot {
        val contactsById = contacts.associateBy { it.deviceId }

        fun resolveLabel(nodeId: String, vararg fallbacks: String?): String {
            contactsById[nodeId]?.displayName?.takeIf { it.isNotBlank() }?.let { return it }
            for (fallback in fallbacks) {
                if (!fallback.isNullOrBlank()) return fallback
            }
            return if (nodeId.length > 8) nodeId.take(8) else nodeId
        }

        val savedById = mutableMapOf<String, PeerEntity>()
        for (saved in savedPeers) {
            if (saved.deviceId.isBlank() || saved.deviceId == localDeviceId) continue
            val existing = savedById[saved.deviceId]
            if (existing == null || saved.lastSeenMs >= existing.lastSeenMs) {
                savedById[saved.deviceId] = saved
            }
        }

        val liveById = mutableMapOf<String, BlePeerSnapshot>()
        for (live in livePeers) {
            val peerId = live.deviceId?.takeIf { it.isNotBlank() } ?: live.address
            if (peerId.isBlank() || peerId == localDeviceId) continue
            val existing = liveById[peerId]
            if (existing == null || shouldPreferLive(live, existing)) {
                liveById[peerId] = live
            }
        }

        val directNodesById = mutableMapOf<String, TopologyNode>()
        val directIds = linkedSetOf<String>()
        directIds.addAll(liveById.keys)
        directIds.addAll(savedById.keys)

        val edges = mutableListOf<TopologyEdge>()
        val edgeKeys = mutableSetOf<Pair<String, String>>()

        for (peerId in directIds) {
            val live = liveById[peerId]
            val saved = savedById[peerId]
            val node = if (live != null) {
                TopologyNode(
                    id = peerId,
                    label = resolveLabel(peerId, live.displayName, saved?.displayName),
                    isLocal = false,
                    isConnected = live.connectionState == PeerConnectionState.CONNECTED,
                    relayEnabled = live.relayEnabled,
                    rssiDbm = live.rssiDbm,
                    lastSeenMs = live.lastSeenMs,
                    hopDistance = 1
                )
            } else {
                val savedPeer = saved ?: continue
                TopologyNode(
                    id = peerId,
                    label = resolveLabel(peerId, savedPeer.displayName),
                    isLocal = false,
                    isConnected = savedPeer.connected,
                    relayEnabled = savedPeer.relayEnabled,
                    rssiDbm = savedPeer.rssiDbm,
                    lastSeenMs = savedPeer.lastSeenMs,
                    hopDistance = 1
                )
            }
            directNodesById[peerId] = node
            if (edgeKeys.add(localDeviceId to peerId)) {
                edges.add(
                    TopologyEdge(
                        fromId = localDeviceId,
                        toId = peerId,
                        rssiDbm = node.rssiDbm,
                        isActive = node.isConnected,
                        isDirect = true
                    )
                )
            }
        }

        val indirectNodesById = mutableMapOf<String, TopologyNode>()
        for (entry in relayQueue) {
            val viaPeerId = entry.previousHopId
            if (viaPeerId !in directNodesById) continue

            val candidates = listOf(entry.senderId, entry.recipientId)
            for (candidateId in candidates) {
                if (candidateId.isBlank() ||
                    candidateId == localDeviceId ||
                    candidateId in directNodesById
                ) {
                    continue
                }
                val existing = indirectNodesById[candidateId]
                if (existing == null || entry.receivedAtMs > existing.lastSeenMs) {
                    indirectNodesById[candidateId] = TopologyNode(
                        id = candidateId,
                        label = resolveLabel(candidateId),
                        isLocal = false,
                        isConnected = false,
                        relayEnabled = false,
                        rssiDbm = null,
                        lastSeenMs = entry.receivedAtMs,
                        hopDistance = 2
                    )
                }
                if (edgeKeys.add(viaPeerId to candidateId)) {
                    edges.add(
                        TopologyEdge(
                            fromId = viaPeerId,
                            toId = candidateId,
                            rssiDbm = null,
                            isActive = false,
                            isDirect = false
                        )
                    )
                }
            }
        }

        val localNode = TopologyNode(
            id = localDeviceId,
            label = localName.ifBlank {
                if (localDeviceId.length > 8) localDeviceId.take(8) else localDeviceId
            },
            isLocal = true,
            isConnected = true,
            relayEnabled = localRelayEnabled,
            rssiDbm = null,
            lastSeenMs = 0L,
            hopDistance = 0
        )

        val directNodes = directNodesById.values.sortedWith(
            compareByDescending<TopologyNode> { it.isConnected }
                .thenBy { it.label.lowercase(Locale.ROOT) }
                .thenBy { it.id }
        )
        val indirectNodes = indirectNodesById.values.sortedWith(
            compareBy<TopologyNode> { it.label.lowercase(Locale.ROOT) }
                .thenBy { it.id }
        )

        val routeEvents = recentEvents.filter { it.category in ROUTE_EVENT_CATEGORIES }
        val recentRouteEvents = routeEvents
            .sortedByDescending { it.timestampMs }
            .take(MAX_RECENT_ROUTE_EVENTS)

        val healthStats = NetworkHealthStats(
            connectedPeers = directNodes.count { it.isConnected },
            knownNodes = directNodes.size + indirectNodes.size,
            messagesRelayed = stats.messagesRelayed,
            pendingMessages = pendingOutgoingCount,
            averageHopCount = averageHopCount,
            routeChanges = routeEvents.size
        )

        return NetworkGraphSnapshot(
            nodes = listOf(localNode) + directNodes + indirectNodes,
            edges = edges,
            stats = healthStats,
            recentRouteEvents = recentRouteEvents
        )
    }

    private fun shouldPreferLive(candidate: BlePeerSnapshot, existing: BlePeerSnapshot): Boolean {
        val candidateRank = stateRank(candidate.connectionState)
        val existingRank = stateRank(existing.connectionState)
        return when {
            candidateRank != existingRank -> candidateRank > existingRank
            else -> candidate.lastSeenMs >= existing.lastSeenMs
        }
    }

    private fun stateRank(state: PeerConnectionState): Int = when (state) {
        PeerConnectionState.CONNECTED -> 2
        PeerConnectionState.CONNECTING -> 1
        PeerConnectionState.DISCOVERED -> 0
    }
}
