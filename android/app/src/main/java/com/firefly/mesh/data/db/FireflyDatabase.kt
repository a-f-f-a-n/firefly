package com.firefly.mesh.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
        NetworkEventEntity::class,
        GroupEntity::class,
        GroupMemberEntity::class,
        GroupMessageEntity::class,
        FileTransferEntity::class
    ],
    version = 2,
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
    abstract fun groupDao(): GroupDao
    abstract fun groupMemberDao(): GroupMemberDao
    abstract fun groupMessageDao(): GroupMessageDao
    abstract fun fileTransferDao(): FileTransferDao

    companion object {
        const val DATABASE_NAME = "firefly.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `groups` (
                        `groupId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `creatorDeviceId` TEXT NOT NULL,
                        `epoch` INTEGER NOT NULL,
                        `wrappedKeyCiphertext` BLOB NOT NULL,
                        `wrappedKeyIv` BLOB NOT NULL,
                        `lastMessagePreview` TEXT NOT NULL,
                        `lastMessageAtMs` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`groupId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `group_members` (
                        `groupId` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `joinedAtMs` INTEGER NOT NULL,
                        `lastSeenSeq` INTEGER NOT NULL,
                        PRIMARY KEY(`groupId`, `deviceId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `group_messages` (
                        `messageId` TEXT NOT NULL,
                        `groupId` TEXT NOT NULL,
                        `senderId` TEXT NOT NULL,
                        `senderName` TEXT NOT NULL,
                        `epoch` INTEGER NOT NULL,
                        `senderSeq` INTEGER NOT NULL,
                        `lamportClock` INTEGER NOT NULL,
                        `body` TEXT NOT NULL,
                        `eventType` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `receivedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_group_messages_groupId_lamportClock_createdAtMs` " +
                        "ON `group_messages` (`groupId`, `lamportClock`, `createdAtMs`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `file_transfers` (
                        `transferId` TEXT NOT NULL,
                        `peerDeviceId` TEXT NOT NULL,
                        `peerDisplayName` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `fileSizeBytes` INTEGER NOT NULL,
                        `sha256Hex` TEXT NOT NULL,
                        `direction` INTEGER NOT NULL,
                        `state` INTEGER NOT NULL,
                        `chunkSizeBytes` INTEGER NOT NULL,
                        `totalChunks` INTEGER NOT NULL,
                        `completedChunks` INTEGER NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `errorMessage` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`transferId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_transfers_state_updatedAtMs` " +
                        "ON `file_transfers` (`state`, `updatedAtMs`)"
                )
            }
        }

        @Volatile
        private var instance: FireflyDatabase? = null

        fun getInstance(context: Context): FireflyDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FireflyDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
