package com.firefly.mesh.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.firefly.mesh.data.GroupRepository
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.GroupEntity
import com.firefly.mesh.data.db.GroupMemberEntity
import com.firefly.mesh.data.db.GroupMessageEntity
import com.firefly.mesh.qr.QrBitmapGenerator
import com.firefly.mesh.ui.theme.FireflyAmber
import com.firefly.mesh.ui.theme.FireflyVerifiedGreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupConversationScreen(
    group: GroupEntity,
    localDeviceId: String,
    members: List<GroupMemberEntity>,
    messages: List<GroupMessageEntity>,
    contacts: List<ContactEntity>,
    snackbarHostState: SnackbarHostState,
    snackbarIsError: Boolean,
    onBack: () -> Unit,
    onSendMessage: (String) -> Unit,
    onBuildGroupQrUri: suspend (String) -> Result<String>,
    onInviteContact: (ContactEntity) -> Unit,
    onRemoveMemberAndRotateKey: (deviceId: String) -> Unit,
    onLeaveGroup: () -> Unit,
    onCopiedFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var draftText by rememberSaveable { mutableStateOf("") }
    var showGroupInfoDialog by rememberSaveable { mutableStateOf(false) }
    var hasDoneInitialScroll by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val orderedMessages = remember(messages) {
        messages.sortedWith(
            compareBy<GroupMessageEntity> { it.lamportClock }
                .thenBy { it.createdAtMs }
                .thenBy { it.senderId }
                .thenBy { it.senderSeq }
        )
    }

    val byteCount = remember(draftText) {
        draftText.toByteArray(Charsets.UTF_8).size
    }
    val isOverByteLimit = byteCount > GroupRepository.MAX_GROUP_MESSAGE_BYTES
    val canSend = draftText.isNotBlank() && !isOverByteLimit

    BackHandler(onBack = onBack)

    LaunchedEffect(orderedMessages.size) {
        if (orderedMessages.isNotEmpty()) {
            if (!hasDoneInitialScroll) {
                listState.scrollToItem(orderedMessages.lastIndex)
                hasDoneInitialScroll = true
            } else {
                listState.animateScrollToItem(orderedMessages.lastIndex)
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
                        Text(
                            text = group.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val memberWord = if (members.size == 1) "member" else "members"
                        Text(
                            text = "${members.size} $memberWord · E2E Epoch ${group.epoch}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = FireflyVerifiedGreen,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                    IconButton(onClick = { showGroupInfoDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = "Group info and invite QR"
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
                            isError = isOverByteLimit,
                            maxLines = 4,
                            placeholder = {
                                Text("Write an encrypted group message…")
                            },
                            supportingText = {
                                Text(
                                    text = "$byteCount / ${GroupRepository.MAX_GROUP_MESSAGE_BYTES} B · Epoch ${group.epoch}",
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
                                if (trimmed.isNotEmpty() && !isOverByteLimit) {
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
                                contentDescription = "Send group message"
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (orderedMessages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No messages yet in ${group.name}. Messages are encrypted with the group key (Epoch ${group.epoch}).",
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
                    items = orderedMessages,
                    key = { it.messageId }
                ) { message ->
                    if (message.eventType != 0) {
                        GroupSystemEventChip(message = message)
                    } else {
                        GroupMessageBubble(
                            message = message,
                            isOutgoing = message.senderId == localDeviceId
                        )
                    }
                }
            }
        }
    }

    if (showGroupInfoDialog) {
        GroupInfoAndInviteDialog(
            group = group,
            localDeviceId = localDeviceId,
            members = members,
            contacts = contacts,
            onBuildGroupQrUri = onBuildGroupQrUri,
            onInviteContact = onInviteContact,
            onRemoveMemberAndRotateKey = onRemoveMemberAndRotateKey,
            onLeaveGroup = {
                showGroupInfoDialog = false
                onLeaveGroup()
            },
            onCopiedFeedback = onCopiedFeedback,
            onDismiss = { showGroupInfoDialog = false }
        )
    }
}

@Composable
private fun GroupSystemEventChip(message: GroupMessageEntity) {
    val eventIcon = when (message.eventType) {
        GroupRepository.EVENT_KEY_ROTATED -> Icons.Rounded.Key
        GroupRepository.EVENT_MEMBER_JOINED -> Icons.Rounded.PersonAdd
        GroupRepository.EVENT_MEMBER_LEFT -> Icons.Rounded.PersonRemove
        else -> Icons.Rounded.Info
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = eventIcon,
                    contentDescription = null,
                    tint = FireflyAmber,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = message.body,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "E${message.epoch}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = FireflyAmber,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupMessageBubble(
    message: GroupMessageEntity,
    isOutgoing: Boolean
) {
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
    val timestampMs = if (isOutgoing) {
        message.createdAtMs
    } else {
        message.receivedAtMs.takeIf { it > 0L } ?: message.createdAtMs
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start
    ) {
        if (!isOutgoing) {
            Text(
                text = message.senderName.ifBlank { truncateDeviceId(message.senderId) },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(start = 10.dp, bottom = 3.dp)
            )
        }

        Surface(
            modifier = Modifier
                .widthIn(max = 304.dp)
                .clip(bubbleShape),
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
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isOutgoing) {
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = metaColor,
                                modifier = Modifier.size(10.dp)
                            )
                            Text(
                                text = "E${message.epoch}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = metaColor
                            )
                        }
                    }

                    val timeText = formatBubbleTime(timestampMs)
                    if (timeText.isNotEmpty()) {
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = metaColor
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupInfoAndInviteDialog(
    group: GroupEntity,
    localDeviceId: String,
    members: List<GroupMemberEntity>,
    contacts: List<ContactEntity>,
    onBuildGroupQrUri: suspend (String) -> Result<String>,
    onInviteContact: (ContactEntity) -> Unit,
    onRemoveMemberAndRotateKey: (deviceId: String) -> Unit,
    onLeaveGroup: () -> Unit,
    onCopiedFeedback: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var showInvitePicker by rememberSaveable { mutableStateOf(false) }
    var showLeaveConfirmation by rememberSaveable { mutableStateOf(false) }
    var memberPendingRemoval by remember { mutableStateOf<GroupMemberEntity?>(null) }

    val qrUriResult by produceState<Result<String>?>(
        initialValue = null,
        key1 = group.groupId,
        key2 = group.epoch
    ) {
        value = onBuildGroupQrUri(group.groupId)
    }

    val qrBitmapResult by produceState<Result<Bitmap>?>(
        initialValue = null,
        key1 = qrUriResult
    ) {
        val uri = qrUriResult?.getOrNull()
        value = if (uri.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching { QrBitmapGenerator.generate(uri, sizePx = 512) }
            }
        }
    }

    val memberIds = remember(members) { members.map { it.deviceId }.toSet() }
    val invitableContacts = remember(contacts, memberIds) {
        contacts.filter { !it.blocked && it.deviceId !in memberIds }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = group.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${members.size} member(s) · E2E Epoch ${group.epoch}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FireflyVerifiedGreen
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    modifier = Modifier.size(200.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val uriRes = qrUriResult
                        val bmpRes = qrBitmapResult
                        when {
                            uriRes == null -> CircularProgressIndicator(
                                color = Color(0xFF0D1117),
                                modifier = Modifier.size(26.dp)
                            )
                            uriRes.isFailure -> Text(
                                text = uriRes.exceptionOrNull()?.localizedMessage
                                    ?: "Could not build group invite QR.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF8A1C17),
                                textAlign = TextAlign.Center
                            )
                            bmpRes == null -> CircularProgressIndicator(
                                color = Color(0xFF0D1117),
                                modifier = Modifier.size(26.dp)
                            )
                            bmpRes.isSuccess -> Image(
                                bitmap = bmpRes.getOrThrow().asImageBitmap(),
                                contentDescription = "Group invite QR code",
                                modifier = Modifier.fillMaxSize()
                            )
                            else -> Text(
                                text = bmpRes.exceptionOrNull()?.localizedMessage
                                    ?: "Could not render QR code.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF8A1C17),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                val qrUri = qrUriResult?.getOrNull()
                if (!qrUri.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = qrUri,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(qrUri))
                                    onCopiedFeedback("Group invite QR URI copied")
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy group QR URI",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Members (${members.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { showInvitePicker = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PersonAdd,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Invite Contact")
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    members.forEach { member ->
                        val isSelf = member.deviceId == localDeviceId
                        val label = member.displayName.ifBlank { truncateDeviceId(member.deviceId) }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label.firstOrNull()?.uppercase() ?: "?",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isSelf) "$label (You)" else label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = truncateDeviceId(member.deviceId),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (!isSelf) {
                                    OutlinedButton(
                                        onClick = { memberPendingRemoval = member },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PersonRemove,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Remove & Rotate Key",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                OutlinedButton(
                    onClick = { showLeaveConfirmation = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Leave Group")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )

    if (showInvitePicker) {
        AlertDialog(
            onDismissRequest = { showInvitePicker = false },
            title = { Text("Invite Contact") },
            text = {
                if (invitableContacts.isEmpty()) {
                    Text(
                        text = "All saved non-blocked contacts are already in this group. Share the group QR code to add new devices.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = invitableContacts,
                            key = { it.deviceId }
                        ) { contact ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        showInvitePicker = false
                                        onInviteContact(contact)
                                    },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = contact.displayName,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = truncateDeviceId(contact.deviceId),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (contact.verified) {
                                        Icon(
                                            imageVector = Icons.Rounded.VerifiedUser,
                                            contentDescription = "Verified",
                                            tint = FireflyVerifiedGreen,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInvitePicker = false }) {
                    Text("Close")
                }
            }
        )
    }

    val pendingMember = memberPendingRemoval
    if (pendingMember != null) {
        val memberLabel = pendingMember.displayName.ifBlank {
            truncateDeviceId(pendingMember.deviceId)
        }
        AlertDialog(
            onDismissRequest = { memberPendingRemoval = null },
            title = { Text("Remove & Rotate Key?") },
            text = {
                Text(
                    text = "Remove $memberLabel from ${group.name} and rotate the group key to Epoch ${group.epoch + 1}? Remaining members will receive the rotated epoch.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        memberPendingRemoval = null
                        onRemoveMemberAndRotateKey(pendingMember.deviceId)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Remove & Rotate")
                }
            },
            dismissButton = {
                TextButton(onClick = { memberPendingRemoval = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLeaveConfirmation) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirmation = false },
            title = { Text("Leave ${group.name}?") },
            text = {
                Text(
                    text = "This removes the group and its keys from this device. You will need a new invite QR code to rejoin.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLeaveConfirmation = false
                        onLeaveGroup()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Leave Group")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirmation = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
