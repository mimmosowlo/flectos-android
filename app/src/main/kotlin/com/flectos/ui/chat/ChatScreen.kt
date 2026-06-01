package com.flectos.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.conversations.NicknameDialog
import java.text.SimpleDateFormat
import java.util.*

// ─── Modello lista chat (messaggi + separatori data) ─────────────────────────

private sealed interface ChatListItem {
    data class DateHeader(val date: String) : ChatListItem
    data class MessageItem(val message: MessageEntity) : ChatListItem
}

private fun List<MessageEntity>.toChatListItems(): List<ChatListItem> {
    val formatter = SimpleDateFormat("d MMMM yyyy", Locale.ITALIAN)
    var lastDate = ""
    return buildList {
        for (msg in this@toChatListItems) {
            val date = formatter.format(Date(msg.createdAt * 1000))
            if (date != lastDate) {
                add(ChatListItem.DateHeader(date))
                lastDate = date
            }
            add(ChatListItem.MessageItem(msg))
        }
    }
}

// ─── ChatScreen ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onBack: () -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val messages by viewModel.messages.collectAsState()
    val sending by viewModel.sending.collectAsState()
    val sendError by viewModel.sendError.collectAsState()
    val nickname by viewModel.contactNickname.collectAsState()
    val conversationsForForward by viewModel.conversationsForForward.collectAsState()

    val title = nickname?.ifBlank { null } ?: viewModel.npubDisplayName

    val listState = rememberLazyListState()
    var inputText by remember { mutableStateOf("") }
    var selectedMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var forwardContent by remember { mutableStateOf<String?>(null) }
    var showNicknameDialog by remember { mutableStateOf(false) }

    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current

    val chatItems = remember(messages) { messages.toChatListItems() }

    LaunchedEffect(chatItems.size) {
        if (chatItems.isNotEmpty()) listState.animateScrollToItem(chatItems.size - 1)
    }

    BackHandler(enabled = selectedMessage != null) { selectedMessage = null }

    Scaffold(
        topBar = {
            if (selectedMessage != null) {
                // Barra di selezione
                TopAppBar(
                    title = { Text("1 selezionato") },
                    navigationIcon = {
                        IconButton(onClick = { selectedMessage = null }) {
                            Icon(Icons.Default.Close, "Annulla selezione")
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(selectedMessage!!.content))
                            selectedMessage = null
                        }) { Icon(Icons.Default.ContentCopy, "Copia") }

                        IconButton(onClick = {
                            forwardContent = selectedMessage!!.content
                            selectedMessage = null
                        }) { Icon(Icons.AutoMirrored.Filled.Forward, "Inoltra") }

                        IconButton(onClick = {
                            viewModel.deleteMessage(selectedMessage!!.id)
                            selectedMessage = null
                        }) {
                            Icon(Icons.Default.Delete, "Elimina",
                                tint = MaterialTheme.colorScheme.error)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )
            } else {
                // Barra normale
                TopAppBar(
                    title = {
                        Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro")
                        }
                    },
                    actions = {
                        IconButton(onClick = { showNicknameDialog = true }) {
                            Icon(Icons.Default.Edit, "Modifica nickname")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            }
        },
        bottomBar = {
            Column {
                sendError?.let { error ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            Arrangement.SpaceBetween, Alignment.CenterVertically
                        ) {
                            Text(error, color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = viewModel::clearError) { Text("OK") }
                        }
                    }
                }
                MessageInputBar(
                    text = inputText,
                    onTextChange = { inputText = it },
                    onSend = { viewModel.sendMessage(inputText); inputText = "" },
                    sending = sending,
                    enabled = !sending && selectedMessage == null
                )
            }
        }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(
                chatItems,
                key = { item ->
                    when (item) {
                        is ChatListItem.DateHeader -> "date_${item.date}"
                        is ChatListItem.MessageItem -> item.message.id
                    }
                }
            ) { item ->
                when (item) {
                    is ChatListItem.DateHeader -> DateSeparator(item.date)
                    is ChatListItem.MessageItem -> {
                        val msg = item.message
                        MessageBubble(
                            message = msg,
                            isOwn = msg.isOwn,
                            isSelected = selectedMessage?.id == msg.id,
                            onClick = { if (selectedMessage != null) selectedMessage = null },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedMessage = msg
                            }
                        )
                    }
                }
            }
        }
    }

    // Dialog inoltro messaggio
    forwardContent?.let { content ->
        ForwardDialog(
            conversations = conversationsForForward,
            onDismiss = { forwardContent = null },
            onConfirm = { targetPubkey ->
                viewModel.forwardMessage(content, targetPubkey)
                forwardContent = null
            }
        )
    }

    // Dialog modifica nickname
    if (showNicknameDialog) {
        NicknameDialog(
            title = "Nickname contatto",
            currentNickname = nickname ?: "",
            onDismiss = { showNicknameDialog = false },
            onConfirm = { nick ->
                viewModel.setNickname(nick)
                showNicknameDialog = false
            }
        )
    }
}

// ─── MessageBubble ────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val bubbleColor = if (isOwn) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.surfaceVariant
    val textColor = if (isOwn) MaterialTheme.colorScheme.onPrimary
    else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                else Color.Transparent
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        horizontalArrangement = if (isOwn) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp, topEnd = 16.dp,
                bottomStart = if (isOwn) 16.dp else 4.dp,
                bottomEnd = if (isOwn) 4.dp else 16.dp
            ),
            color = bubbleColor,
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(message.content, color = textColor,
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    formatMessageTime(message.createdAt),
                    color = textColor.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}

// ─── DateSeparator ────────────────────────────────────────────────────────────

@Composable
private fun DateSeparator(date: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
        ) {
            Text(
                text = date,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ─── ForwardDialog ────────────────────────────────────────────────────────────

@Composable
private fun ForwardDialog(
    conversations: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Inoltra a…") },
        text = {
            if (conversations.isEmpty()) {
                Text(
                    "Nessuna conversazione disponibile",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                ) {
                    items(conversations) { (pubkey, name) ->
                        TextButton(
                            onClick = { onConfirm(pubkey) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(name, modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Start)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Annulla") }
        }
    )
}

// ─── MessageInputBar ──────────────────────────────────────────────────────────

@Composable
private fun MessageInputBar(
    text: String, onTextChange: (String) -> Unit,
    onSend: () -> Unit, sending: Boolean, enabled: Boolean
) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            OutlinedTextField(
                value = text, onValueChange = onTextChange,
                placeholder = { Text("Scrivi un messaggio…") },
                modifier = Modifier.weight(1f), enabled = enabled,
                maxLines = 5, shape = RoundedCornerShape(24.dp)
            )
            Spacer(Modifier.width(8.dp))
            if (sending) {
                CircularProgressIndicator(Modifier.size(40.dp).padding(8.dp), strokeWidth = 2.dp)
            } else {
                FilledIconButton(onClick = onSend, enabled = text.isNotBlank() && enabled) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Invia")
                }
            }
        }
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

private fun formatMessageTime(epochSeconds: Long): String =
    SimpleDateFormat("HH:mm", Locale.ITALIAN).format(Date(epochSeconds * 1000))
