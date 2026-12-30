package com.flectos.ui.chat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.flectos.R
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.remote.MediaAvailability
import com.flectos.data.remote.MediaNotFoundException
import com.flectos.util.SafeMime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.URI
import java.text.DateFormat
import java.util.Date

internal data class ClassifiedMedia(
    val photos: List<MessageEntity>,
    val audioVideo: List<MessageEntity>,
    val files: List<MessageEntity>,
)

private fun isValidHttpsMediaUrl(url: String?): Boolean {
    val trimmed = url?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    return try {
        URI(trimmed).scheme.equals("https", ignoreCase = true)
    } catch (_: Exception) {
        false
    }
}

internal fun classifySharedMedia(
    messages: List<MessageEntity>,
    nowSec: Long = System.currentTimeMillis() / 1000L,
    missingIds: Set<String> = emptySet(),
): ClassifiedMedia {
    val deduped = linkedMapOf<String, MessageEntity>()
    for (msg in messages) {
        if (!isValidHttpsMediaUrl(msg.mediaUrl)) continue
        val exp = msg.expiresAt
        if (exp != null && exp <= nowSec) continue
        if (msg.id in missingIds) continue
        deduped[msg.id] = msg
    }
    val sorted = deduped.values.sortedByDescending { it.createdAt }
    val photos = mutableListOf<MessageEntity>()
    val audioVideo = mutableListOf<MessageEntity>()
    val files = mutableListOf<MessageEntity>()
    for (m in sorted) {
        when (m.mediaType) {
            "image" -> photos.add(m)
            "audio", "video" -> audioVideo.add(m)
            else -> files.add(m)
        }
    }
    return ClassifiedMedia(photos, audioVideo, files)
}

/**
 * Filtra via i media il cui blob remoto non esiste piu' (404/410 o URL non https),
 * eseguendo probe HEAD in parallelo con concorrenza limitata e deduplicazione per URL.
 * Gli esiti [MediaAvailability.UNKNOWN] (offline/timeout/405) vengono mantenuti.
 */
internal suspend fun filterAvailableConversationMedia(
    messages: List<MessageEntity>,
    concurrency: Int = 6,
    checkExists: suspend (String) -> MediaAvailability,
): List<MessageEntity> = coroutineScope {
    // Privacy: probe HEAD zero-consent solo sui propri allegati (isOwn).
    val urls = messages
        .filter { it.isOwn }
        .mapNotNull { it.mediaUrl?.trim()?.takeIf(String::isNotEmpty) }
        .distinct()
    if (urls.isEmpty()) return@coroutineScope messages.filter { !it.mediaUrl.isNullOrBlank() }
    val gate = Semaphore(concurrency.coerceAtLeast(1))
    val results = urls.map { url ->
        async {
            gate.withPermit { url to checkExists(url) }
        }
    }.awaitAll().toMap()
    messages.filter { msg ->
        val url = msg.mediaUrl?.trim()?.takeIf(String::isNotEmpty) ?: return@filter false
        !msg.isOwn || results[url] != MediaAvailability.MISSING
    }
}

private fun formatMediaTimestamp(sec: Long, locale: java.util.Locale): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(sec * 1000L))

private data class GalleryPhotoPreview(
    val message: MessageEntity,
    val model: Any,
    val bytes: ByteArray?,
    val disableDiskCache: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatMediaGallerySheet(
    loadMedia: suspend () -> List<MessageEntity>,
    decryptMedia: suspend (MessageEntity) -> ByteArray,
    onDismiss: () -> Unit,
    onJumpToMessage: (messageId: String) -> Unit,
) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<MessageEntity>?>(null) }
    var missingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedTab by remember { mutableIntStateOf(0) }
    val decryptedCache = remember { mutableStateMapOf<String, ByteArray>() }
    var consentedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var previewPhoto by remember { mutableStateOf<GalleryPhotoPreview?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(SafeMime.OCTET)
    ) { uri ->
        val preview = previewPhoto ?: return@rememberLauncherForActivityResult
        val bytes = preview.bytes ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        val targetName = SafeMime.sanitizeFileName(preview.message.mediaName, preview.message.mediaMime)
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: error("Output stream unavailable")
                    out.use { it.write(bytes) }
                }.isSuccess
            }
            Toast.makeText(
                context,
                if (saved) stringResources.getString(R.string.chat_attachment_saved, targetName)
                else stringResources.getString(R.string.chat_attachment_save_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    LaunchedEffect(Unit) {
        items = runCatching { loadMedia() }.getOrDefault(emptyList())
    }

    val classified = remember(items, missingIds) {
        classifySharedMedia(items.orEmpty(), missingIds = missingIds)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(min = 320.dp, max = 560.dp)
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.chat_gallery_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_close))
                }
            }

            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        val label = stringResource(R.string.chat_gallery_photos)
                        Text(if (classified.photos.isNotEmpty()) "$label (${classified.photos.size})" else label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        val label = stringResource(R.string.chat_gallery_audio_video)
                        Text(if (classified.audioVideo.isNotEmpty()) "$label (${classified.audioVideo.size})" else label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = {
                        val label = stringResource(R.string.chat_gallery_files)
                        Text(if (classified.files.isNotEmpty()) "$label (${classified.files.size})" else label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                )
            }

            if (items == null) {
                Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else {
                when (selectedTab) {
                    0 -> {
                        if (classified.photos.isEmpty()) {
                            GalleryEmptyState(stringResource(R.string.chat_gallery_empty_photos), Modifier.weight(1f))
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth().weight(1f),
                            ) {
                                items(classified.photos, key = { it.id }, contentType = { "photo" }) { msg ->
                                    PhotoGalleryTile(
                                        message = msg,
                                        cachedBytes = decryptedCache[msg.id],
                                        consented = msg.isOwn || decryptedCache.containsKey(msg.id) || msg.id in consentedIds,
                                        onConsent = { consentedIds = consentedIds + msg.id },
                                        onDecoded = { bytes -> decryptedCache[msg.id] = bytes },
                                        onUnavailable = { id -> missingIds = missingIds + id },
                                        decryptMedia = decryptMedia,
                                        onClick = { bytes ->
                                            when {
                                                bytes != null -> {
                                                    previewPhoto = GalleryPhotoPreview(
                                                        message = msg,
                                                        model = bytes,
                                                        bytes = bytes,
                                                        disableDiskCache = true,
                                                    )
                                                }
                                                !msg.mediaUrl.isNullOrBlank() && msg.mediaKey == null -> {
                                                    previewPhoto = GalleryPhotoPreview(
                                                        message = msg,
                                                        model = msg.mediaUrl,
                                                        bytes = null,
                                                        disableDiskCache = true,
                                                    )
                                                }
                                                else -> {
                                                    onDismiss()
                                                    onJumpToMessage(msg.id)
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    1 -> {
                        if (classified.audioVideo.isEmpty()) {
                            GalleryEmptyState(stringResource(R.string.chat_gallery_empty_audio_video), Modifier.weight(1f))
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth().weight(1f),
                            ) {
                                items(classified.audioVideo, key = { it.id }, contentType = { "audio_video" }) { msg ->
                                    GalleryListRow(
                                        icon = if (msg.mediaType == "audio") Icons.Default.Mic else Icons.Default.Videocam,
                                        title = stringResource(
                                            if (msg.mediaType == "audio") R.string.chat_gallery_audio_item
                                            else R.string.chat_gallery_video_item
                                        ),
                                        subtitle = formatMediaTimestamp(msg.createdAt, LocalLocale.current.platformLocale),
                                        onClick = {
                                            onDismiss()
                                            onJumpToMessage(msg.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        if (classified.files.isEmpty()) {
                            GalleryEmptyState(stringResource(R.string.chat_gallery_empty_files), Modifier.weight(1f))
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth().weight(1f),
                            ) {
                                items(classified.files, key = { it.id }, contentType = { "file" }) { msg ->
                                    GalleryListRow(
                                        icon = Icons.Default.AttachFile,
                                        title = msg.mediaName?.takeIf { it.isNotBlank() }
                                            ?: msg.content.trim().ifBlank {
                                                msg.mediaMime?.takeIf { it.isNotBlank() }
                                                    ?: stringResource(R.string.chat_gallery_file_item)
                                            },
                                        subtitle = buildString {
                                            msg.mediaSize?.let {
                                                append(SafeMime.formatSize(it))
                                                append(" · ")
                                            }
                                            append(formatMediaTimestamp(msg.createdAt, LocalLocale.current.platformLocale))
                                        },
                                        onClick = {
                                            onDismiss()
                                            onJumpToMessage(msg.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    previewPhoto?.let { preview ->
        val displayName = SafeMime.sanitizeFileName(preview.message.mediaName, preview.message.mediaMime)
        FullscreenImageDialog(
            model = preview.model,
            disableDiskCache = preview.disableDiskCache,
            title = displayName,
            onSave = preview.bytes?.let { { saveLauncher.launch(displayName) } },
            onDismiss = { previewPhoto = null },
            bottomContent = {
                Button(
                    onClick = {
                        previewPhoto = null
                        onDismiss()
                        onJumpToMessage(preview.message.id)
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 20.dp),
                ) {
                    Text(stringResource(R.string.chat_gallery_jump))
                }
            },
        )
    }
}

@Composable
private fun GalleryEmptyState(message: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PhotoGalleryTile(
    message: MessageEntity,
    cachedBytes: ByteArray?,
    consented: Boolean,
    onConsent: () -> Unit,
    onDecoded: (ByteArray) -> Unit,
    onUnavailable: (String) -> Unit,
    decryptMedia: suspend (MessageEntity) -> ByteArray,
    onClick: (ByteArray?) -> Unit,
) {
    var failed by remember(message.id) { mutableStateOf(false) }
    var loading by remember(message.id) { mutableStateOf(false) }
    var retryTick by remember(message.id) { mutableIntStateOf(0) }
    val isEncrypted = message.mediaKey != null && message.mediaNonce != null
    val context = LocalContext.current

    LaunchedEffect(message.id, cachedBytes, consented, retryTick) {
        if (!consented || cachedBytes != null || !isEncrypted) return@LaunchedEffect
        loading = true
        failed = false
        try {
            val result = runCatching { decryptMedia(message) }
            result.onSuccess { bytes ->
                onDecoded(bytes)
            }.onFailure { err ->
                if (err is MediaNotFoundException) {
                    onUnavailable(message.id)
                } else {
                    failed = true
                }
            }
        } finally {
            loading = false
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable {
                when {
                    !consented -> onConsent()
                    failed -> retryTick++
                    !loading -> onClick(cachedBytes)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            !consented -> {
                Icon(
                    imageVector = if (isEncrypted) Icons.Default.Lock else Icons.Default.Image,
                    contentDescription = stringResource(R.string.chat_load_image),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            cachedBytes != null -> {
                AsyncImage(
                    model = cachedBytes,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            !isEncrypted && !message.mediaUrl.isNullOrBlank() -> {
                val request = remember(message.mediaUrl) {
                    ImageRequest.Builder(context)
                        .data(message.mediaUrl)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            failed -> {
                Icon(
                    Icons.Default.BrokenImage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun GalleryListRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.chat_gallery_jump),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
