package com.firefly.mesh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private enum class FireflyTab(
    val label: String,
    val icon: ImageVector
) {
    CONTACTS("Contacts", Icons.Rounded.Contacts),
    CHATS("Chats", Icons.Rounded.ChatBubbleOutline),
    NEARBY("Nearby", Icons.Rounded.Radar),
    ACCOUNT("Account", Icons.Rounded.AccountCircle)
}

@Composable
fun FireflyApp(viewModel: MainViewModel) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val isProfileLoaded by viewModel.isProfileLoaded.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val tableCounts by viewModel.tableCounts.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableStateOf(FireflyTab.CONTACTS) }
    var isScannerOpen by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    var activeSnackbarIsError by remember { mutableStateOf(false) }

    LaunchedEffect(statusMessage, errorMessage, profile != null) {
        val currentProfileExists = profile != null
        val error = errorMessage
        val status = statusMessage
        if (currentProfileExists) {
            if (error != null) {
                activeSnackbarIsError = true
                snackbarHostState.showSnackbar(
                    message = error,
                    duration = SnackbarDuration.Long
                )
                viewModel.clearMessages()
            } else if (status != null) {
                activeSnackbarIsError = false
                snackbarHostState.showSnackbar(
                    message = status,
                    duration = SnackbarDuration.Short
                )
                viewModel.clearMessages()
            }
        }
    }

    LaunchedEffect(profile) {
        if (profile == null) {
            isScannerOpen = false
            selectedTab = FireflyTab.CONTACTS
        }
    }

    if (!isProfileLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        return
    }

    val activeProfile = profile
    if (activeProfile == null) {
        OnboardingScreen(
            isBusy = isBusy,
            errorMessage = errorMessage,
            onCreateIdentity = { username, relayEnabled, discoverable ->
                viewModel.createIdentity(username, relayEnabled, discoverable)
            },
            onDismissError = { viewModel.clearMessages() }
        )
        return
    }

    if (isScannerOpen) {
        QrScannerScreen(
            onQrDecoded = { qrText ->
                isScannerOpen = false
                viewModel.addContactFromQr(qrText)
            },
            onBack = { isScannerOpen = false }
        )
        return
    }

    val myQrUriResult = remember(
        activeProfile.deviceId,
        activeProfile.username,
        activeProfile.signPublicKey,
        activeProfile.boxPublicKey
    ) {
        runCatching { viewModel.buildMyQrUri(activeProfile) }
    }
    val myQrUri = myQrUriResult.getOrDefault("")

    LaunchedEffect(myQrUriResult) {
        myQrUriResult.exceptionOrNull()?.let { throwable ->
            viewModel.notifyError(
                throwable.localizedMessage ?: "Unable to encode contact QR URI."
            )
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = if (activeSnackbarIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (activeSnackbarIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                FireflyTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label
                            )
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        when (selectedTab) {
            FireflyTab.CONTACTS -> ContactsScreen(
                profile = activeProfile,
                contacts = contacts,
                myQrUri = myQrUri,
                onOpenScanner = { isScannerOpen = true },
                onSetVerified = viewModel::setContactVerified,
                onSetBlocked = viewModel::setContactBlocked,
                onRemoveContact = viewModel::removeContact,
                onCopiedFeedback = viewModel::notifyStatus,
                modifier = contentModifier
            )

            FireflyTab.CHATS -> PhasePlaceholderScreen(
                icon = Icons.Rounded.Forum,
                title = "Chats",
                badge = "Coming in Phase 3",
                description = "Encrypted peer-to-peer and multi-hop BLE messaging will appear here once the Bluetooth LE transport layer is connected.",
                modifier = contentModifier
            )

            FireflyTab.NEARBY -> PhasePlaceholderScreen(
                icon = Icons.Rounded.BluetoothSearching,
                title = "Nearby",
                badge = "Coming in Phase 3",
                description = "Nearby Firefly peer discovery, signal strength, and relay hop visibility over Bluetooth LE will appear here.",
                modifier = contentModifier
            )

            FireflyTab.ACCOUNT -> AccountScreen(
                profile = activeProfile,
                tableCounts = tableCounts,
                isBusy = isBusy,
                onUpdateRelayPreference = viewModel::updateRelayPreference,
                onRefreshTableCounts = viewModel::refreshTableCounts,
                onDeleteLocalAccount = viewModel::deleteLocalAccount,
                onCopiedFeedback = viewModel::notifyStatus,
                modifier = contentModifier
            )
        }
    }
}

@Composable
private fun PhasePlaceholderScreen(
    icon: ImageVector,
    title: String,
    badge: String,
    description: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
