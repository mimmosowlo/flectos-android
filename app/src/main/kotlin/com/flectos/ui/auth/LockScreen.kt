package com.flectos.ui.auth

import android.content.Context
import android.content.ContextWrapper
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.ui.theme.BrandGradientButton
import com.flectos.ui.theme.FloatingHeroImage
import com.flectos.ui.theme.LocalFlectosDark
import com.flectos.ui.theme.obsidianAmbientGlow
import kotlinx.coroutines.launch
import javax.crypto.Cipher

/**
 * Schermata di blocco biometrico crittograficamente vincolata.
 *
 * A differenza del precedente gate UI-only, usa [BiometricPrompt.CryptoObject]:
 * la passphrase del DB è decifrata DENTRO il chip biometrico hardware e il risultato
 * è disponibile solo se l'autenticazione fisica ha successo. Non è bypassabile
 * modificando flag in DataStore o SharedPreferences.
 *
 * [onUnlocked] riceve la passphrase in chiaro, che MainActivity usa per aprire il DB.
 * [onLogout] è un escape hatch in caso di [KeyPermanentlyInvalidatedException]
 * (nuova impronta aggiunta): cancella tutti i dati e torna al login.
 */
@Composable
fun LockScreen(
    viewModel: LockScreenViewModel = hiltViewModel(),
    /**
     * Il database esiste ma non si apre con quello che abbiamo.
     *
     * Prima questa situazione veniva "risolta" dal codice cancellando il file:
     * lo storico dei messaggi e le `group_keys` sparivano senza che nessuno lo
     * chiedesse, e le chiavi di gruppo dai relay non tornano. Ora arriva fin
     * qui e la decisione la prende l'utente, con scritto cosa comporta.
     */
    dbUnreadable: Boolean = false,
    /** Una chiamata è sullo schermo, sopra questa schermata: niente prompt finché dura. */
    rimandaPrompt: Boolean = false,
    onUnlocked: (passphrase: ByteArray) -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    var authError by remember { mutableStateOf<String?>(null) }
    var keyInvalidated by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Se il DB non si apre, ritentare la biometrica non porta da nessuna parte:
    // si mostra direttamente l'unica via d'uscita.
    val soloRecupero = keyInvalidated || dbUnreadable

    fun launchBiometric() {
        scope.launch {
            val prepared = try {
                viewModel.prepareDecryptCipher()
            } catch (e: KeyPermanentlyInvalidatedException) {
                keyInvalidated = true
                authError = stringResources.getString(R.string.lock_biometric_changed)
                return@launch
            } catch (e: Exception) {
                authError = stringResources.getString(
                    R.string.lock_biometric_prepare_error,
                    e.message.orEmpty()
                )
                return@launch
            }

            if (prepared == null) {
                authError = stringResources.getString(R.string.lock_biometric_missing)
                keyInvalidated = true
                return@launch
            }

            val (cipher, ciphertext, _) = prepared
            showBiometricPrompt(
                context = context,
                cipher = cipher,
                onSuccess = { authenticatedCipher ->
                    runCatching { viewModel.decryptPassphrase(ciphertext, authenticatedCipher) }
                        .onSuccess { passphrase -> onUnlocked(passphrase) }
                        .onFailure {
                            authError = stringResources.getString(R.string.lock_biometric_failed)
                            keyInvalidated = true
                        }
                },
                onError = { error -> authError = error }
            )
        }
    }

    // Nessun prompt biometrico quando il problema è a valle dello sblocco: il
    // sensore direbbe di sì e non cambierebbe niente.
    LaunchedEffect(dbUnreadable, rimandaPrompt) { if (!dbUnreadable && !rimandaPrompt) launchBiometric() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .obsidianAmbientGlow(LocalFlectosDark.current)
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp)
        ) {
            FloatingHeroImage(drawableRes = R.drawable.vault_lock_3d, size = 128.dp)
            Text(
                stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                stringResource(R.string.lock_auth_prompt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )

            authError?.let { error ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        error,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (!soloRecupero) {
                BrandGradientButton(
                    onClick = {
                        authError = null
                        launchBiometric()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.lock_unlock))
                }
            } else {
                Text(
                    if (dbUnreadable)
                        stringResource(R.string.lock_db_unreadable)
                    else
                        stringResource(R.string.lock_biometric_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
                // Un tocco solo cancellava TUTTO (audit 2026-12-05, A-UX-7): chat,
                // chiavi dei gruppi, account. Ora chiede conferma, e dice cosa si perde.
                var confermaCancellazione by remember { mutableStateOf(false) }
                if (confermaCancellazione) {
                    AlertDialog(
                        onDismissRequest = { confermaCancellazione = false },
                        title = { Text(stringResource(R.string.lock_wipe_confirm_title)) },
                        text = { Text(stringResource(R.string.lock_wipe_confirm_body)) },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    confermaCancellazione = false
                                    scope.launch {
                                        viewModel.clearAllDataForRecovery()
                                        onLogout()
                                    }
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text(stringResource(R.string.lock_wipe_confirm_yes)) }
                        },
                        dismissButton = {
                            Button(onClick = { confermaCancellazione = false }) {
                                Text(stringResource(R.string.lock_wipe_confirm_no))
                            }
                        },
                    )
                }
                Button(
                    onClick = { confermaCancellazione = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.lock_wipe_restart))
                }
            }
        }
    }
}

private fun showBiometricPrompt(
    context: Context,
    cipher: Cipher,
    onSuccess: (Cipher) -> Unit,
    onError: (String) -> Unit,
) {
    var ctx = context
    while (ctx is ContextWrapper && ctx !is FragmentActivity) ctx = ctx.baseContext
    val activity = ctx as? FragmentActivity ?: run {
        onError(context.getString(R.string.lock_bad_context))
        return
    }
    val executor = ContextCompat.getMainExecutor(context)

    val prompt = BiometricPrompt(
        activity, executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authenticatedCipher = result.cryptoObject?.cipher ?: run {
                    onError(context.getString(R.string.lock_cipher_missing))
                    return
                }
                onSuccess(authenticatedCipher)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                ) {
                    onError(errString.toString())
                }
            }
        }
    )

    // SECURITY: CryptoObject richiede BIOMETRIC_STRONG.
    // Non si può usare DEVICE_CREDENTIAL con CryptoObject: richiederebbe la password
    // di sistema che non ha accesso alla chiave biometrica AndroidKeyStore.
    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle(context.getString(R.string.lock_title))
        .setSubtitle(context.getString(R.string.lock_subtitle))
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setNegativeButtonText(context.getString(R.string.common_cancel))
        .build()

    prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
}
