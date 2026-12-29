package com.flectos.ui.chat

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.flectos.R
import com.flectos.ui.navigation.IncomingShare
import com.flectos.util.AttachmentTooLargeException
import com.flectos.util.ErroreUi
import com.flectos.util.SafeMime
import com.flectos.util.readAttachmentBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class AttachmentPickerState(val reading: Boolean, val open: () -> Unit)
internal data class SelectedAttachment(val bytes: ByteArray, val mime: String, val name: String)

/** Legge un allegato da [uri] con tetto rigido su byte letti (condiviso tra picker e Share Target). */
internal suspend fun readAttachmentFromUri(
    resolver: ContentResolver,
    uri: Uri,
    fallbackMime: String = "application/octet-stream",
    fallbackName: String = "upload",
): SelectedAttachment = withContext(Dispatchers.IO) {
    var name = fallbackName
    var size: Long? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameColumn >= 0) name = cursor.getString(nameColumn)?.takeIf { it.isNotBlank() } ?: name
            val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn).takeIf { it >= 0 }
        }
    }
    val context = currentCoroutineContext()
    val bytes = (resolver.openInputStream(uri) ?: throw IOException("Attachment stream unavailable")).use {
        readAttachmentBytes(it, size) { context.ensureActive() }
    }
    val mime = SafeMime.normalizeDeclared(resolver.getType(uri) ?: fallbackMime)
    val safeName = SafeMime.sanitizeFileName(name, mime)
    SelectedAttachment(bytes, mime, safeName)
}

/** Shared DM/group picker: one bounded read at a time, with visible failures. */
@Composable
internal fun rememberAttachmentPicker(
    onSelected: (ByteArray, String, String) -> Unit,
    onFailure: (ErroreUi) -> Unit,
    mimeTypes: Array<String> = arrayOf("*/*"),
): AttachmentPickerState {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val reading = remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || reading.value) return@rememberLauncherForActivityResult
        reading.value = true
        scope.launch {
            try {
                val selected = readAttachmentFromUri(resolver, uri)
                onSelected(selected.bytes, selected.mime, selected.name)
            } catch (e: CancellationException) {
                throw e
            } catch (_: AttachmentTooLargeException) {
                onFailure(ErroreUi(R.string.chat_attachment_too_large))
            } catch (_: Exception) {
                onFailure(ErroreUi(R.string.chat_attachment_read_failed))
            } finally {
                reading.value = false
            }
        }
    }
    return AttachmentPickerState(reading.value) {
        if (!reading.value) launcher.launch(mimeTypes)
    }
}

/**
 * Drains a queued list of attachment URIs one at a time without cancelling the
 * in-flight IO read when the queue updates. Resets the queue cleanly on error.
 */
@Composable
internal fun AttachmentQueueProcessorEffect(
    queue: List<IncomingShare.SharedFile>,
    pendingAttachment: SelectedAttachment?,
    paused: Boolean,
    resolver: ContentResolver,
    onReadingChange: (Boolean) -> Unit,
    onAttachmentReady: (SelectedAttachment) -> Unit,
    onQueueUpdate: (List<IncomingShare.SharedFile>) -> Unit,
    onError: (ErroreUi) -> Unit,
) {
    val head = queue.firstOrNull()
    val currentQueue by rememberUpdatedState(queue)
    val currentOnReadingChange by rememberUpdatedState(onReadingChange)
    val currentOnAttachmentReady by rememberUpdatedState(onAttachmentReady)
    val currentOnQueueUpdate by rememberUpdatedState(onQueueUpdate)
    val currentOnError by rememberUpdatedState(onError)

    LaunchedEffect(head, pendingAttachment, paused) {
        if (head == null || pendingAttachment != null || paused) return@LaunchedEffect
        currentOnReadingChange(true)
        try {
            val selected = readAttachmentFromUri(
                resolver = resolver,
                uri = head.uri,
                fallbackMime = head.mimeType,
                fallbackName = head.displayName,
            )
            currentOnAttachmentReady(selected)
            currentOnQueueUpdate(currentQueue.drop(1))
        } catch (e: CancellationException) {
            throw e
        } catch (_: AttachmentTooLargeException) {
            currentOnError(ErroreUi(R.string.chat_attachment_too_large))
            currentOnQueueUpdate(emptyList())
        } catch (_: Exception) {
            currentOnError(ErroreUi(R.string.chat_attachment_read_failed))
            currentOnQueueUpdate(emptyList())
        } finally {
            currentOnReadingChange(false)
        }
    }
}

/** Multi-file document picker: returns selected URIs to enqueue sequentially with previews. */
@Composable
internal fun rememberMultiAttachmentPicker(
    onSelectedUris: (List<Uri>) -> Unit,
    mimeTypes: Array<String> = arrayOf("*/*"),
): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onSelectedUris(uris)
    }
    return { launcher.launch(mimeTypes) }
}
