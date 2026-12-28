package com.flectos.ui.chat

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.util.Date
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.util.ErroreUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun ReactionRow(emojis: List<String>) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        emojis.forEach { emoji ->
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(emoji, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun DateSeparator(date: String) {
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

@Composable
internal fun ReplyPreviewBanner(senderLabel: String, previewText: String, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(36.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    senderLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    previewText.ifBlank { stringResource(R.string.chat_attachment) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.chat_cancel_reply),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@Composable
internal fun ReplyQuote(preview: String, sender: String, isOwn: Boolean, textColor: Color, onOpen: (() -> Unit)?) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (isOwn)
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        else
            MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth().then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(bottom = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(6.dp)
                .height(IntrinsicSize.Min)
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(
                        if (isOwn) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.primary,
                        RoundedCornerShape(2.dp)
                    )
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    sender,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isOwn) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                            else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    preview.take(80),
                    style = MaterialTheme.typography.bodySmall,
                    color = textColor.copy(alpha = 0.7f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

}

/** Shared swipe threshold, haptic trigger, selection and long-press behavior. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatBubbleGestureRow(
    isOwn: Boolean, isSelected: Boolean, isHighlighted: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, onReply: () -> Unit,
    swipeEnabled: Boolean = true,
    onDoubleClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val threshold = remember(density) { with(density) { 80.dp.toPx() } }
    var offset by remember { mutableFloatStateOf(0f) }
    val animation = remember { Animatable(0f) }
    var snapping by remember { mutableStateOf(false) }
    var fired by remember { mutableStateOf(false) }
    val visual = if (snapping) animation.value else offset
    fun snapBack() {
        scope.launch {
            snapping = true
            animation.snapTo(offset)
            animation.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
            offset = 0f; snapping = false
        }
    }
    val background by animateColorAsState(when {
        isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        isHighlighted -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
        else -> Color.Transparent
    }, tween(400), label = "bubble_bg")
    Box(Modifier.fillMaxWidth()) {
        Icon(Icons.AutoMirrored.Filled.Reply, null, Modifier.align(Alignment.CenterStart)
            .padding(start = 12.dp).size(24.dp).alpha((visual / threshold).coerceIn(0f, 1f)),
            tint = MaterialTheme.colorScheme.primary)
        Row(Modifier.fillMaxWidth().offset { IntOffset(visual.roundToInt(), 0) }.background(background)
            .pointerInput(swipeEnabled) {
                if (!swipeEnabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { fired = false; snapping = false },
                    onDragEnd = { if (!fired) snapBack() },
                    onDragCancel = { snapBack() },
                ) { change, delta ->
                    change.consume()
                    offset = (offset + delta).coerceIn(0f, threshold * 1.3f)
                    if (!fired && offset >= threshold) {
                        fired = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onReply(); snapBack()
                    }
                }
            }.combinedClickable(onClick = onClick, onLongClick = onLongClick, onDoubleClick = onDoubleClick),
            horizontalArrangement = if (isOwn) Arrangement.End else Arrangement.Start,
            content = content)
    }
}

/** Common typing field; the screens retain their focus and send-permission policy. */
@Composable
internal fun ChatComposerField(
    value: String, onValueChange: (String) -> Unit, enabled: Boolean,
    modifier: Modifier = Modifier, colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
) {
    OutlinedTextField(value = value, onValueChange = onValueChange, enabled = enabled,
        modifier = modifier, colors = colors, maxLines = 5, shape = RoundedCornerShape(24.dp),
        placeholder = { Text(stringResource(R.string.chat_input_placeholder)) })
}

@Composable
internal fun ChatComposerField(
    value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, enabled: Boolean,
    modifier: Modifier = Modifier, colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
) {
    OutlinedTextField(value = value, onValueChange = onValueChange, enabled = enabled,
        modifier = modifier, colors = colors, maxLines = 5, shape = RoundedCornerShape(24.dp),
        placeholder = { Text(stringResource(R.string.chat_input_placeholder)) })
}

internal val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

internal val EPHEMERAL_OPTIONS = listOf(
    R.string.chat_ephemeral_off to 0,
    R.string.chat_ephemeral_1h to 3600,
    R.string.chat_ephemeral_1d to 86400,
    R.string.chat_ephemeral_1w to 604800,
)

@Composable
internal fun formatMessageTime(epochSeconds: Long): String {
    // 24 ore in italiano, 12 con AM/PM in inglese americano: e' la differenza che
    // il GLOSSARIO §4.4 mette in tabella, e a decidere e' il sistema.
    val locale = LocalConfiguration.current.locales[0]
    return java.text.DateFormat
        .getTimeInstance(java.text.DateFormat.SHORT, locale)
        .format(Date(epochSeconds * 1000))
}

internal fun copySensitiveText(
    context: android.content.Context,
    text: String,
    label: String = "flectos",
) {
    com.flectos.util.copiaSegretoNegliAppunti(context, label, text)
}

@Composable
internal fun ForwardDialog(
    conversations: List<Pair<String, String>>,
    groups: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onConfirmContact: (String) -> Unit,
    onConfirmGroup: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_forward_to)) },
        text = {
            if (conversations.isEmpty() && groups.isEmpty()) {
                Text(
                    stringResource(R.string.chat_no_conversations),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    items(conversations, key = { "dm_${it.first}" }) { (pubkey, name) ->
                        TextButton(
                            onClick = { onConfirmContact(pubkey) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                name,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Start,
                            )
                        }
                    }
                    if (groups.isNotEmpty()) {
                        item(key = "forward_groups_header") {
                            Text(
                                stringResource(R.string.conv_groups_header),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp, start = 12.dp),
                            )
                        }
                        items(groups, key = { "grp_${it.first}" }) { (groupId, name) ->
                            TextButton(
                                onClick = { onConfirmGroup(groupId) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Group,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        name,
                                        modifier = Modifier.weight(1f),
                                        textAlign = TextAlign.Start,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
internal fun VoiceRecorderButton(
    enabled: Boolean,
    onRecordingComplete: (ByteArray, String, String) -> Unit,
    onFailure: (ErroreUi) -> Unit,
    onRecordingChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isRecording by remember { mutableStateOf(false) }
    LaunchedEffect(isRecording) { onRecordingChange(isRecording) }
    var isPaused by remember { mutableStateOf(false) }
    val recorderRef = remember { mutableStateOf<MediaRecorder?>(null) }
    val tempFile = remember { mutableStateOf<File?>(null) }
    var secondi by remember { mutableIntStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) return@rememberLauncherForActivityResult
        try {
            startAudioRecording(context, recorderRef, tempFile)
            secondi = 0
            isPaused = false
            isRecording = true
            onRecordingChange(true)
        } catch (_: Exception) {
            onFailure(ErroreUi(R.string.chat_attachment_read_failed))
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recorderRef.value?.release() }
            recorderRef.value = null
            isRecording = false
            isPaused = false
            onRecordingChange(false)
            tempFile.value?.delete()
            tempFile.value = null
        }
    }

    LaunchedEffect(isRecording, isPaused) {
        if (!isRecording) {
            secondi = 0
            return@LaunchedEffect
        }
        while (isRecording && !isPaused) {
            delay(1000)
            secondi++
        }
    }

    if (isRecording) {
        IconButton(
            onClick = {
                runCatching { recorderRef.value?.stop() }
                runCatching { recorderRef.value?.release() }
                recorderRef.value = null
                isRecording = false
                isPaused = false
                onRecordingChange(false)
                tempFile.value?.delete()
                tempFile.value = null
            },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.chat_cancel_recording))
        }
        IconButton(
            onClick = {
                val rec = recorderRef.value ?: return@IconButton
                if (isPaused) {
                    runCatching { rec.resume(); isPaused = false }
                } else {
                    runCatching { rec.pause(); isPaused = true }
                }
            },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                contentDescription = stringResource(
                    if (isPaused) R.string.chat_resume_recording else R.string.chat_pause_recording,
                ),
            )
        }
        Text(
            "%d:%02d".format(secondi / 60, secondi % 60),
            color = if (isPaused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelLarge,
        )
    }

    IconButton(
        onClick = {
            if (isRecording) {
                runCatching { recorderRef.value?.stop() }
                runCatching { recorderRef.value?.release() }
                recorderRef.value = null
                isRecording = false
                isPaused = false
                onRecordingChange(false)
                val file = tempFile.value
                if (file != null && file.exists() && file.length() > 0) {
                    val mimeType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "audio/mp4" else "audio/3gpp"
                    val ext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "mp4" else "3gp"
                    tempFile.value = null
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        try {
                            val bytes = withContext(Dispatchers.IO) {
                                val task = kotlinx.coroutines.currentCoroutineContext()
                                com.flectos.util.readTemporaryAttachmentFile(file) { task.ensureActive() }
                            }
                            onRecordingComplete(bytes, mimeType, "voice-${System.currentTimeMillis()}.$ext")
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: com.flectos.util.AttachmentTooLargeException) {
                            onFailure(ErroreUi(R.string.chat_attachment_too_large))
                        } catch (_: Exception) {
                            onFailure(ErroreUi(R.string.chat_attachment_read_failed))
                        } finally {
                            file.delete()
                        }
                    }
                } else {
                    file?.delete()
                    tempFile.value = null
                }
            } else {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    try {
                        startAudioRecording(context, recorderRef, tempFile)
                        secondi = 0
                        isPaused = false
                        isRecording = true
                        onRecordingChange(true)
                    } catch (_: Exception) {
                        onFailure(ErroreUi(R.string.chat_attachment_read_failed))
                    }
                } else {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
        enabled = enabled,
        modifier = Modifier.size(40.dp),
    ) {
        Icon(
            if (isRecording) Icons.Default.MicOff else Icons.Default.Mic,
            contentDescription = if (isRecording) stringResource(R.string.chat_stop_recording)
            else stringResource(R.string.chat_start_recording),
            tint = if (isRecording) MaterialTheme.colorScheme.error
            else if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.outline,
        )
    }
}

private fun startAudioRecording(
    context: Context,
    recorderRef: MutableState<MediaRecorder?>,
    tempFileRef: MutableState<File?>,
) {
    runCatching { recorderRef.value?.stop() }
    runCatching { recorderRef.value?.release() }
    recorderRef.value = null

    tempFileRef.value?.delete()
    val file = File.createTempFile("voice_", ".tmp", context.cacheDir)
    tempFileRef.value = file
    val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }
    try {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaRecorder.OutputFormat.MPEG_4
            else MediaRecorder.OutputFormat.THREE_GPP,
        )
        recorder.setAudioEncoder(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaRecorder.AudioEncoder.AAC
            else MediaRecorder.AudioEncoder.AMR_NB,
        )
        recorder.setOutputFile(file.absolutePath)
        recorder.setMaxFileSize(com.flectos.util.MAX_ATTACHMENT_BYTES)
        recorder.prepare()
        recorder.start()
        recorderRef.value = recorder
    } catch (error: Exception) {
        runCatching { recorder.release() }
        file.delete()
        tempFileRef.value = null
        throw error
    }
}
