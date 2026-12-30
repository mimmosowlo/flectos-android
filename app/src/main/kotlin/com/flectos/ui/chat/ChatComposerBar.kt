package com.flectos.ui.chat

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.location.LocationProvider
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalReducedMotion
import com.flectos.ui.theme.pressScale
import com.flectos.util.ErroreUi

/**
 * Shared compact chat composer (Option B + popover C):
 *   [+] [text field] [camera when text is blank] [mic / send dynamic slot]
 * where [+] opens a compact menu anchored above the button with Attach file and Location.
 */
@Composable
internal fun ChatComposerBar(
    isTextBlank: Boolean,
    enabled: Boolean,
    busy: Boolean,
    onSend: () -> Unit,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit,
    onPickAttachments: (List<Uri>) -> Unit,
    onPhotoCaptured: (ByteArray) -> Unit,
    onAttachmentError: (ErroreUi) -> Unit,
    onSendLocation: (String) -> Unit,
    replyTo: MessageEntity? = null,
    replyToSenderLabel: String? = null,
    onCancelReply: () -> Unit = {},
    aboveReplyContent: @Composable () -> Unit = {},
    textField: @Composable RowScope.(FocusRequester) -> Unit,
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val openAttachmentPicker = rememberMultiAttachmentPicker(onPickAttachments)

    var isRecording by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var showCameraDialog by remember { mutableStateOf(false) }

    val locationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.any { it }) showLocationSheet = true
    }

    if (showLocationSheet) {
        LocationShareSheet(
            onDismiss = { showLocationSheet = false },
            onConfirm = onSendLocation,
        )
    }

    if (showCameraDialog) {
        CameraCaptureDialog(
            onDismiss = { showCameraDialog = false },
            onCaptured = { bytes ->
                showCameraDialog = false
                onPhotoCaptured(bytes)
            },
        )
    }

    val reducedMotion = LocalReducedMotion.current
    var lastReplySender by remember { mutableStateOf("") }
    var lastReplyPreview by remember { mutableStateOf("") }
    if (replyTo != null && replyToSenderLabel != null) {
        lastReplySender = replyToSenderLabel
        lastReplyPreview = replyTo.content.ifBlank { replyTo.mediaName ?: replyTo.mediaUrl ?: "" }
    }

    Column {
        aboveReplyContent()
        AnimatedVisibility(
            visible = replyTo != null && replyToSenderLabel != null,
            enter = if (reducedMotion) EnterTransition.None
            else expandVertically(tween(200, easing = FlectosMotion.OutExpo)) + fadeIn(tween(160)),
            exit = if (reducedMotion) ExitTransition.None
            else shrinkVertically(tween(160)) + fadeOut(tween(120)),
        ) {
            ReplyPreviewBanner(
                senderLabel = lastReplySender,
                previewText = lastReplyPreview,
                onDismiss = onCancelReply,
            )
        }
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = if (isRecording) Arrangement.Center else Arrangement.Start,
            ) {
                if (!isRecording) {
                    Box {
                        IconButton(
                            onClick = { showAttachMenu = true },
                            enabled = enabled,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = stringResource(R.string.chat_more_attachments),
                                tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.outline,
                            )
                        }
                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_attach_file)) },
                                leadingIcon = {
                                    Icon(Icons.Default.AttachFile, contentDescription = null)
                                },
                                onClick = {
                                    showAttachMenu = false
                                    openAttachmentPicker()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.location_share)) },
                                leadingIcon = {
                                    Icon(Icons.Default.LocationOn, contentDescription = null)
                                },
                                onClick = {
                                    showAttachMenu = false
                                    if (LocationProvider.hasPermission(context)) {
                                        showLocationSheet = true
                                    } else {
                                        locationPermLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.ACCESS_FINE_LOCATION,
                                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                            ),
                                        )
                                    }
                                },
                            )
                        }
                    }
                    textField(focusRequester)
                    if (isTextBlank) {
                        IconButton(
                            onClick = { showCameraDialog = true },
                            enabled = enabled,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Default.PhotoCamera,
                                contentDescription = stringResource(R.string.chat_take_photo),
                                tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                }

                // Keyed so state 0 stays mounted continuously across idle mic <-> recording,
                // preventing MediaRecorder disposal when recording starts or stops.
                val actionSlot = when {
                    isRecording || (!busy && isTextBlank) -> 0
                    busy -> 1
                    else -> 2
                }
                AnimatedContent(
                    targetState = actionSlot,
                    transitionSpec = {
                        if (reducedMotion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            (scaleIn(initialScale = 0.85f, animationSpec = tween(FlectosMotion.FastMs, easing = FlectosMotion.OutExpo)) +
                                fadeIn(tween(FlectosMotion.FastMs))) togetherWith
                                (scaleOut(targetScale = 0.85f, animationSpec = tween(120)) + fadeOut(tween(120)))
                        }
                    },
                    label = "composer_action_slot",
                ) { slot ->
                    when (slot) {
                        0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                            VoiceRecorderButton(
                                enabled = enabled,
                                onFailure = onAttachmentError,
                                onRecordingChange = { isRecording = it },
                                onRecordingComplete = { bytes, mimeType, fileName ->
                                    onSendMedia(bytes, mimeType, fileName)
                                },
                            )
                        }
                        1 -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                        else -> {
                            val canSend = !isTextBlank && enabled
                            val sendShape = RoundedCornerShape(16.dp)
                            val sendInteraction = remember { MutableInteractionSource() }
                            Box(
                                modifier = Modifier
                                    .pressScale(sendInteraction, enabled = canSend)
                                    .size(48.dp)
                                    .clip(sendShape)
                                    .background(
                                        if (canSend) FlectosBrand.gradient()
                                        else SolidColor(MaterialTheme.colorScheme.surfaceVariant),
                                    )
                                    .clickable(
                                        interactionSource = sendInteraction,
                                        indication = LocalIndication.current,
                                        enabled = canSend,
                                    ) {
                                        onSend()
                                        // Sending shifts focus away from the text field and closes the IME.
                                        focusRequester.requestFocus()
                                        keyboardController?.show()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = stringResource(R.string.common_send),
                                    tint = if (canSend) FlectosBrand.onGradient()
                                    else MaterialTheme.colorScheme.outline,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
