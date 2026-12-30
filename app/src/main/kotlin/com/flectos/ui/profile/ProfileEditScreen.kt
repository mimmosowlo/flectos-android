package com.flectos.ui.profile

import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.filled.CameraAlt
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.flectos.R
import com.flectos.ui.chat.rememberAttachmentPicker
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditScreen(onBack: () -> Unit, viewModel: ProfileEditViewModel = hiltViewModel()) {
    val fields by viewModel.fields.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val uploading by viewModel.uploading.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    val hasUnsavedChanges by viewModel.hasUnsavedChanges.collectAsStateWithLifecycle()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val localPicture by viewModel.localPicture.collectAsStateWithLifecycle()
    val localBanner by viewModel.localBanner.collectAsStateWithLifecycle()
    var showDiscardDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = hasUnsavedChanges && !saving) {
        showDiscardDialog = true
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.profile_discard_title)) },
            text = { Text(stringResource(R.string.profile_discard_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardDialog = false
                    onBack()
                }) {
                    Text(stringResource(R.string.profile_discard_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    // Al salvataggio riuscito torna indietro.
    LaunchedEffect(saved) { if (saved) onBack() }
    val picturePicker = rememberAttachmentPicker(
        { bytes, mime, name -> viewModel.uploadImage(bytes, mime, name, "picture") },
        viewModel::reportImageReadError, arrayOf("image/*"),
    )
    val bannerPicker = rememberAttachmentPicker(
        { bytes, mime, name -> viewModel.uploadImage(bytes, mime, name, "banner") },
        viewModel::reportImageReadError, arrayOf("image/*"),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.profile_edit_title)) },
                navigationIcon = {
                    IconButton(onClick = {
                        if (hasUnsavedChanges && !saving) showDiscardDialog = true else onBack()
                    }) { Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.common_back)
                    ) }
                },
                actions = {
                    TextButton(onClick = { viewModel.save() }, enabled = !saving && !loading && uploading == null) {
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Banner (cliccabile per caricare) + avatar sovrapposto senza .offset()
            // così tutta l'area 64×64dp dell'avatar resta dentro i bounds cliccabili.
            val changeBannerLabel = stringResource(R.string.profile_change_banner)
            val changeAvatarLabel = stringResource(R.string.profile_change_avatar)
            Box(Modifier.fillMaxWidth().height(142.dp)) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClickLabel = changeBannerLabel, role = Role.Button) { bannerPicker.open() }
                ) {
                    val banner = fields["banner"]
                    val bannerModel: Any? = localBanner ?: banner?.takeIf { it.isNotBlank() && showExternalAvatars }
                    if (bannerModel != null) {
                        AsyncImage(
                            model = bannerModel,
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
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp)
                        .size(64.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = changeAvatarLabel, role = Role.Button) { picturePicker.open() },
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.surface)
                ) {
                    val pic = fields["picture"]
                    val picModel: Any? = localPicture ?: pic?.takeIf { it.isNotBlank() && showExternalAvatars }
                    if (picModel != null) {
                        AsyncImage(
                            model = picModel,
                            contentDescription = stringResource(R.string.profile_avatar),
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            if (uploading == "picture") {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.CameraAlt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            error?.let { errore ->
                Text(
                    stringResource(errore.messaggio, errore.dettaglio.orEmpty()),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            ProfileField(stringResource(R.string.profile_field_display_name), "display_name", fields, viewModel)
            ProfileField(stringResource(R.string.profile_field_username), "name", fields, viewModel)
            ProfileField(stringResource(R.string.profile_field_bio), "about", fields, viewModel, singleLine = false)
            ProfileField(stringResource(R.string.profile_field_avatar_url), "picture", fields, viewModel)
            ProfileField(stringResource(R.string.profile_field_banner_url), "banner", fields, viewModel)
            ProfileField(stringResource(R.string.profile_field_nip05), "nip05", fields, viewModel)
            ProfileField(stringResource(R.string.profile_field_lightning), "lud16", fields, viewModel)
            ProfileField(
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
private fun ProfileField(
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
