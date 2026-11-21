package com.flectos.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.flectos.util.ErroreUi
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.flectos.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Selettore foto gruppo: cerchio cliccabile che apre il picker immagini,
 * legge i byte e li passa a `onPick` (l'upload NIP-96 avviene nel ViewModel).
 * Mostra la foto corrente (Coil), lo spinner durante l'upload, o l'iniziale.
 */
@Composable
fun GroupPicturePicker(
    picture: String?,
    name: String,
    uploading: Boolean,
    onPick: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    var readError by remember { mutableStateOf<ErroreUi?>(null) }
    val picker = rememberAttachmentPicker(
        { bytes, mime, name -> readError = null; onPick(bytes, mime, name) },
        { readError = it }, arrayOf("image/*"),
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .clickable(enabled = !uploading && !picker.reading) { readError = null; picker.open() },
            contentAlignment = Alignment.Center
        ) {
            when {
                uploading || picker.reading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White)
                picture != null -> AsyncImage(
                    model = picture,
                    contentDescription = stringResource(R.string.group_picture),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                else -> Text(
                    text = name.trim().take(1).uppercase().ifBlank { "?" },
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        }
        readError?.let { Text(stringResource(it.messaggio), color = MaterialTheme.colorScheme.error) }
        if (picture != null && !uploading) {
            TextButton(onClick = onRemove) {
                Text(stringResource(R.string.group_remove_picture), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
