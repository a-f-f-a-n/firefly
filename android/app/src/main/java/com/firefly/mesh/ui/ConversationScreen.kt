package com.firefly.mesh.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.firefly.mesh.data.db.MessageEntity
import com.firefly.mesh.mesh.BleConstants
import com.firefly.mesh.mesh.MessageDetailsUi
import com.firefly.mesh.ui.theme.FireflyVerifiedGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    peerDisplayName: String,
    isVerified: Boolean,
    isBlocked: Boolean,
    isOnline: Boolean,
    messages: List<MessageEntity>,
    selectedMessageDetails: MessageDetailsUi?,
    snackbarHostState: SnackbarHostState,
    snackbarIsError: Boolean,
    onBack: () -> Unit,
    onSendMessage: (String) -> Unit,
    onInspectMessage: (messageId: String) -> Unit,
    onClearMessageDetails: () -> Unit,
    onDeleteMessage: (messageId: String) -> Unit,
    onDeleteConversation: () -> Unit,
    modifier: Modifier = Modifier
) {
    var draftText by rememberSaveable { mutableStateOf("") }
    var showDeleteConversationDialog by rememberSaveable { mutableStateOf(false) }
    var hasDoneInitialScroll by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val byteCount = remember(draftText) {
        draftText.toByteArray(Charsets.UTF_8).size
    }
    val isOverByteLimit = byteCount > BleConstants.MAX_TEXT_BYTES
    val canSend = !isBlocked && draftText.isNotBlank() && !isOverByteLimit

    BackHandler(onBack = onBack)

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            if (!hasDoneInitialScroll) {
                listState.scrollToItem(messages.lastIndex)
                hasDoneInitialScroll = true
            } else {
                listState.animateScrollToItem(messages.lastIndex)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = if (snackbarIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (snackbarIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = peerDisplayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isVerified) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = "Verified contact",
                                    tint = FireflyVerifiedGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        val subtitleText = when {
                            isBlocked -> "Blocked contact"
                            isOnline -> "Online via BLE"
                            else -> "Offline · queued locally"
                        }
                        val subtitleColor = when {
                            isBlocked -> MaterialTheme.colorScheme.error
                            isOnline -> FireflyVerifiedGreen
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = subtitleColor
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showDeleteConversationDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete conversation"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    if (isBlocked) {
                        Text(
                            text = "This contact is blocked. Unblock them in Contacts to send messages.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        OutlinedTextField(
                            value = draftText,
                            onValueChange = { draftText = it },
                            modifier = Modifier.weight(1f),
                            enabled = !isBlocked,
                            isError = isOverByteLimit,
                            maxLines = 4,
                            placeholder = {
                                Text(
                                    if (isBlocked) {
                                        "Contact blocked"
                                    } else {
                                        "Write an encrypted message…"
                                    }
                                )
                            },
                            supportingText = {
                                Text(
                                    text = "$byteCount / ${BleConstants.MAX_TEXT_BYTES} B",
                                    color = if (isOverByteLimit) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            },
                            shape = RoundedCornerShape(18.dp)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        FilledIconButton(
                            onClick = {
                                val trimmed = draftText.trim()
                                if (trimmed.isNotEmpty() && !isOverByteLimit && !isBlocked) {
                                    onSendMessage(trimmed)
                                    draftText = ""
                                }
                            },
                            enabled = canSend,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier
                                .padding(bottom = 20.dp)
                                .size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message"
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No messages yet. Send an end-to-end encrypted message to $peerDisplayName.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = messages,
                    key = { it.messageId }
                ) { message ->
                    MessageBubble(
                        message = message,
                        onClick = { onInspectMessage(message.messageId) }
                    )
                }
            }
        }
    }

    if (selectedMessageDetails != null) {
        MessageDetailsDialog(
            details = selectedMessageDetails,
            onDeleteMessage = {
                val id = selectedMessageDetails.message.messageId
                onClearMessageDetails()
                onDeleteMessage(id)
            },
            onDismiss = onClearMessageDetails
        )
    }

    if (showDeleteConversationDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConversationDialog = false },
            title = { Text("Delete Conversation?") },
            text = {
                Text(
                    text = "This permanently removes all local messages with $peerDisplayName from this device.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConversationDialog = false
                        onDeleteConversation()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConversationDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MessageBubble(
    message: MessageEntity,
    onClick: () -> Unit
) {
    val isOutgoing = message.isOutgoing
    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = 18.dp,
            bottomStart = 18.dp,
            bottomEnd = 4.dp
        )
    } else {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = 18.dp,
            bottomStart = 4.dp,
            bottomEnd = 18.dp
        )
    }

    val containerColor = if (isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val metaColor = if (isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val stateInfo = messageStateMeta(
        state = message.state,
        defaultTint = metaColor,
        readTint = FireflyVerifiedGreen,
        errorTint = MaterialTheme.colorScheme.error
    )
    val timestampMs = if (isOutgoing) {
        message.createdAtMs
    } else {
        message.receivedAtMs.takeIf { it > 0L } ?: message.createdAtMs
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 304.dp)
                .clip(bubbleShape)
                .clickable(onClick = onClick),
            shape = bubbleShape,
            color = containerColor
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = message.body,
                    style = MaterialTheme.typography.bodyLarge,
                    color = contentColor
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = formatBubbleTime(timestampMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = metaColor
                    )

                    if (message.hopCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                        ) {
                            Text(
                                text = if (message.hopCount == 1) {
                                    "1 hop"
                                } else {
                                    "${message.hopCount} hops"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }

                    if (isOutgoing) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = stateInfo.icon,
                                contentDescription = stateInfo.label,
                                tint = stateInfo.tint,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stateInfo.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = stateInfo.tint
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MessageDetailsDialog(
    details: MessageDetailsUi,
    onDeleteMessage: () -> Unit,
    onDismiss: () -> Unit
) {
    val msg = details.message
    val stateInfo = messageStateMeta(
        state = msg.state,
        defaultTint = MaterialTheme.colorScheme.onSurface,
        readTint = FireflyVerifiedGreen,
        errorTint = MaterialTheme.colorScheme.error
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message Details") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DetailField(
                    label = "Message ID",
                    value = msg.messageId,
                    monospace = true
                )
                DetailField(
                    label = "State",
                    value = stateInfo.label,
                    valueColor = stateInfo.tint
                )
                DetailField(
                    label = "Created",
                    value = formatDetailTimestamp(msg.createdAtMs),
                    monospace = true
                )
                DetailField(
                    label = "Received",
                    value = formatDetailTimestamp(msg.receivedAtMs),
                    monospace = true
                )
                DetailField(
                    label = "Expires",
                    value = formatDetailTimestamp(msg.expiresAtMs),
                    monospace = true
                )
                DetailField(
                    label = "Hops",
                    value = "${msg.hopCount} / ${details.maxHops ?: "—"}"
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Forwarded Peers (${details.forwardedPeers.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (details.forwardedPeers.isEmpty()) {
                        Text(
                            text = "None recorded",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        details.forwardedPeers.forEach { peerId ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = peerId,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Delivery & Read Receipts (${details.receipts.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (details.receipts.isEmpty()) {
                        Text(
                            text = "No receipts yet",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        details.receipts.forEach { receipt ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (receipt.isRead) "Read" else "Delivered",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (receipt.isRead) {
                                                FireflyVerifiedGreen
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            }
                                        )
                                        Text(
                                            text = if (receipt.observedHopCount == 1) {
                                                "1 hop"
                                            } else {
                                                "${receipt.observedHopCount} hops"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = truncateDeviceId(receipt.fromDeviceId),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = formatDetailTimestamp(receipt.receivedAtMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                OutlinedButton(
                    onClick = onDeleteMessage,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Delete Message")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun DetailField(
    label: String,
    value: String,
    monospace: Boolean = false,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.SansSerif,
            color = valueColor
        )
    }
}

private data class MessageStateMeta(
    val label: String,
    val icon: ImageVector,
    val tint: Color
)

private fun messageStateMeta(
    state: Int,
    defaultTint: Color,
    readTint: Color,
    errorTint: Color
): MessageStateMeta {
    return when (state) {
        0 -> MessageStateMeta("Queued", Icons.Rounded.Schedule, defaultTint)
        1 -> MessageStateMeta("Sending", Icons.Rounded.Sync, defaultTint)
        2 -> MessageStateMeta("Relayed", Icons.Rounded.Hub, defaultTint)
        3 -> MessageStateMeta("Delivered", Icons.Rounded.DoneAll, defaultTint)
        4 -> MessageStateMeta("Read", Icons.Rounded.DoneAll, readTint)
        5 -> MessageStateMeta("Expired", Icons.Rounded.TimerOff, errorTint)
        6 -> MessageStateMeta("Failed", Icons.Rounded.ErrorOutline, errorTint)
        else -> MessageStateMeta("Unknown", Icons.Rounded.Schedule, defaultTint)
    }
}
