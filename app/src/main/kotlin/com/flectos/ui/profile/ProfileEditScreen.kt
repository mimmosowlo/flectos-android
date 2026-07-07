package com.flectos.ui.profile

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditScreen(onBack: () -> Unit, viewModel: ProfileEditViewModel = hiltViewModel()) {
    val fields by viewModel.fields.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val saving by viewModel.saving.collectAsState()
    val uploading by viewModel.uploading.collectAsState()
    val error by viewModel.error.collectAsState()
    val saved by viewModel.saved.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Al salvataggio riuscito torna indietro.
    LaunchedEffect(saved) { if (saved) onBack() }

    fun handleUri(uri: android.net.Uri?, field: String) {
        uri ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) c.getString(idx) else "image"
                    } else "image"
                } ?: "image"
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                withContext(Dispatchers.Main) { viewModel.uploadImage(bytes, mime, name, field) }
            }
        }
    }
    val pictureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { handleUri(it, "picture") }
    val bannerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { handleUri(it, "banner") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Modifica profilo") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro") }
                },
                actions = {
                    TextButton(onClick = { viewModel.save() }, enabled = !saving && !loading) {
                        Text(if (saving) "Salvataggio…" else "Salva")
                    }
                }
            )
        }
    ) { padding ->
        if (loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Banner (cliccabile per caricare) + avatar sovrapposto.
            Box {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { bannerLauncher.launch(arrayOf("image/*")) }
                ) {
                    val banner = fields["banner"]
                    if (!banner.isNullOrBlank()) {
                        AsyncImage(model = banner, contentDescription = "Banner",
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(if (uploading == "banner") "Caricamento…" else "🖼 Tocca per il banner",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Surface(
                    Modifier
                        .padding(start = 16.dp)
                        .offset(y = 78.dp)
                        .size(64.dp)
                        .clip(CircleShape)
                        .clickable { pictureLauncher.launch(arrayOf("image/*")) },
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.surface)
                ) {
                    val pic = fields["picture"]
                    if (!pic.isNullOrBlank()) {
                        AsyncImage(model = pic, contentDescription = "Avatar",
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            Text(if (uploading == "picture") "…" else "📷")
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            field("Nome visualizzato", "display_name", fields, viewModel)
            field("Username", "name", fields, viewModel)
            field("Bio", "about", fields, viewModel, singleLine = false)
            field("Avatar (URL)", "picture", fields, viewModel)
            field("Banner (URL)", "banner", fields, viewModel)
            field("NIP-05", "nip05", fields, viewModel)
            field("Lightning (lud16)", "lud16", fields, viewModel)
            field("Sito web", "website", fields, viewModel, keyboard = KeyboardType.Uri)
        }
    }
}

@Composable
private fun field(
    label: String,
    key: String,
    fields: Map<String, String>,
    viewModel: ProfileEditViewModel,
    singleLine: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = fields[key] ?: "",
        onValueChange = { viewModel.setField(key, it) },
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth()
    )
}
