package com.flectos

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.flectos.data.local.BiometricRepository
import com.flectos.data.local.ThemePreference
import com.flectos.data.local.ThemeRepository
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.NostrWebSocketService
import com.flectos.domain.crypto.AmberOp
import com.flectos.domain.crypto.AmberSignerManager
import com.flectos.domain.crypto.AmberSignerRequest
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.domain.crypto.KeyManager
import com.flectos.ui.navigation.FlectosNavHost
import com.flectos.ui.theme.FlectosTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var signerManager: AmberSignerManager
    @Inject lateinit var keyManager: KeyManager
    @Inject lateinit var appState: AppStateTracker
    @Inject lateinit var themeRepository: ThemeRepository
    @Inject lateinit var biometricRepository: BiometricRepository

    // Stato del blocco biometrico: true = schermata di lock attiva
    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked

    // Timestamp (ms) dell'ultimo onStop: usato per ri-bloccare dopo inattività.
    private var backgroundedAt = 0L

    companion object {
        // Ri-blocca dopo 5 minuti di background (0 = non ri-bloccare)
        private const val LOCK_AFTER_BG_MS = 5 * 60 * 1000L
    }

    fun onBiometricUnlocked() { _isLocked.value = false }

    // Richiesta attualmente in volo verso Amber (il foreground è seriale).
    private var pending: AmberSignerRequest? = null
    private lateinit var amberLauncher: ActivityResultLauncher<Intent>

    // Pubkey della chat da aprire in seguito al tap su una notifica.
    private val _openChat = MutableStateFlow<String?>(null)
    val openChat: StateFlow<String?> = _openChat
    fun consumeOpenChat() { _openChat.value = null }

    /** Avvia il Foreground Service subito dopo un login riuscito (S59). */
    fun onLoggedIn() { NostrWebSocketService.start(this) }

    private lateinit var notifPermLauncher: ActivityResultLauncher<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // SECURITY: FLAG_SECURE blocca screenshot, screen recording, mirroring e
        // l'anteprima nella schermata "Recent apps". L'app gestisce nsec in chiaro
        // (schermata backup) e contenuti DM in chiaro: tutto deve essere off-screen.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        enableEdgeToEdge()

        amberLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val req = pending
            pending = null
            if (req == null) return@registerForActivityResult
            if (result.resultCode == Activity.RESULT_OK) {
                val value = AmberSignerUtil.extractEventOrResult(result.data)
                if (value != null) req.deferred.complete(value)
                else req.deferred.completeExceptionally(
                    IllegalStateException("Amber non ha restituito un risultato per ${req.op}")
                )
            } else {
                req.deferred.completeExceptionally(
                    IllegalStateException("Operazione ${req.op} annullata in Amber")
                )
            }
        }

        notifPermLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { /* l'esito non blocca l'avvio: senza permesso le notifiche sono solo silenziate */ }

        // Osserva le richieste di fallback foreground dal SignerManager.
        signerManager.requests
            .onEach { req -> dispatchToAmber(req) }
            .launchIn(lifecycleScope)

        // Biometric lock: attiva il lock all'avvio se l'utente ha abilitato la funzione.
        lifecycleScope.launch {
            if (biometricRepository.isEnabled.first() && keyManager.hasKeys()) {
                _isLocked.value = true
            }
        }

        // Notifiche + Foreground Service (S59).
        requestNotificationPermissionIfNeeded()
        requestIgnoreBatteryOptimizations()
        if (keyManager.hasKeys()) NostrWebSocketService.start(this)

        handleNotificationIntent(intent)

        // Aggiunge isLocked e onUnlocked al NavHost
        val isLockedState: StateFlow<Boolean> = isLocked

        setContent {
            val themePreference by themeRepository.getTheme()
                .collectAsState(initial = ThemePreference.SYSTEM)
            val darkTheme = when (themePreference) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT  -> false
                ThemePreference.DARK   -> true
            }
            FlectosTheme(darkTheme = darkTheme) {
                FlectosNavHost(
                    openChat = openChat,
                    onChatOpened = { consumeOpenChat() },
                    onLoggedIn = { onLoggedIn() },
                    isLocked = isLockedState,
                    onUnlocked = { onBiometricUnlocked() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        appState.isForeground = true
    }

    override fun onStart() {
        super.onStart()
        // Ri-blocca se l'app è stata in background più di LOCK_AFTER_BG_MS.
        val elapsed = if (backgroundedAt > 0) System.currentTimeMillis() - backgroundedAt else 0L
        if (elapsed > LOCK_AFTER_BG_MS) {
            lifecycleScope.launch {
                if (biometricRepository.isEnabled.first() && keyManager.hasKeys()) {
                    _isLocked.value = true
                }
            }
        }
        backgroundedAt = 0L
    }

    override fun onStop() {
        super.onStop()
        appState.isForeground = false
        backgroundedAt = System.currentTimeMillis()
    }

    private fun handleNotificationIntent(intent: Intent?) {
        // SECURITY: MainActivity è exported (deve esserlo: action MAIN + LAUNCHER).
        // Qualunque app può lanciarci con un Intent contenente "open_chat" arbitrario.
        // Senza validazione, un'app malevola potrebbe:
        //   - aprire una chat con la propria pubkey → user pensa di parlare con un contatto noto
        //   - iniettare stringhe non-hex con '/' / '?' che rompono il routing Compose
        // Filtriamo: solo 64 char hex lowercase (formato pubkey Nostr).
        val chat = intent?.getStringExtra(NotificationHelper.EXTRA_OPEN_CHAT) ?: return
        if (!chat.matches(Regex("^[0-9a-f]{64}$"))) return
        _openChat.value = chat
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /**
     * Per "sempre attivo" il Foreground Service non deve essere sospeso da Doze.
     * Chiediamo all'utente di esentare FLECTOS dall'ottimizzazione batteria.
     * Il dialog viene mostrato al massimo una volta: se l'utente lo ha già visto
     * (e rifiutato) non viene riproposto ad ogni avvio.
     * Google Play richiede un rationale in-app prima del prompt di sistema.
     */
    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        val prefs = getSharedPreferences("flectos_ui", MODE_PRIVATE)
        if (prefs.getBoolean("battery_opt_asked", false)) return
        android.app.AlertDialog.Builder(this)
            .setTitle("Ricezione messaggi in background")
            .setMessage(
                "Per ricevere i messaggi anche quando l'app è in background, " +
                "Flectos deve essere esente dall'ottimizzazione batteria.\n\n" +
                "Nella schermata successiva, seleziona \"Non ottimizzare\" per garantire " +
                "la ricezione continua."
            )
            .setPositiveButton("Continua") { _, _ ->
                prefs.edit().putBoolean("battery_opt_asked", true).apply()
                try {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    ))
                } catch (_: Exception) { /* alcuni OEM non espongono l'intent: ignora */ }
            }
            .setNegativeButton("Non ora") { _, _ ->
                prefs.edit().putBoolean("battery_opt_asked", true).apply()
            }
            .show()
    }

    private fun dispatchToAmber(req: AmberSignerRequest) {
        // Se c'è già una richiesta in volo, rifiuta questa: il foreground è seriale.
        // (Le richieste in background non passano mai di qui.)
        if (pending != null) {
            req.deferred.completeExceptionally(
                IllegalStateException("Un'altra operazione Amber è già in corso")
            )
            return
        }
        val pkg = signerManager.signerPackage()
        val user = signerManager.userPubkeyHex()
        if (user == null) {
            req.deferred.completeExceptionally(IllegalStateException("Nessuna pubkey utente"))
            return
        }
        val intent = when (req.op) {
            AmberOp.SIGN_EVENT ->
                AmberSignerUtil.buildSignEventIntent(req.payload, user, pkg)
            AmberOp.NIP44_ENCRYPT ->
                AmberSignerUtil.buildNip44EncryptIntent(req.payload, req.counterparty, user, pkg)
            AmberOp.NIP44_DECRYPT ->
                AmberSignerUtil.buildNip44DecryptIntent(req.payload, req.counterparty, user, pkg)
        }
        pending = req
        try {
            amberLauncher.launch(intent)
        } catch (e: Exception) {
            pending = null
            req.deferred.completeExceptionally(e)
        }
    }
}
