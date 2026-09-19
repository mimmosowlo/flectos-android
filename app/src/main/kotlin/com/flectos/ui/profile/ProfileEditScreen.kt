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
import androidx.compose.ui.res.stringResource
import com.flectos.R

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
                title = { Text(stringResource(R.string.profile_edit_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.common_back)
                    ) }
                },
                actions = {
                    TextButton(onClick = { viewModel.save() }, enabled = !saving && !loading) {
                        Text(
                            if (saving) stringResource(R.string.profile_saving)
                            else stringResource(R.string.common_save)
                        )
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
                        AsyncImage(
                            model = banner,
                            contentDescription = stringResource(R.string.profile_banner),
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    if (uploading == "banner") stringResource(R.string.profile_uploading)
                                    else stringResource(R.string.profile_banner_hint),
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
                        AsyncImage(
                            model = pic,
                            contentDescription = stringResource(R.string.profile_avatar),
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            Text(if (uploading == "picture") "…" else "📷")
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))

            error?.let { errore ->
                Text(
                    stringResource(errore.messaggio, errore.dettaglio.orEmpty()),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            field(stringResource(R.string.profile_field_display_name), "display_name", fields, viewModel)
            field(stringResource(R.string.profile_field_username), "name", fields, viewModel)
            field(stringResource(R.string.profile_field_bio), "about", fields, viewModel, singleLine = false)
            field(stringResource(R.string.profile_field_avatar_url), "picture", fields, viewModel)
            field(stringResource(R.string.profile_field_banner_url), "banner", fields, viewModel)
            field(stringResource(R.string.profile_field_nip05), "nip05", fields, viewModel)
            field(stringResource(R.string.profile_field_lightning), "lud16", fields, viewModel)
            field(
                stringResource(R.string.profile_field_website),
                "website",
                fields,
                viewModel,
                keyboard = KeyboardType.Uri
            )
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
