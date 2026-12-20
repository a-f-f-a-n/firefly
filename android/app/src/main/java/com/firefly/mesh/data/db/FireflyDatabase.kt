package com.firefly.mesh.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ProfileEntity::class,
        ContactEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        OutgoingQueueEntity::class,
        RelayQueueEntity::class,
        SeenMessageEntity::class,
        PeerEntity::class,
        DeliveryReceiptEntity::class,
        NetworkEventEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class FireflyDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun contactDao(): ContactDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun outgoingQueueDao(): OutgoingQueueDao
    abstract fun relayQueueDao(): RelayQueueDao
    abstract fun seenMessageDao(): SeenMessageDao
    abstract fun peerDao(): PeerDao
    abstract fun deliveryReceiptDao(): DeliveryReceiptDao
    abstract fun networkEventDao(): NetworkEventDao

    companion object {
        const val DATABASE_NAME = "firefly.db"

        @Volatile
        private var instance: FireflyDatabase? = null

        fun getInstance(context: Context): FireflyDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FireflyDatabase::class.java,
                    DATABASE_NAME
                ).build().also { instance = it }
            }
        }
    }
}
