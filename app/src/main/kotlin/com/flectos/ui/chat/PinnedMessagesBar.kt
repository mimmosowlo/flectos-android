package com.flectos.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.local.PinnedMessageRow
import com.flectos.domain.geo.Geohash

@Composable
private fun pinPreviewText(row: PinnedMessageRow): String {
    val trimmed = row.content.trim()
    if (trimmed.isNotEmpty()) {
        return if (Geohash.parseGeoUri(trimmed) != null) {
            stringResource(R.string.location_default_label)
        } else {
            trimmed
        }
    }
    return when (row.mediaType) {
        "image" -> stringResource(R.string.chat_image)
        "audio" -> stringResource(R.string.drive_attachment_audio)
        "video" -> stringResource(R.string.chat_video)
        "file" -> row.mediaName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_attachment)
        else -> stringResource(R.string.chat_attachment)
    }
}

@Composable
fun PinnedMessagesBar(
    messages: List<PinnedMessageRow>,
    senderLabelFor: (PinnedMessageRow) -> String?,
    onJump: (messageId: String) -> Unit,
    onUnpin: ((targetId: String) -> Unit)? = null,
) {
    var activeIndex by remember { mutableIntStateOf(0) }
    var listOpen by remember { mutableStateOf(false) }

    LaunchedEffect(messages.size) {
        if (messages.isEmpty()) {
            activeIndex = 0
            listOpen = false
        } else if (activeIndex >= messages.size) {
            activeIndex = 0
        }
    }

    if (messages.isEmpty()) return

    val safeIndex = if (activeIndex < messages.size) activeIndex else 0
    val active = messages[safeIndex]
    val activeSender = senderLabelFor(active)
    val activePreview = pinPreviewText(active)
    val title = if (messages.size > 1) {
        stringResource(R.string.chat_pin_banner_title_count, safeIndex + 1, messages.size)
    } else {
        stringResource(R.string.chat_pin_banner_title)
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(IntrinsicSize.Min)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            onJump(active.messageId)
                            if (messages.size > 1) {
                                activeIndex = (safeIndex + 1) % messages.size
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.primary)
                    )
                    Icon(
                        Icons.Default.PushPin,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (!activeSender.isNullOrBlank()) "$activeSender: $activePreview" else activePreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (messages.size > 1) {
                    IconButton(
                        onClick = { listOpen = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.chat_pin_show_all),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (onUnpin != null) {
                    IconButton(
                        onClick = { onUnpin(active.targetId) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.chat_pin_unpin),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }

    if (listOpen) {
        AlertDialog(
            onDismissRequest = { listOpen = false },
            title = { Text(stringResource(R.string.chat_pin_modal_title, messages.size)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    messages.forEachIndexed { idx, row ->
                        val sender = senderLabelFor(row)
                        val preview = pinPreviewText(row)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    listOpen = false
                                    onJump(row.messageId)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                if (!sender.isNullOrBlank()) {
                                    Text(
                                        text = sender,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = preview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (onUnpin != null) {
                                IconButton(
                                    onClick = { onUnpin(row.targetId) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.chat_pin_unpin),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                        if (idx < messages.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { listOpen = false }) {
                    Text(stringResource(R.string.common_close))
                }
            },
        )
    }
}
