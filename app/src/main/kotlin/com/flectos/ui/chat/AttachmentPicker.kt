package com.flectos.ui.chat

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.flectos.R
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
