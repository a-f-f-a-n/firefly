package com.firefly.mesh.data

import androidx.room.withTransaction
import com.firefly.mesh.data.db.FireflyDatabase

class StorageMaintenance(private val db: FireflyDatabase) {
    suspend fun recoverAndPurge(nowMs: Long = System.currentTimeMillis()) {
        db.withTransaction {
            db.outgoingQueueDao().resetSendingToQueued()
            db.outgoingQueueDao().markExpired(nowMs)
            db.relayQueueDao().deleteExpired(nowMs)
            db.seenMessageDao().deleteExpired(nowMs)
        }
    }
}
