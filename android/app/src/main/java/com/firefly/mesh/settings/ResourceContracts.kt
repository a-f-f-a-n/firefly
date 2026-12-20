package com.firefly.mesh.settings

import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import com.firefly.mesh.nativebridge.NativeNodeStats

enum class EvictionPolicyOption(val ordinalValue: Int, val label: String) {
    DROP_OLDEST(0, "Drop Oldest"),
    DROP_SHORTEST_TTL(1, "Shortest Remaining TTL"),
    DROP_HIGHEST_HOPS(2, "Highest Hop Count");

    companion object {
        fun fromOrdinalValue(value: Int): EvictionPolicyOption {
            return entries.firstOrNull { it.ordinalValue == value } ?: DROP_OLDEST
        }
    }
}

enum class RoutingAlgorithmOption(
    val ordinalValue: Int,
    val label: String,
    val summary: String
) {
    CONTROLLED_FLOODING(0, "Flooding", "Forwards to all eligible relay peers for maximum reliability"),
    GOSSIP(1, "Gossip", "Probabilistic forwarding to cut duplicate traffic in dense meshes"),
    SHORTEST_PATH(2, "Shortest Path", "Uses distance-vector route hints to pick the fewest hops"),
    SPRAY_AND_WAIT(3, "Spray & Wait", "Caps message copies for delay-tolerant disconnected networks"),
    ADAPTIVE(4, "Adaptive", "Scores peers by signal strength, stability, and delivery success");

    companion object {
        fun fromOrdinalValue(value: Int): RoutingAlgorithmOption {
            return entries.firstOrNull { it.ordinalValue == value } ?: CONTROLLED_FLOODING
        }
    }
}

data class ResourceSettings(
    val batterySavingMode: Boolean = false,
    val maxRelayStorageMb: Int = 50,
    val evictionPolicy: EvictionPolicyOption = EvictionPolicyOption.DROP_OLDEST,
    val maxMessageTtlHours: Int = 24,
    val maxHopCount: Int = 8,
    val discoveryIntervalSec: Int = 15,
    val lowBatterySuspendEnabled: Boolean = true,
    val lowBatteryThresholdPercent: Int = 15,
    val sendReadReceipts: Boolean = false,
    val routingAlgorithm: RoutingAlgorithmOption = RoutingAlgorithmOption.CONTROLLED_FLOODING,
    val maxFileTransferMb: Int = 10
)

data class BatteryStatus(
    val levelPercent: Int = 100,
    val isCharging: Boolean = false,
    val isUnknown: Boolean = false
)

data class EffectiveResourcePolicy(
    val relayEnabled: Boolean = false,
    val scanningEnabled: Boolean = true,
    val discoveryIntervalSec: Int = 15,
    val suspendedForLowBattery: Boolean = false,
    val suspensionReason: String? = null
)

data class TopologyNode(
    val id: String,
    val label: String,
    val isLocal: Boolean,
    val isConnected: Boolean,
    val relayEnabled: Boolean,
    val rssiDbm: Int?,
    val lastSeenMs: Long,
    val hopDistance: Int
)

data class TopologyEdge(
    val fromId: String,
    val toId: String,
    val rssiDbm: Int?,
    val isActive: Boolean,
    val isDirect: Boolean
)

data class NetworkHealthStats(
    val connectedPeers: Int = 0,
    val knownNodes: Int = 0,
    val messagesRelayed: Long = 0,
    val pendingMessages: Int = 0,
    val averageHopCount: Double = 0.0,
    val routeChanges: Int = 0
)

data class NetworkGraphSnapshot(
    val nodes: List<TopologyNode> = emptyList(),
    val edges: List<TopologyEdge> = emptyList(),
    val stats: NetworkHealthStats = NetworkHealthStats(),
    val recentRouteEvents: List<NetworkEventEntity> = emptyList()
)

data class RelayDashboardSnapshot(
    val relayStorageUsedBytes: Long = 0L,
    val relayStorageMaxBytes: Long = 50L * 1024 * 1024,
    val relayQueueItems: List<RelayQueueEntity> = emptyList(),
    val pendingOutgoingCount: Int = 0,
    val stats: NativeNodeStats = NativeNodeStats(),
    val batteryStatus: BatteryStatus = BatteryStatus(),
    val effectivePolicy: EffectiveResourcePolicy = EffectiveResourcePolicy()
)
