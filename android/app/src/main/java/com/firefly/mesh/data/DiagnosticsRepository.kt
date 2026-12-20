package com.firefly.mesh.data

import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class DiagnosticsRepository(private val db: FireflyDatabase) {
    val recentEventsFlow: Flow<List<NetworkEventEntity>> =
        db.networkEventDao().observeRecent(200)

    val relayQueueFlow: Flow<List<RelayQueueEntity>> =
        db.relayQueueDao().observeAll()

    val totalRelayBytesFlow: Flow<Long> =
        db.relayQueueDao().observeTotalRelayBytes()

    val pendingOutgoingCountFlow: Flow<Int> =
        db.outgoingQueueDao().observePendingCount()

    val averageHopCountFlow: Flow<Double> =
        db.deliveryReceiptDao().observeAverageHopCount().map { it ?: 0.0 }

    suspend fun clearNetworkEvents() = withContext(Dispatchers.IO) {
        db.networkEventDao().deleteAll()
    }
}
