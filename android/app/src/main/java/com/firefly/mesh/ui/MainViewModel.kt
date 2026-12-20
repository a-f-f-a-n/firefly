package com.firefly.mesh.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.firefly.mesh.FireflyApplication
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.ProfileEntity
import com.firefly.mesh.qr.ContactQrCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: IdentityRepository =
        (application as FireflyApplication).identityRepository

    private val _profile = MutableStateFlow<ProfileEntity?>(null)
    val profile: StateFlow<ProfileEntity?> = _profile.asStateFlow()

    private val _isProfileLoaded = MutableStateFlow(false)
    val isProfileLoaded: StateFlow<Boolean> = _isProfileLoaded.asStateFlow()

    private val _contacts = MutableStateFlow<List<ContactEntity>>(emptyList())
    val contacts: StateFlow<List<ContactEntity>> = _contacts.asStateFlow()

    private val _tableCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val tableCounts: StateFlow<Map<String, Int>> = _tableCounts.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    init {
        viewModelScope.launch {
            repository.profileFlow
                .catch { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Failed to load local profile.")
                    _isProfileLoaded.value = true
                }
                .collect { loadedProfile ->
                    _profile.value = loadedProfile
                    _isProfileLoaded.value = true
                }
        }

        viewModelScope.launch {
            repository.contactsFlow
                .catch { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Failed to load contacts.")
                }
                .collect { loadedContacts ->
                    _contacts.value = loadedContacts
                }
        }
    }

    fun createIdentity(username: String, relayEnabled: Boolean, discoverable: Boolean) {
        val cleanName = username.trim()
        if (cleanName.isEmpty()) {
            _errorMessage.value = "Display name cannot be blank."
            return
        }
        runGuarded(
            successMessage = "Offline identity created.",
            fallbackError = "Could not create offline identity."
        ) {
            repository.createOfflineIdentity(
                username = cleanName,
                relayEnabled = relayEnabled,
                discoverable = discoverable
            )
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun updateRelayPreference(relayEnabled: Boolean, discoverable: Boolean) {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not update mesh preferences."
        ) {
            repository.updateRelayPreference(
                relayEnabled = relayEnabled,
                discoverable = discoverable
            )
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun addContactFromQr(qrText: String) {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not import contact QR code."
        ) {
            val result = repository.addContactFromQr(qrText)
            result.fold(
                onSuccess = { contact ->
                    _statusMessage.value = "Added ${contact.displayName}."
                    _tableCounts.value = repository.getTableCounts()
                },
                onFailure = { throwable ->
                    _errorMessage.value = formatThrowable(
                        throwable,
                        "Invalid Firefly contact QR code."
                    )
                }
            )
        }
    }

    fun setContactVerified(deviceId: String, verified: Boolean) {
        runGuarded(
            successMessage = if (verified) "Contact marked verified." else "Contact marked unverified.",
            fallbackError = "Could not update verification status."
        ) {
            repository.setContactVerified(deviceId, verified)
        }
    }

    fun setContactBlocked(deviceId: String, blocked: Boolean) {
        runGuarded(
            successMessage = if (blocked) "Contact blocked." else "Contact unblocked.",
            fallbackError = "Could not update blocked status."
        ) {
            repository.setContactBlocked(deviceId, blocked)
        }
    }

    fun removeContact(deviceId: String) {
        runGuarded(
            successMessage = "Contact removed.",
            fallbackError = "Could not remove contact."
        ) {
            repository.removeContact(deviceId)
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun deleteLocalAccount() {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not delete local account."
        ) {
            repository.deleteLocalAccount()
            _statusMessage.value = null
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun refreshTableCounts() {
        viewModelScope.launch {
            try {
                _tableCounts.value = repository.getTableCounts()
            } catch (t: Throwable) {
                _errorMessage.value = formatThrowable(t, "Could not read local database counts.")
            }
        }
    }

    fun notifyStatus(message: String) {
        _statusMessage.value = message
    }

    fun notifyError(message: String) {
        _errorMessage.value = message
    }

    fun clearMessages() {
        _statusMessage.value = null
        _errorMessage.value = null
    }

    fun buildMyQrUri(profile: ProfileEntity): String {
        return ContactQrCodec.encode(
            deviceId = profile.deviceId,
            displayName = profile.username,
            signPublicKey = profile.signPublicKey,
            boxPublicKey = profile.boxPublicKey
        )
    }

    private fun runGuarded(
        successMessage: String?,
        fallbackError: String,
        block: suspend () -> Unit
    ) {
        if (_isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            try {
                block()
                if (successMessage != null) {
                    _statusMessage.value = successMessage
                }
            } catch (error: UnsatisfiedLinkError) {
                _errorMessage.value =
                    "Native Firefly crypto library failed to load: ${error.localizedMessage ?: "missing libfirefly_native.so"}"
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, fallbackError)
            } finally {
                _isBusy.value = false
            }
        }
    }

    private fun formatThrowable(throwable: Throwable, fallback: String): String {
        return when (throwable) {
            is UnsatisfiedLinkError ->
                "Native Firefly crypto library unavailable: ${throwable.localizedMessage ?: "UnsatisfiedLinkError"}"
            else -> throwable.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
        }
    }
}
