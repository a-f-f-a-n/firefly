package com.firefly.mesh.data

import androidx.room.withTransaction
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.GroupEntity
import com.firefly.mesh.data.db.GroupMemberEntity
import com.firefly.mesh.data.db.GroupMessageEntity
import com.firefly.mesh.qr.GroupQrCodec
import com.firefly.mesh.security.KeyWrappingProvider
import com.firefly.mesh.security.WrappedSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.UUID

class GroupRepository(
    private val db: FireflyDatabase,
    private val keyWrapper: KeyWrappingProvider
) {
    private val secureRandom = SecureRandom()

    val groupsFlow: Flow<List<GroupEntity>> = db.groupDao().observeGroups()

    fun observeMembers(groupId: String): Flow<List<GroupMemberEntity>> =
        db.groupMemberDao().observeMembers(groupId)

    fun observeMessages(groupId: String): Flow<List<GroupMessageEntity>> =
        db.groupMessageDao().observeMessages(groupId)

    suspend fun createGroup(
        name: String,
        invitedContacts: List<ContactEntity>
    ): GroupEntity = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Group name must not be blank" }
        require(cleanName.length <= GroupQrCodec.MAX_NAME_LENGTH) {
            "Group name must be at most ${GroupQrCodec.MAX_NAME_LENGTH} characters"
        }

        val groupId = UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()
        val wrapped = generateAndWrapKey()

        db.withTransaction {
            val self = db.profileDao().getProfile()
            val group = GroupEntity(
                groupId = groupId,
                name = cleanName,
                creatorDeviceId = self?.deviceId.orEmpty(),
                epoch = 1,
                wrappedKeyCiphertext = wrapped.ciphertext,
                wrappedKeyIv = wrapped.iv,
                lastMessagePreview = "Group created",
                lastMessageAtMs = nowMs,
                createdAtMs = nowMs
            )
            db.groupDao().upsert(group)

            if (self != null) {
                db.groupMemberDao().upsert(
                    GroupMemberEntity(
                        groupId = groupId,
                        deviceId = self.deviceId,
                        displayName = self.username.ifBlank { self.deviceId.take(10) },
                        joinedAtMs = nowMs,
                        lastSeenSeq = 0L
                    )
                )
            }

            val selfId = self?.deviceId
            for (contact in invitedContacts) {
                if (contact.deviceId == selfId) continue
                db.groupMemberDao().upsert(
                    GroupMemberEntity(
                        groupId = groupId,
                        deviceId = contact.deviceId,
                        displayName = contact.displayName.ifBlank { contact.deviceId.take(10) },
                        joinedAtMs = nowMs,
                        lastSeenSeq = 0L
                    )
                )
            }
            group
        }
    }

    suspend fun joinGroupFromQr(qrText: String): Result<GroupEntity> = withContext(Dispatchers.IO) {
        val parsed = GroupQrCodec.decode(qrText)
            .getOrElse { return@withContext Result.failure(it) }

        val wrapped = try {
            keyWrapper.wrap(parsed.groupKey)
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        } finally {
            parsed.groupKey.fill(0)
        }

        val nowMs = System.currentTimeMillis()
        runCatching {
            db.withTransaction {
                val existing = db.groupDao().getGroup(parsed.groupId)
                val group = GroupEntity(
                    groupId = parsed.groupId,
                    name = parsed.name,
                    creatorDeviceId = parsed.creatorDeviceId,
                    epoch = parsed.epoch,
                    wrappedKeyCiphertext = wrapped.ciphertext,
                    wrappedKeyIv = wrapped.iv,
                    lastMessagePreview = existing?.lastMessagePreview ?: "Joined group",
                    lastMessageAtMs = existing?.lastMessageAtMs ?: nowMs,
                    createdAtMs = existing?.createdAtMs ?: nowMs
                )
                db.groupDao().upsert(group)

                val self = db.profileDao().getProfile()
                if (self != null) {
                    db.groupMemberDao().upsert(
                        GroupMemberEntity(
                            groupId = parsed.groupId,
                            deviceId = self.deviceId,
                            displayName = self.username.ifBlank { self.deviceId.take(10) },
                            joinedAtMs = nowMs,
                            lastSeenSeq = 0L
                        )
                    )
                }

                val creatorName = if (self != null && self.deviceId == parsed.creatorDeviceId) {
                    self.username.ifBlank { parsed.creatorDeviceId.take(10) }
                } else {
                    db.contactDao().getContact(parsed.creatorDeviceId)
                        ?.displayName
                        ?.takeIf { it.isNotBlank() }
                        ?: parsed.creatorDeviceId.take(10)
                }
                db.groupMemberDao().upsert(
                    GroupMemberEntity(
                        groupId = parsed.groupId,
                        deviceId = parsed.creatorDeviceId,
                        displayName = creatorName,
                        joinedAtMs = nowMs,
                        lastSeenSeq = 0L
                    )
                )
                group
            }
        }
    }

    suspend fun buildGroupInviteQr(groupId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val group = db.groupDao().getGroup(groupId)
                ?: throw IllegalArgumentException("Group not found: $groupId")
            val creatorId = group.creatorDeviceId.ifBlank {
                db.profileDao().getProfile()?.deviceId.orEmpty()
            }
            val rawKey = keyWrapper.unwrap(
                WrappedSecret(
                    ciphertext = group.wrappedKeyCiphertext,
                    iv = group.wrappedKeyIv
                )
            )
            try {
                GroupQrCodec.encode(
                    groupId = group.groupId,
                    name = group.name,
                    epoch = group.epoch,
                    groupKey = rawKey,
                    creatorDeviceId = creatorId
                )
            } finally {
                rawKey.fill(0)
            }
        }
    }

    suspend fun inviteMember(
        groupId: String,
        contact: ContactEntity
    ) = withContext(Dispatchers.IO) {
        db.withTransaction {
            db.groupDao().getGroup(groupId) ?: return@withTransaction
            db.groupMemberDao().upsert(
                GroupMemberEntity(
                    groupId = groupId,
                    deviceId = contact.deviceId,
                    displayName = contact.displayName.ifBlank { contact.deviceId.take(10) },
                    joinedAtMs = System.currentTimeMillis(),
                    lastSeenSeq = 0L
                )
            )
        }
    }

    suspend fun removeMemberAndRotateKey(
        groupId: String,
        deviceId: String
    ) = withContext(Dispatchers.IO) {
        val existingGroup = db.groupDao().getGroup(groupId) ?: return@withContext
        val wrapped = generateAndWrapKey()

        db.withTransaction {
            val group = db.groupDao().getGroup(groupId) ?: return@withTransaction
            db.groupMemberDao().deleteMember(groupId, deviceId)

            val nextEpoch = group.epoch + 1
            db.groupDao().updateEpochKey(
                groupId = groupId,
                epoch = nextEpoch,
                wrappedKeyCiphertext = wrapped.ciphertext,
                wrappedKeyIv = wrapped.iv
            )

            val self = db.profileDao().getProfile()
            val senderId = self?.deviceId.orEmpty()
            val senderName = self?.username?.takeIf { it.isNotBlank() } ?: "System"
            val lamportClock = db.groupMessageDao().maxLamportClock(groupId) + 1
            val senderSeq = db.groupMessageDao().maxSenderSeq(groupId, senderId) + 1
            val nowMs = System.currentTimeMillis()
            val body = "Member removed; encryption key rotated to epoch $nextEpoch"

            val event = GroupMessageEntity(
                messageId = UUID.randomUUID().toString(),
                groupId = existingGroup.groupId,
                senderId = senderId,
                senderName = senderName,
                epoch = nextEpoch,
                senderSeq = senderSeq,
                lamportClock = lamportClock,
                body = body,
                eventType = EVENT_KEY_ROTATED,
                createdAtMs = nowMs,
                receivedAtMs = nowMs
            )
            db.groupMessageDao().insertIgnore(event)
            if (senderId.isNotEmpty()) {
                db.groupMemberDao().advanceLastSeenSeq(groupId, senderId, senderSeq)
            }
            db.groupDao().updateSummary(groupId, body, nowMs)
        }
    }

    suspend fun leaveGroup(groupId: String) = withContext(Dispatchers.IO) {
        db.withTransaction {
            db.groupMessageDao().deleteByGroup(groupId)
            db.groupMemberDao().deleteByGroup(groupId)
            db.groupDao().deleteById(groupId)
        }
    }

    suspend fun sendGroupMessage(
        groupId: String,
        body: String
    ): Result<GroupMessageEntity> = withContext(Dispatchers.IO) {
        if (body.trim().isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Message text must not be blank")
            )
        }
        val payloadBytes = body.toByteArray(Charsets.UTF_8)
        if (payloadBytes.size > MAX_GROUP_MESSAGE_BYTES) {
            return@withContext Result.failure(
                IllegalArgumentException(
                    "Message exceeds maximum length of $MAX_GROUP_MESSAGE_BYTES UTF-8 bytes"
                )
            )
        }

        runCatching {
            db.withTransaction {
                val group = db.groupDao().getGroup(groupId)
                    ?: throw IllegalArgumentException("Group not found: $groupId")
                val self = db.profileDao().getProfile()
                val senderId = self?.deviceId.orEmpty()
                val senderName = self?.username?.takeIf { it.isNotBlank() }
                    ?: senderId.take(10).ifBlank { "Me" }
                val lamportClock = db.groupMessageDao().maxLamportClock(groupId) + 1
                val senderSeq = db.groupMessageDao().maxSenderSeq(groupId, senderId) + 1
                val nowMs = System.currentTimeMillis()

                val entity = GroupMessageEntity(
                    messageId = UUID.randomUUID().toString(),
                    groupId = groupId,
                    senderId = senderId,
                    senderName = senderName,
                    epoch = group.epoch,
                    senderSeq = senderSeq,
                    lamportClock = lamportClock,
                    body = body,
                    eventType = EVENT_TEXT,
                    createdAtMs = nowMs,
                    receivedAtMs = nowMs
                )
                db.groupMessageDao().insertIgnore(entity)
                if (senderId.isNotEmpty()) {
                    db.groupMemberDao().advanceLastSeenSeq(groupId, senderId, senderSeq)
                }
                db.groupDao().updateSummary(groupId, body, nowMs)
                entity
            }
        }
    }

    suspend fun ingestSyncedMessages(
        groupId: String,
        incoming: List<GroupMessageEntity>
    ): Int = withContext(Dispatchers.IO) {
        if (incoming.isEmpty()) return@withContext 0

        db.withTransaction {
            val group = db.groupDao().getGroup(groupId) ?: return@withTransaction 0
            val existingMaxLamport = db.groupMessageDao().maxLamportClock(groupId)
            var insertedCount = 0
            var newest: GroupMessageEntity? = null

            for (message in incoming) {
                if (message.groupId != groupId) continue
                val rowId = db.groupMessageDao().insertIgnore(message)
                if (message.senderId.isNotEmpty()) {
                    db.groupMemberDao().advanceLastSeenSeq(
                        groupId = groupId,
                        deviceId = message.senderId,
                        seq = message.senderSeq
                    )
                }
                if (rowId != -1L) {
                    insertedCount++
                    if (newest == null || compareMessageOrder(message, newest) > 0) {
                        newest = message
                    }
                }
            }

            if (newest != null) {
                val shouldUpdateSummary = newest.lamportClock > existingMaxLamport ||
                    (newest.lamportClock == existingMaxLamport && newest.createdAtMs >= group.lastMessageAtMs) ||
                    existingMaxLamport == 0L
                if (shouldUpdateSummary) {
                    db.groupDao().updateSummary(
                        groupId = groupId,
                        preview = newest.body,
                        timestampMs = maxOf(newest.createdAtMs, newest.receivedAtMs)
                    )
                }
            }

            insertedCount
        }
    }

    private fun generateAndWrapKey(): WrappedSecret {
        val rawKey = ByteArray(GROUP_KEY_LENGTH_BYTES)
        secureRandom.nextBytes(rawKey)
        return try {
            keyWrapper.wrap(rawKey)
        } finally {
            rawKey.fill(0)
        }
    }

    private fun compareMessageOrder(a: GroupMessageEntity, b: GroupMessageEntity): Int {
        val lamportCmp = a.lamportClock.compareTo(b.lamportClock)
        if (lamportCmp != 0) return lamportCmp
        val timeCmp = a.createdAtMs.compareTo(b.createdAtMs)
        if (timeCmp != 0) return timeCmp
        return a.messageId.compareTo(b.messageId)
    }

    companion object {
        const val GROUP_KEY_LENGTH_BYTES = 32
        const val MAX_GROUP_MESSAGE_BYTES = 4096

        const val EVENT_TEXT = 0
        const val EVENT_MEMBER_JOINED = 1
        const val EVENT_MEMBER_LEFT = 2
        const val EVENT_KEY_ROTATED = 3
    }
}
