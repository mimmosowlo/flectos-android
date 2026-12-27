package com.flectos.ui.drive

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import com.flectos.util.SafeMime
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import java.io.File
import androidx.compose.ui.res.stringResource
import com.flectos.R

/**
 * Anteprima in-app di un file del Drive (già decifrato in cache): immagine, video,
 * audio, PDF, testo. Tipi non gestiti → apertura con app esterna (FileProvider).
 * Parità web (eba77f2).
 */
@Composable
fun DrivePreviewDialog(data: PreviewData, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val context = androidx.compose.ui.platform.LocalContext.current
        // FL-83: se l'apertura esterna fallisce (nessuna root del FileProvider
        // copre il file, oppure nessuna app sa aprire quel MIME) va DETTO.
        // Prima l'errore finiva in un `runCatching` senza `onFailure`: l'utente
        // toccava «apri con app esterna» e non succedeva niente, senza sapere
        // perche'. Lo stato vive qui, e tutte le vie di apertura lo aggiornano.
        var erroreApertura by remember { mutableStateOf(false) }
        val apriEsternamente: () -> Unit = {
            // Ogni tentativo riparte pulito: senza questo, un errore del primo
            // tentativo resterebbe a schermo anche se il secondo riesce, e
            // direbbe una cosa falsa.
            erroreApertura = false
            if (!openExternally(context, data)) erroreApertura = true
        }
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // Barra superiore
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.common_close)) }
                    Text(
                        data.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = apriEsternamente) { Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        stringResource(R.string.drive_open_external)
                    ) }
                }
                if (erroreApertura) {
                    Text(
                        stringResource(R.string.drive_open_external_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    key(data.file, data.category) {
                    when (data.category) {
                        "image" -> AsyncImage(
                            model = data.file,
                            contentDescription = data.name,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
                        )
                        "text" -> TextPreview(data.file)
                        "audio" -> DriveAudioPlayer(data.file.absolutePath)
                        "video" -> AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    setVideoPath(data.file.absolutePath)
                                    val mc = MediaController(ctx); mc.setAnchorView(this); setMediaController(mc)
                                    setOnPreparedListener { it.isLooping = false; start() }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(320.dp),
                        )
                        "pdf" -> PdfPreview(data.file, onFallback = apriEsternamente)
                        else -> ExternalOnly(onOpen = apriEsternamente)
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextPreview(file: File) {
    val excerpt by produceState<Result<TextExcerpt>?>(null, file) {
        value = try {
            Result.success(withContext(Dispatchers.IO) { file.bufferedReader().use { readTextExcerpt(it) } })
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val current = excerpt
    if (current == null) {
        CircularProgressIndicator()
    } else {
        val content = current.getOrNull()
        val text = content?.text ?: stringResource(R.string.drive_text_unreadable)
        Text(
            if (content?.truncated == true) text + "\n\n" + stringResource(R.string.drive_text_truncated) else text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        )
    }
}

@Composable
private fun ExternalOnly(onOpen: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
        Text(
            stringResource(R.string.drive_preview_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(8.dp))
        androidx.compose.material3.Button(onClick = onOpen) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.drive_open_external))
        }
    }
}

@Composable
private fun PdfPreview(file: File, onFallback: () -> Unit) {
    // Page navigation bounds memory independently of page count. Open/render/close
    // are serialized off-main; no renderer survives dismissal or rotation.
    var pageIndex by remember(file) { mutableIntStateOf(0) }
    val renderMutex = remember(file) { Mutex() }
    val pageCount by produceState<Int?>(null, file) {
        value = try {
            withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { it.pageCount }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { 0 }
    }
    when (val count = pageCount) {
        null -> CircularProgressIndicator()
        0 -> ExternalOnly(onOpen = onFallback)
        else -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val pixels = with(LocalDensity.current) { maxWidth.roundToPx() }
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.TextButton(onClick = { pageIndex-- }, enabled = pageIndex > 0) {
                        Text(stringResource(R.string.drive_previous_page))
                    }
                    Text(stringResource(R.string.drive_page_number, pageIndex + 1, count))
                    androidx.compose.material3.TextButton(onClick = { pageIndex++ }, enabled = pageIndex + 1 < count) {
                        Text(stringResource(R.string.drive_next_page))
                    }
                }
                // A new page gets fresh loading/error state. Never recycle a
                // bitmap handed to Compose: rendering can still reference it.
                key(file, pageIndex, pixels) {
                    PdfPage(file, pageIndex, pixels, renderMutex, Modifier.weight(1f), onFallback)
                }
            }
        }
    }
}

@Composable
private fun PdfPage(file: File, index: Int, pixels: Int, mutex: Mutex, modifier: Modifier, onFallback: () -> Unit) {
    val bitmap by produceState<Result<Bitmap>?>(null) {
        var rendered: Bitmap? = null
        var published = false
        try {
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    coroutineContext.ensureActive()
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                        PdfRenderer(fd).use { renderer ->
                            renderer.openPage(index).use { page ->
                                val (w, h) = pdfPreviewSize(page.width, page.height, pixels)
                                rendered = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                                    it.eraseColor(AColor.WHITE)
                                    page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }
                            }
                        }
                    }
                }
            }
            coroutineContext.ensureActive()
            value = Result.success(checkNotNull(rendered))
            published = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { value = Result.failure(e) }
        finally { if (!published) rendered?.recycle() }
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val current = bitmap
        when {
            current == null -> CircularProgressIndicator()
            current.isFailure -> ExternalOnly(onOpen = onFallback)
            else -> Image(bitmap = current.getOrThrow().asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(8.dp))
        }
    }
}

@Composable
private fun DriveAudioPlayer(path: String) {
    var isPlaying by remember(path) { mutableStateOf(false) }
    var isLoading by remember(path) { mutableStateOf(false) }
    var isPrepared by remember(path) { mutableStateOf(false) }
    val player = remember(path) { MediaPlayer() }

    DisposableEffect(path) {
        player.setOnPreparedListener { isPrepared = true; isLoading = false; isPlaying = true; it.start() }
        player.setOnCompletionListener { isPlaying = false }
        player.setOnErrorListener { _, _, _ -> isLoading = false; isPlaying = false; isPrepared = false; runCatching { player.reset() }; true }
        onDispose { runCatching { player.stop() }; runCatching { player.release() } }
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isLoading) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
        } else {
            IconButton(
                onClick = {
                    when {
                        isPlaying -> { player.pause(); isPlaying = false }
                        isPrepared -> { player.start(); isPlaying = true }
                        else -> runCatching { isLoading = true; player.setDataSource(path); player.prepareAsync() }
                            .onFailure { isLoading = false }
                    }
                },
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) stringResource(R.string.chat_pause)
                    else stringResource(R.string.chat_play),
                    modifier = Modifier.size(40.dp),
                )
            }
        }
        Text(
            if (isPlaying) stringResource(R.string.drive_playing)
            else stringResource(R.string.drive_tap_to_play),
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

/**
 * Apre il file decifrato con un'app esterna e dice se ci e' riuscita (FL-83).
 *
 * Torna `false` quando l'apertura non parte, per due motivi diversi:
 *  - `FileProvider.getUriForFile` lancia `IllegalArgumentException` se nessuna
 *    root di `file_paths.xml` copre il file (era il caso di `drive_preview/`);
 *  - `startActivity`/`createChooser` lanciano `ActivityNotFoundException` se
 *    nessuna app installata gestisce il MIME.
 *
 * Il chiamante DEVE mostrare l'errore: inghiottirlo rendeva la condivisione un
 * no-op silenzioso, e l'utente non sapeva ne' cosa era successo ne' cosa fare.
 */
private fun openExternally(context: android.content.Context, data: PreviewData): Boolean =
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", data.file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            // SECURITY: il MIME salvato su disco deriva da un tag dichiarato dal
            // proprietario del blob (chi ha uploadato). Non è fidato: passa
            // attraverso SafeMime prima di finire in un Intent esterno. Vedi
            // SafeMime per il razionale (stored XSS via image/svg+xml / text/html).
            setDataAndType(uri, SafeMime.sanitize(data.mime))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, context.getString(R.string.chat_open_with))
        )
    }.isSuccess
