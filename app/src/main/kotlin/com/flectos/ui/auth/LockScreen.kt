package com.flectos.ui.auth

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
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
    onUnlocked: (passphrase: ByteArray) -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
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
                authError = "Impronta aggiornata: il blocco biometrico deve essere riconfigurato."
                return@launch
            } catch (e: Exception) {
                authError = "Errore preparazione biometrica: ${e.message}"
                return@launch
            }

            if (prepared == null) {
                authError = "Dati biometrici non trovati. Esegui logout e riaccedi."
                keyInvalidated = true
                return@launch
            }

            val (cipher, ciphertext, _) = prepared
            showBiometricPrompt(
                context = context,
                cipher = cipher,
                onSuccess = { authenticatedCipher ->
                    val passphrase = viewModel.decryptPassphrase(ciphertext, authenticatedCipher)
                    onUnlocked(passphrase)
                },
                onError = { error -> authError = error }
            )
        }
    }

    // Nessun prompt biometrico quando il problema è a valle dello sblocco: il
    // sensore direbbe di sì e non cambierebbe niente.
    LaunchedEffect(dbUnreadable) { if (!dbUnreadable) launchBiometric() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Text("⚡", fontSize = 64.sp)
            Text(
                "FLECTOS",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "Autentica per accedere",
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
                Button(
                    onClick = {
                        authError = null
                        launchBiometric()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Sblocca")
                }
            } else {
                Text(
                    if (dbUnreadable)
                        "I dati di questo dispositivo non sono più apribili: la chiave che li protegge non è recuperabile.\n\n" +
                            "Ricominciando si perdono i messaggi salvati qui e le chiavi dei gruppi (quelle NON si riscaricano dai relay). " +
                            "La tua identità non viene toccata."
                    else
                        "Impossibile sbloccare con la biometrica attuale.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
                Button(
                    onClick = {
                        scope.launch {
                            viewModel.clearAllDataForRecovery()
                            onLogout()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Cancella dati e ricomincia")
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
    val activity = context as? FragmentActivity ?: run {
        onError("Contesto non valido per la biometrica")
        return
    }
    val executor = ContextCompat.getMainExecutor(context)

    val prompt = BiometricPrompt(
        activity, executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authenticatedCipher = result.cryptoObject?.cipher ?: run {
                    onError("Errore critico: cipher non disponibile dopo autenticazione")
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
        .setTitle("Sblocca FLECTOS")
        .setSubtitle("Conferma la tua identità per accedere ai messaggi")
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setNegativeButtonText("Annulla")
        .build()

    prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
}
