package com.flectos.ui.auth

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.domain.crypto.AmberSignerUtil

@Composable
fun LoginScreen(
    onLoginSuccess: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val context = LocalContext.current

    var nsecInput by remember { mutableStateOf("") }
    var nsecVisible by remember { mutableStateOf(false) }
    var showImportField by remember { mutableStateOf(false) }

    val amberInstalled = remember { AmberSignerUtil.isAmberInstalled(context) }

    val amberLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onAmberResult(result.data)
        } else {
            viewModel.clearError()
        }
    }

    LaunchedEffect(uiState) {
        when (val state = uiState) {
            is LoginUiState.Success           -> onLoginSuccess()
            is LoginUiState.LaunchAmberIntent -> amberLauncher.launch(state.intent)
            else                              -> Unit
        }
    }

    // ── Schermata di backup chiave ─────────────────────────────────────────────
    if (uiState is LoginUiState.ShowNewIdentity) {
        val state = uiState as LoginUiState.ShowNewIdentity
        NewIdentityBackupScreen(
            nsec = state.nsec,
            context = context,
            onConfirm = { viewModel.confirmIdentitySaved() }
        )
        return
    }

    // ── Schermata di login normale ─────────────────────────────────────────────
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(text = "⚡", fontSize = 64.sp)
            Text(
                text = "FLECTOS",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Messaggistica Nostr privata",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )

            Spacer(modifier = Modifier.height(24.dp))

            Button(
                onClick = { viewModel.generateNewKeys() },
                modifier = Modifier.fillMaxWidth(),
                enabled = uiState !is LoginUiState.Loading
            ) {
                Text("Genera nuova identità")
            }

            OutlinedButton(
                onClick = { showImportField = !showImportField },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (showImportField) "Annulla" else "Importa nsec / chiave hex")
            }

            AnimatedVisibility(visible = showImportField) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nsecInput,
                        onValueChange = { nsecInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("nsec1... oppure chiave hex (64 car.)") },
                        visualTransformation = if (nsecVisible)
                            VisualTransformation.None
                        else
                            PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { nsecVisible = !nsecVisible }) {
                                Icon(
                                    imageVector = if (nsecVisible)
                                        Icons.Default.VisibilityOff
                                    else
                                        Icons.Default.Visibility,
                                    contentDescription = if (nsecVisible) "Nascondi chiave" else "Mostra chiave"
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                keyboardController?.hide()
                                if (nsecInput.isNotBlank()) viewModel.importKey(nsecInput)
                            }
                        ),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            keyboardController?.hide()
                            viewModel.importKey(nsecInput)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = nsecInput.isNotBlank() && uiState !is LoginUiState.Loading
                    ) {
                        Text("Accedi")
                    }
                }
            }

            if (amberInstalled) {
                OutlinedButton(
                    onClick = { viewModel.requestAmberLogin() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = uiState !is LoginUiState.Loading
                ) {
                    Text("Accedi con Amber")
                }
            }

            if (uiState is LoginUiState.Error) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = (uiState as LoginUiState.Error).message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            if (uiState is LoginUiState.Loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(
                        "Accesso in corso…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}

// ──────────────────────────────────────────────────────────────────────────────

@Composable
private fun NewIdentityBackupScreen(
    nsec: String,
    context: Context,
    onConfirm: () -> Unit
) {
    var copied by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = "Salva la tua chiave privata",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Questa è l'unica volta in cui potrai vedere la tua nsec. " +
                        "Non esiste un recupero password. " +
                        "Salvala in un posto sicuro ora.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = nsec,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as ClipboardManager
                        val clip = ClipData.newPlainText("nsec", nsec).apply {
                            // SECURITY: marca il clip come sensitive così su Android 13+
                            // la tastiera/preview NON mostra il contenuto in chiaro.
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                description.extras = PersistableBundle().apply {
                                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                        }
                        clipboard.setPrimaryClip(clip)
                        copied = true
                        // SECURITY: cancella la clipboard dopo 30s per ridurre la
                        // finestra in cui app con accesso alla history possono leggere la nsec.
                        scope.launch {
                            delay(30_000)
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copia nsec")
                    }
                }
            }

            if (copied) {
                Text(
                    "✓ Copiata negli appunti",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(
                    checked = confirmed,
                    onCheckedChange = { confirmed = it }
                )
                Text(
                    "Ho salvato la mia chiave privata in modo sicuro",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Button(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth(),
                enabled = confirmed
            ) {
                Text("Entra in FLECTOS")
            }
        }
    }
}
