package com.firefly.mesh.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles LIMIT 1")
    fun observeProfile(): Flow<ProfileEntity?>

    @Query("SELECT * FROM profiles LIMIT 1")
    suspend fun getProfile(): ProfileEntity?

    @Query("SELECT * FROM profiles LIMIT 1")
    fun getProfileSync(): ProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(profile: ProfileEntity)

    @Query(
        "UPDATE profiles SET relayEnabled = :relayEnabled, discoverable = :discoverable " +
            "WHERE deviceId = :deviceId"
    )
    suspend fun updatePreferences(
        deviceId: String,
        relayEnabled: Boolean,
        discoverable: Boolean
    ): Int

    @Query("DELETE FROM profiles")
    suspend fun deleteAll(): Int

    @Query("SELECT COUNT(*) FROM profiles")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM profiles")
    fun countSync(): Int
}

@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts ORDER BY displayName COLLATE NOCASE ASC, deviceId ASC")
    fun observeContacts(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getContact(deviceId: String): ContactEntity?

    @Query("SELECT * FROM contacts WHERE deviceId = :deviceId LIMIT 1")
    fun getContactSync(deviceId: String): ContactEntity?

    @Query("SELECT * FROM contacts ORDER BY displayName COLLATE NOCASE ASC, deviceId ASC")
    suspend fun listContacts(): List<ContactEntity>

    @Query("SELECT * FROM contacts ORDER BY displayName COLLATE NOCASE ASC, deviceId ASC")
    fun listContactsSync(): List<ContactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(contact: ContactEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(contact: ContactEntity)

    @Query("UPDATE contacts SET verified = :verified WHERE deviceId = :deviceId")
    suspend fun setVerified(deviceId: String, verified: Boolean): Int

    @Query("UPDATE contacts SET blocked = :blocked WHERE deviceId = :deviceId")
    suspend fun setBlocked(deviceId: String, blocked: Boolean): Int

    @Query("DELETE FROM contacts WHERE deviceId = :deviceId")
    suspend fun deleteById(deviceId: String): Int

    @Query("DELETE FROM contacts WHERE deviceId = :deviceId")
    fun deleteByIdSync(deviceId: String): Int

    @Query("SELECT COUNT(*) FROM contacts")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM contacts")
    fun countSync(): Int
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY lastMessageAtMs DESC, conversationId ASC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE conversationId = :conversationId LIMIT 1")
    suspend fun getConversation(conversationId: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE conversationId = :conversationId LIMIT 1")
    fun getConversationSync(conversationId: String): ConversationEntity?

    @Query("SELECT * FROM conversations ORDER BY lastMessageAtMs DESC, conversationId ASC")
    suspend fun listConversations(): List<ConversationEntity>

    @Query("SELECT * FROM conversations ORDER BY lastMessageAtMs DESC, conversationId ASC")
    fun listConversationsSync(): List<ConversationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(conversation: ConversationEntity)

    @Query("DELETE FROM conversations WHERE conversationId = :conversationId")
    suspend fun deleteById(conversationId: String): Int

    @Query("UPDATE conversations SET unreadCount = 0 WHERE conversationId = :conversationId")
    suspend fun clearUnread(conversationId: String): Int

    @Query(
        "UPDATE conversations SET lastMessagePreview = :preview, lastMessageAtMs = :timestampMs, " +
            "unreadCount = unreadCount + :unreadDelta WHERE conversationId = :conversationId"
    )
    suspend fun updateSummary(
        conversationId: String,
        preview: String,
        timestampMs: Long,
        unreadDelta: Int
    ): Int

    @Query(
        "UPDATE conversations SET lastMessagePreview = :preview, lastMessageAtMs = :timestampMs, " +
            "unreadCount = unreadCount + :unreadDelta WHERE conversationId = :conversationId"
    )
    fun updateSummarySync(
        conversationId: String,
        preview: String,
        timestampMs: Long,
        unreadDelta: Int
    ): Int

    @Query("SELECT COUNT(*) FROM conversations")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM conversations")
    fun countSync(): Int
}

@Dao
interface MessageDao {
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId " +
            "ORDER BY createdAtMs ASC, sequenceNumber ASC, messageId ASC"
    )
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE messageId = :messageId LIMIT 1")
    suspend fun getMessage(messageId: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE messageId = :messageId LIMIT 1")
    fun getMessageSync(messageId: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE messageId = :messageId AND isOutgoing = 0 LIMIT 1")
    fun getReceivedMessageSync(messageId: String): MessageEntity?

    @Query("SELECT * FROM messages ORDER BY createdAtMs ASC, sequenceNumber ASC, messageId ASC")
    suspend fun listMessages(): List<MessageEntity>

    @Query("SELECT * FROM messages ORDER BY createdAtMs ASC, sequenceNumber ASC, messageId ASC")
    fun listMessagesSync(): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE isOutgoing = 0 " +
            "ORDER BY receivedAtMs ASC, sequenceNumber ASC, messageId ASC"
    )
    fun listReceivedMessagesSync(): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(message: MessageEntity)

    @Query("UPDATE messages SET state = :state WHERE messageId = :messageId")
    suspend fun updateState(messageId: String, state: Int): Int

    @Query("UPDATE messages SET state = :state WHERE messageId = :messageId")
    fun updateStateSync(messageId: String, state: Int): Int

    @Query("DELETE FROM messages WHERE messageId = :messageId")
    suspend fun deleteById(messageId: String): Int

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteByConversation(conversationId: String): Int

    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId " +
            "AND isOutgoing = 0 AND state < 4 ORDER BY createdAtMs ASC"
    )
    suspend fun listUnreadIncoming(conversationId: String): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId " +
            "ORDER BY createdAtMs DESC, sequenceNumber DESC LIMIT 1"
    )
    suspend fun getLatestInConversation(conversationId: String): MessageEntity?

    @Query("SELECT COUNT(*) FROM messages")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM messages")
    fun countSync(): Int
}

@Dao
interface OutgoingQueueDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: OutgoingQueueEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(record: OutgoingQueueEntity)

    @Query("SELECT * FROM outgoing_queue WHERE messageId = :messageId LIMIT 1")
    suspend fun getById(messageId: String): OutgoingQueueEntity?

    @Query("SELECT * FROM outgoing_queue WHERE messageId = :messageId LIMIT 1")
    fun getByIdSync(messageId: String): OutgoingQueueEntity?

    @Query("SELECT * FROM outgoing_queue ORDER BY createdAtMs ASC, sequenceNumber ASC, messageId ASC")
    suspend fun listAll(): List<OutgoingQueueEntity>

    @Query("SELECT * FROM outgoing_queue ORDER BY createdAtMs ASC, sequenceNumber ASC, messageId ASC")
    fun listAllSync(): List<OutgoingQueueEntity>

    @Query("DELETE FROM outgoing_queue WHERE messageId = :messageId")
    suspend fun deleteById(messageId: String): Int

    @Query("DELETE FROM outgoing_queue WHERE messageId = :messageId")
    fun deleteByIdSync(messageId: String): Int

    @Query("UPDATE outgoing_queue SET state = 0 WHERE state = 1")
    fun resetSendingToQueued(): Int

    @Query(
        "UPDATE outgoing_queue SET state = 5 " +
            "WHERE state NOT IN (3, 4, 5, 6) AND expiresAtMs <= :nowMs"
    )
    fun markExpired(nowMs: Long): Int

    @Query("SELECT COUNT(*) FROM outgoing_queue WHERE state IN (0, 1, 2)")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outgoing_queue")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM outgoing_queue")
    fun countSync(): Int
}

@Dao
interface RelayQueueDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: RelayQueueEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(record: RelayQueueEntity)

    @Query("SELECT * FROM relay_queue WHERE messageId = :messageId LIMIT 1")
    suspend fun getById(messageId: String): RelayQueueEntity?

    @Query("SELECT * FROM relay_queue WHERE messageId = :messageId LIMIT 1")
    fun getByIdSync(messageId: String): RelayQueueEntity?

    @Query("SELECT * FROM relay_queue ORDER BY receivedAtMs ASC, messageId ASC")
    suspend fun listAll(): List<RelayQueueEntity>

    @Query("SELECT * FROM relay_queue ORDER BY receivedAtMs ASC, messageId ASC")
    fun listAllSync(): List<RelayQueueEntity>

    @Query("DELETE FROM relay_queue WHERE messageId = :messageId")
    suspend fun deleteById(messageId: String): Int

    @Query("DELETE FROM relay_queue WHERE messageId = :messageId")
    fun deleteByIdSync(messageId: String): Int

    @Query("SELECT * FROM relay_queue ORDER BY receivedAtMs DESC, messageId ASC")
    fun observeAll(): Flow<List<RelayQueueEntity>>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM relay_queue")
    fun observeTotalRelayBytes(): Flow<Long>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM relay_queue")
    fun totalRelayBytes(): Long

    @Query("DELETE FROM relay_queue WHERE expiresAtMs <= :nowMs")
    fun deleteExpired(nowMs: Long): Int

    @Query("SELECT COUNT(*) FROM relay_queue")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM relay_queue")
    fun countSync(): Int
}

@Dao
interface SeenMessageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SeenMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(entity: SeenMessageEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM seen_messages WHERE messageId = :messageId)")
    suspend fun exists(messageId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM seen_messages WHERE messageId = :messageId)")
    fun existsSync(messageId: String): Boolean

    @Query("SELECT * FROM seen_messages WHERE messageId = :messageId LIMIT 1")
    suspend fun getById(messageId: String): SeenMessageEntity?

    @Query("SELECT * FROM seen_messages WHERE messageId = :messageId LIMIT 1")
    fun getByIdSync(messageId: String): SeenMessageEntity?

    @Query("DELETE FROM seen_messages WHERE messageId = :messageId")
    suspend fun deleteById(messageId: String): Int

    @Query("DELETE FROM seen_messages WHERE messageId = :messageId")
    fun deleteByIdSync(messageId: String): Int

    @Query("SELECT COUNT(*) FROM seen_messages")
    fun count(): Long

    @Query("DELETE FROM seen_messages WHERE expiresAtMs <= :nowMs")
    fun deleteExpired(nowMs: Long): Int

    @Query("SELECT * FROM seen_messages ORDER BY seenAtMs ASC, messageId ASC LIMIT 1")
    fun oldest(): SeenMessageEntity?
}

@Dao
interface PeerDao {
    @Query("SELECT * FROM peers ORDER BY lastSeenMs DESC, deviceId ASC")
    fun observePeers(): Flow<List<PeerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(peer: PeerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSync(peer: PeerEntity)

    @Query("SELECT * FROM peers WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getPeer(deviceId: String): PeerEntity?

    @Query("SELECT * FROM peers WHERE deviceId = :deviceId LIMIT 1")
    fun getPeerSync(deviceId: String): PeerEntity?

    @Query("SELECT * FROM peers ORDER BY lastSeenMs DESC, deviceId ASC")
    suspend fun listPeers(): List<PeerEntity>

    @Query("SELECT * FROM peers ORDER BY lastSeenMs DESC, deviceId ASC")
    fun listPeersSync(): List<PeerEntity>

    @Query("SELECT COUNT(*) FROM peers")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM peers")
    fun countSync(): Int
}

@Dao
interface DeliveryReceiptDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(receipt: DeliveryReceiptEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertSync(receipt: DeliveryReceiptEntity): Long

    @Query("SELECT * FROM delivery_receipts ORDER BY receivedAtMs ASC, id ASC")
    suspend fun listAll(): List<DeliveryReceiptEntity>

    @Query("SELECT * FROM delivery_receipts ORDER BY receivedAtMs ASC, id ASC")
    fun listAllSync(): List<DeliveryReceiptEntity>

    @Query(
        "SELECT * FROM delivery_receipts WHERE ackedMessageId = :ackedMessageId " +
            "ORDER BY receivedAtMs ASC, id ASC"
    )
    suspend fun listByMessage(ackedMessageId: String): List<DeliveryReceiptEntity>

    @Query(
        "SELECT * FROM delivery_receipts WHERE ackedMessageId = :ackedMessageId " +
            "ORDER BY receivedAtMs ASC, id ASC"
    )
    fun listByMessageSync(ackedMessageId: String): List<DeliveryReceiptEntity>

    @Query("SELECT AVG(observedHopCount) FROM delivery_receipts")
    fun observeAverageHopCount(): Flow<Double?>

    @Query("SELECT COUNT(*) FROM delivery_receipts")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM delivery_receipts")
    fun countSync(): Int
}

@Dao
interface NetworkEventDao {
    @Query("SELECT * FROM network_events ORDER BY timestampMs DESC, id DESC")
    fun observeEvents(): Flow<List<NetworkEventEntity>>

    @Query("SELECT * FROM network_events ORDER BY timestampMs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<NetworkEventEntity>>

    @Query("DELETE FROM network_events")
    suspend fun deleteAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: NetworkEventEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertSync(event: NetworkEventEntity): Long

    @Query("SELECT * FROM network_events ORDER BY timestampMs ASC, id ASC")
    suspend fun listAll(): List<NetworkEventEntity>

    @Query("SELECT * FROM network_events ORDER BY timestampMs ASC, id ASC")
    fun listAllSync(): List<NetworkEventEntity>

    @Query("SELECT COUNT(*) FROM network_events")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM network_events")
    fun countSync(): Int
}

@Dao
interface GroupDao {
    @Query("SELECT * FROM groups ORDER BY lastMessageAtMs DESC, createdAtMs DESC, groupId ASC")
    fun observeGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups WHERE groupId = :groupId LIMIT 1")
    suspend fun getGroup(groupId: String): GroupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(group: GroupEntity)

    @Query(
        "UPDATE groups SET lastMessagePreview = :preview, lastMessageAtMs = :timestampMs " +
            "WHERE groupId = :groupId"
    )
    suspend fun updateSummary(groupId: String, preview: String, timestampMs: Long): Int

    @Query(
        "UPDATE groups SET epoch = :epoch, wrappedKeyCiphertext = :wrappedKeyCiphertext, " +
            "wrappedKeyIv = :wrappedKeyIv WHERE groupId = :groupId"
    )
    suspend fun updateEpochKey(
        groupId: String,
        epoch: Int,
        wrappedKeyCiphertext: ByteArray,
        wrappedKeyIv: ByteArray
    ): Int

    @Query("DELETE FROM groups WHERE groupId = :groupId")
    suspend fun deleteById(groupId: String): Int
}

@Dao
interface GroupMemberDao {
    @Query(
        "SELECT * FROM group_members WHERE groupId = :groupId " +
            "ORDER BY displayName COLLATE NOCASE ASC, deviceId ASC"
    )
    fun observeMembers(groupId: String): Flow<List<GroupMemberEntity>>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId AND deviceId = :deviceId LIMIT 1")
    suspend fun getMember(groupId: String, deviceId: String): GroupMemberEntity?

    @Query("SELECT * FROM group_members WHERE groupId = :groupId")
    suspend fun listMembers(groupId: String): List<GroupMemberEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(member: GroupMemberEntity)

    @Query(
        "UPDATE group_members SET lastSeenSeq = MAX(lastSeenSeq, :seq) " +
            "WHERE groupId = :groupId AND deviceId = :deviceId"
    )
    suspend fun advanceLastSeenSeq(groupId: String, deviceId: String, seq: Long): Int

    @Query("DELETE FROM group_members WHERE groupId = :groupId AND deviceId = :deviceId")
    suspend fun deleteMember(groupId: String, deviceId: String): Int

    @Query("DELETE FROM group_members WHERE groupId = :groupId")
    suspend fun deleteByGroup(groupId: String): Int
}

@Dao
interface GroupMessageDao {
    @Query(
        "SELECT * FROM group_messages WHERE groupId = :groupId " +
            "ORDER BY lamportClock ASC, createdAtMs ASC, senderId ASC, messageId ASC"
    )
    fun observeMessages(groupId: String): Flow<List<GroupMessageEntity>>

    @Query("SELECT * FROM group_messages WHERE messageId = :messageId LIMIT 1")
    suspend fun getById(messageId: String): GroupMessageEntity?

    @Query("SELECT COALESCE(MAX(lamportClock), 0) FROM group_messages WHERE groupId = :groupId")
    suspend fun maxLamportClock(groupId: String): Long

    @Query(
        "SELECT COALESCE(MAX(senderSeq), 0) FROM group_messages " +
            "WHERE groupId = :groupId AND senderId = :senderId"
    )
    suspend fun maxSenderSeq(groupId: String, senderId: String): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(message: GroupMessageEntity): Long

    @Query("DELETE FROM group_messages WHERE groupId = :groupId")
    suspend fun deleteByGroup(groupId: String): Int
}

@Dao
interface FileTransferDao {
    @Query("SELECT * FROM file_transfers ORDER BY updatedAtMs DESC, createdAtMs DESC, transferId ASC")
    fun observeAll(): Flow<List<FileTransferEntity>>

    @Query("SELECT * FROM file_transfers WHERE transferId = :transferId LIMIT 1")
    suspend fun getById(transferId: String): FileTransferEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FileTransferEntity)

    @Query(
        "UPDATE file_transfers SET state = :state, completedChunks = :completedChunks, " +
            "errorMessage = :errorMessage, updatedAtMs = :updatedAtMs WHERE transferId = :transferId"
    )
    suspend fun updateProgress(
        transferId: String,
        state: Int,
        completedChunks: Int,
        errorMessage: String,
        updatedAtMs: Long
    ): Int

    @Query(
        "UPDATE file_transfers SET state = :state, completedChunks = :completedChunks, " +
            "localPath = :localPath, errorMessage = :errorMessage, updatedAtMs = :updatedAtMs " +
            "WHERE transferId = :transferId"
    )
    suspend fun updateCompletion(
        transferId: String,
        state: Int,
        completedChunks: Int,
        localPath: String,
        errorMessage: String,
        updatedAtMs: Long
    ): Int

    @Query("DELETE FROM file_transfers WHERE transferId = :transferId")
    suspend fun deleteById(transferId: String): Int
}
