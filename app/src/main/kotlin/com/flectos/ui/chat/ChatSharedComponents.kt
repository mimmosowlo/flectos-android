package com.flectos.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Date
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.flectos.R
import kotlinx.coroutines.launch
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
            .pointerInput(Unit) {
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
            }.combinedClickable(onClick = onClick, onLongClick = onLongClick),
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
