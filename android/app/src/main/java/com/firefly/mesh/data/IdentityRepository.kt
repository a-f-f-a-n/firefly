package com.firefly.mesh.data

import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.ProfileEntity
import com.firefly.mesh.nativebridge.FireflyCoreBridge
import com.firefly.mesh.nativebridge.NativeIdentity
import com.firefly.mesh.qr.ContactQrCodec
import com.firefly.mesh.security.KeyWrappingProvider
import com.firefly.mesh.security.WrappedSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class IdentityRepository(
    private val db: FireflyDatabase,
    private val keyWrapper: KeyWrappingProvider,
    private val coreBridge: FireflyCoreBridge
) {
    val profileFlow: Flow<ProfileEntity?> = db.profileDao().observeProfile()
    val contactsFlow: Flow<List<ContactEntity>> = db.contactDao().observeContacts()

    suspend fun createOfflineIdentity(
        username: String,
        relayEnabled: Boolean,
        discoverable: Boolean
    ): ProfileEntity = withContext(Dispatchers.IO) {
        val cleanName = username.trim()
        require(cleanName.isNotEmpty()) { "Username must not be blank" }

        val identity = coreBridge.generateIdentity()
        val profile = try {
            val wrappedSign = keyWrapper.wrap(identity.signSecretKey)
            val wrappedBox = keyWrapper.wrap(identity.boxSecretKey)
            ProfileEntity(
                deviceId = identity.deviceId,
                username = cleanName,
                signPublicKey = identity.signPublicKey.copyOf(),
                signSecretCiphertext = wrappedSign.ciphertext,
                signSecretIv = wrappedSign.iv,
                boxPublicKey = identity.boxPublicKey.copyOf(),
                boxSecretCiphertext = wrappedBox.ciphertext,
                boxSecretIv = wrappedBox.iv,
                relayEnabled = relayEnabled,
                discoverable = discoverable,
                createdAtMs = System.currentTimeMillis()
            )
        } finally {
            identity.signSecretKey.fill(0)
            identity.boxSecretKey.fill(0)
        }

        db.profileDao().upsert(profile)
        profile
    }

    suspend fun loadUnwrappedIdentity(): NativeIdentity? = withContext(Dispatchers.IO) {
        val profile = db.profileDao().getProfile() ?: return@withContext null
        val signSecretKey = keyWrapper.unwrap(
            WrappedSecret(
                ciphertext = profile.signSecretCiphertext,
                iv = profile.signSecretIv
            )
        )
        val boxSecretKey = try {
            keyWrapper.unwrap(
                WrappedSecret(
                    ciphertext = profile.boxSecretCiphertext,
                    iv = profile.boxSecretIv
                )
            )
        } catch (t: Throwable) {
            signSecretKey.fill(0)
            throw t
        }
        NativeIdentity(
            deviceId = profile.deviceId,
            signPublicKey = profile.signPublicKey.copyOf(),
            signSecretKey = signSecretKey,
            boxPublicKey = profile.boxPublicKey.copyOf(),
            boxSecretKey = boxSecretKey
        )
    }

    suspend fun updateRelayPreference(relayEnabled: Boolean, discoverable: Boolean) {
        val profile = db.profileDao().getProfile() ?: return
        db.profileDao().updatePreferences(profile.deviceId, relayEnabled, discoverable)
    }

    suspend fun addContactFromQr(qrText: String): Result<ContactEntity> = withContext(Dispatchers.IO) {
        val parsed = ContactQrCodec.decode(qrText, coreBridge::deriveDeviceId)
            .getOrElse { return@withContext Result.failure(it) }

        val local = db.profileDao().getProfile()
        if (local != null && parsed.deviceId == local.deviceId) {
            return@withContext Result.failure(
                IllegalArgumentException("Cannot add your own device as a contact")
            )
        }

        val safetyNumber = if (local != null) {
            coreBridge.computeSafetyNumber(
                local.signPublicKey,
                local.boxPublicKey,
                parsed.signPublicKey,
                parsed.boxPublicKey
            )
        } else {
            ""
        }

        val contact = ContactEntity(
            deviceId = parsed.deviceId,
            displayName = parsed.displayName,
            signPublicKey = parsed.signPublicKey.copyOf(),
            boxPublicKey = parsed.boxPublicKey.copyOf(),
            safetyNumber = safetyNumber,
            verified = false,
            blocked = false,
            addedAtMs = System.currentTimeMillis()
        )
        db.contactDao().upsert(contact)
        Result.success(contact)
    }

    suspend fun setContactVerified(deviceId: String, verified: Boolean) {
        db.contactDao().setVerified(deviceId, verified)
    }

    suspend fun setContactBlocked(deviceId: String, blocked: Boolean) {
        db.contactDao().setBlocked(deviceId, blocked)
    }

    suspend fun removeContact(deviceId: String) {
        db.contactDao().deleteById(deviceId)
    }

    suspend fun deleteLocalAccount() = withContext(Dispatchers.IO) {
        db.clearAllTables()
        keyWrapper.deleteKey()
    }

    suspend fun getTableCounts(): Map<String, Int> = withContext(Dispatchers.IO) {
        mapOf(
            "profiles" to db.profileDao().count(),
            "contacts" to db.contactDao().count(),
            "conversations" to db.conversationDao().count(),
            "messages" to db.messageDao().count(),
            "outgoing_queue" to db.outgoingQueueDao().count(),
            "relay_queue" to db.relayQueueDao().count(),
            "seen_messages" to db.seenMessageDao().count().toInt(),
            "peers" to db.peerDao().count(),
            "delivery_receipts" to db.deliveryReceiptDao().count(),
            "network_events" to db.networkEventDao().count()
        )
    }

    suspend fun runStartupRecovery(nowMs: Long = System.currentTimeMillis()) {
        StorageMaintenance(db).recoverAndPurge(nowMs)
    }
}
