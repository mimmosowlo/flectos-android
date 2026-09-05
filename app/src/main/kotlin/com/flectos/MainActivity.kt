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
import android.util.Log
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.flectos.data.local.BiometricRepository
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.ThemePreference
import com.flectos.data.local.ThemeRepository
import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.CallNotifier
import com.flectos.domain.calls.NipAC
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.NostrWebSocketService
import com.flectos.di.DatabaseModule
import com.flectos.domain.crypto.AmberOp
import com.flectos.domain.crypto.AmberSignerManager
import com.flectos.domain.crypto.AmberSignerRequest
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.domain.crypto.BiometricKeyManager
import com.flectos.domain.crypto.KeyManager
import com.flectos.ui.navigation.FlectosNavHost
import com.flectos.ui.theme.FlectosTheme
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var signerManager: AmberSignerManager
    @Inject lateinit var keyManager: KeyManager
    @Inject lateinit var appState: AppStateTracker
    @Inject lateinit var themeRepository: ThemeRepository
    @Inject lateinit var biometricRepository: BiometricRepository
    @Inject lateinit var biometricKeyManager: BiometricKeyManager
    @Inject lateinit var databaseHolder: DatabaseHolder
    @Inject lateinit var callManager: com.flectos.domain.calls.CallManager
    @Inject lateinit var accountsRepository: com.flectos.data.repository.AccountsRepository
    // Lazy: creare BackupAuto tira dentro BackupRepository e i suoi 9 DAO, e ogni
    // provider DAO fa DatabaseHolder.get(). All'iniezione (super.onCreate) il DB
    // NON e' ancora aperto (viene aperto piu' giu', dopo la passphrase/sblocco
    // biometrico) → holder.get() lancerebbe e l'app crasherebbe all'avvio. Con
    // Lazy la creazione e' rimandata alla prima .get(), che facciamo solo a DB
    // pronto (vedi onResume).
    @Inject lateinit var backupAuto: Lazy<com.flectos.data.backup.BackupAuto>

    /**
     * Nome del DB dell'account attivo. Grandfather: se l'identità attiva non è
     * ancora nel registro multi-account (aggiornamento da build single-account),
     * la registra ora → eredita "flectos.db" senza migrazione. Va chiamato PRIMA
     * di aprire il DB.
     */
    private fun activeDbName(): String {
        if (keyManager.hasKeys() && accountsRepository.activePubkey() == null) {
            runCatching { accountsRepository.registerActive() }
        }
        return accountsRepository.activeDbName()
    }

    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked

    private var backgroundedAt = 0L

    companion object {
        private const val TAG = "MainActivity"
        private const val LOCK_AFTER_BG_MS = 5 * 60 * 1000L
    }

    /**
     * Chiamato da LockScreen dopo autenticazione biometrica riuscita.
     *
     * Se il DB non è ancora aperto (primo avvio con biometrica attiva), lo apre con la
     * passphrase decifrata dal CryptoObject. Se il DB è già aperto (re-lock da background),
     * sblocca soltanto l'UI. Poi avvia il Foreground Service.
     */
    fun onBiometricUnlocked(passphrase: ByteArray) {
        if (!databaseHolder.isReady()) {
            lifecycleScope.launch(Dispatchers.IO) {
                databaseHolder.supply(DatabaseModule.openDatabase(applicationContext, passphrase, activeDbName()))
                withContext(Dispatchers.Main) {
                    _isLocked.value = false
                    NostrWebSocketService.start(this@MainActivity)
                }
            }
        } else {
            _isLocked.value = false
        }
    }

    /**
     * Chiamato da FlectosNavHost quando l'autenticazione biometrica è stata invalidata
     * e l'utente ha scelto di cancellare tutti i dati.
     */
    fun onLockLogout() {
        _isLocked.value = false
        NostrWebSocketService.stop(this)
    }

    /**
     * Avvia il Foreground Service dopo un login riuscito.
     * Apre il DB se non è già stato fatto (fresh login senza biometrica attiva).
     * Blocca brevemente il thread principale con runBlocking per garantire che il DB
     * sia pronto prima che il NavHost navighi a "conversations" e crei i ViewModel.
     */
    fun onLoggedIn() {
        if (!databaseHolder.isReady()) {
            runBlocking { openDbNonBiometric() }
            NostrWebSocketService.start(this)
        } else {
            // DB già aperto = si è AGGIUNTO un account mentre un altro era attivo
            // (multi-account). Riavvia il processo così il grafo DI (DB + repo)
            // riparte sull'identità appena registrata come attiva.
            AppRestart.restart(this)
        }
    }

    /**
     * Apre il DB con la passphrase da EncryptedSharedPreferences (percorso senza
     * biometrica) e lo registra in DatabaseHolder. L'apertura/validazione SQLCipher
     * gira su Dispatchers.IO; DatabaseModule.openDatabase auto-recupera un file corrotto.
     * No-op se il DB è già pronto.
     */
    private suspend fun openDbNonBiometric() {
        if (databaseHolder.isReady()) return
        val passphrase = keyManager.getOrCreateDbPassphrase()
        withContext(Dispatchers.IO) {
            databaseHolder.supply(DatabaseModule.openDatabase(applicationContext, passphrase, activeDbName()))
        }
    }

    private lateinit var amberLauncher: ActivityResultLauncher<Intent>
    private var pending: AmberSignerRequest? = null

    private val _openChat = MutableStateFlow<String?>(null)
    val openChat: StateFlow<String?> = _openChat
    fun consumeOpenChat() { _openChat.value = null }

    private lateinit var notifPermLauncher: ActivityResultLauncher<String>
    /** Permessi per accettare una chiamata dalla notifica. Vedi handleCallAccept. */
    private lateinit var callPermLauncher: ActivityResultLauncher<Array<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        ) { }

        callPermLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { esiti ->
            // Il microfono è indispensabile; la fotocamera no — negandola la
            // sessione degrada a chiamata vocale invece di fallire.
            if (esiti[Manifest.permission.RECORD_AUDIO] == true) {
                lifecycleScope.launch { callManager.accept() }
            }
        }

        signerManager.requests
            .onEach { req -> dispatchToAmber(req) }
            .launchIn(lifecycleScope)

        // Inizializzazione sincrona del DB e dello stato di lock PRIMA di setContent.
        // Questo evita la race condition in cui il NavHost renderebbe "conversations"
        // e creerebbe ViewModel (che richiedono il DB) prima che DatabaseHolder sia pronto.
        if (keyManager.hasKeys()) {
            runBlocking {
                try {
                    val biometricEnabled    = biometricRepository.isEnabled.first()
                    val hasEncryptedPass    = biometricRepository.getEncryptedPassphrase() != null
                    val strongBioAvailable  = BiometricManager.from(this@MainActivity)
                        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                        BiometricManager.BIOMETRIC_SUCCESS

                    if (biometricEnabled && hasEncryptedPass && strongBioAvailable) {
                        // Blocca UI: il DB verrà aperto in onBiometricUnlocked().
                        _isLocked.value = true
                    } else {
                        if (biometricEnabled) {
                            // Migrazione: biometrica abilitata ma setup incompleto
                            // (es. aggiornamento da versione precedente senza crypto-binding,
                            //  o biometrica hardware non più disponibile).
                            biometricRepository.setEnabled(false)
                            biometricRepository.clearEncryptedPassphrase()
                            biometricKeyManager.deleteKey()
                        }
                        openDbNonBiometric()
                    }
                } catch (e: Throwable) {
                    // ROBUSTEZZA AVVIO: qualsiasi errore nelle letture Keystore/biometrica/DB
                    // NON deve propagarsi da onCreate — crasherebbe l'app a OGNI avvio, senza
                    // via d'uscita se non "Cancella dati". Fallback: disabilita la biometrica
                    // e apri il DB col percorso standard (che in DatabaseModule auto-recupera un
                    // file corrotto). Se anche il fallback fallisce, l'app parte comunque e
                    // NavHost mostra login se le chiavi sono state azzerate dal recupero prefs.
                    Log.e(TAG, "Init avvio fallito, fallback apertura DB senza biometrica", e)
                    _isLocked.value = false
                    runCatching {
                        biometricRepository.setEnabled(false)
                        biometricRepository.clearEncryptedPassphrase()
                        biometricKeyManager.deleteKey()
                        openDbNonBiometric()
                    }.onFailure { Log.e(TAG, "Fallback apertura DB fallito", it) }
                }
            }
        }

        requestNotificationPermissionIfNeeded()
        requestIgnoreBatteryOptimizations()

        // Il Service viene avviato solo se il DB è già pronto (no biometrica).
        // Con biometrica attiva, il Service parte in onBiometricUnlocked().
        if (keyManager.hasKeys() && databaseHolder.isReady()) {
            NostrWebSocketService.start(this)
        }

        handleNotificationIntent(intent)
        handleCallAccept(intent)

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
                    openChat    = openChat,
                    onChatOpened = { consumeOpenChat() },
                    onLoggedIn  = { onLoggedIn() },
                    isLocked    = isLocked,
                    onUnlocked  = { passphrase -> onBiometricUnlocked(passphrase) },
                    onLockLogout = { onLockLogout() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
        handleCallAccept(intent)
    }

    /**
     * "Rispondi" premuto sulla notifica di chiamata.
     *
     * Passa dall'Activity e non direttamente dal servizio per un motivo di
     * sistema, non di stile: dall'API 34 un foreground service di tipo microphone
     * non si puo' avviare dal background, e accettare significa aprire il
     * microfono. Portando prima l'app in primo piano l'avvio diventa legittimo,
     * e all'utente costa lo stesso singolo tocco.
     */
    private fun handleCallAccept(intent: Intent?) {
        if (intent?.getBooleanExtra(CallNotifier.EXTRA_ACCEPT_CALL, false) != true) return
        intent.removeExtra(CallNotifier.EXTRA_ACCEPT_CALL)

        // I permessi si chiedono anche QUI, non solo nella schermata di
        // chiamata. Accettando dalla notifica si saltava del tutto quel
        // controllo: su un'installazione fresca la chiamata si connetteva ma il
        // microfono restava muto — l'altro non sentiva nulla e nessuno dei due
        // capiva perché. Peggio su Android 14+, dove `startForeground` di tipo
        // microphone senza RECORD_AUDIO solleva SecurityException e il servizio
        // si spegne: la chiamata moriva appena l'app andava in background.
        val video = callManager.state.value.callType == NipAC.CallType.VIDEO
        val richiesti =
            if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            else arrayOf(Manifest.permission.RECORD_AUDIO)

        val mancanti = richiesti.any {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (!mancanti) {
            // Già concessi: si risponde subito, senza un dialogo inutile mentre
            // il telefono suona.
            lifecycleScope.launch { callManager.accept() }
            return
        }
        callPermLauncher.launch(richiesti)
    }

    override fun onResume() {
        super.onResume()
        appState.isForeground = true
        // Auto-backup on app open (scelta utente, default ON): se l'ultimo backup
        // è più vecchio di 24h, ne lancia uno nuovo in background. Best-effort:
        // nessuna attesa per l'utente, l'errore è silente (vedi BackupAuto).
        // Solo a DB pronto: backupAuto.get() crea BackupRepository → DAO →
        // DatabaseHolder.get(), che lancia se il DB non e' ancora aperto (primo
        // onResume prima dello sblocco). Un successivo onResume (post-sblocco) lo
        // fa partire quando isReady() e' true.
        if (databaseHolder.isReady()) {
            lifecycleScope.launch { backupAuto.get().onAppOpen() }
        }
    }

    override fun onStart() {
        super.onStart()
        val elapsed = if (backgroundedAt > 0) System.currentTimeMillis() - backgroundedAt else 0L
        if (elapsed > LOCK_AFTER_BG_MS) {
            val shouldLock = runBlocking {
                biometricRepository.isEnabled.first() && keyManager.hasKeys() &&
                biometricRepository.getEncryptedPassphrase() != null
            }
            if (shouldLock) _isLocked.value = true
        }
        backgroundedAt = 0L
    }

    override fun onStop() {
        super.onStop()
        appState.isForeground = false
        backgroundedAt = System.currentTimeMillis()
    }

    private fun handleNotificationIntent(intent: Intent?) {
        // SECURITY: accetta solo pubkey hex 64 char oppure UUID (gruppi).
        // AMBER_PENDING_ID ("amber_pending") non corrisponde a nessuno dei due pattern
        // → viene scartato qui, e l'app si apre sulla lista conversazioni.
        val chat = intent?.getStringExtra(NotificationHelper.EXTRA_OPEN_CHAT) ?: return
        val isPubkey = chat.matches(Regex("^[0-9a-f]{64}$"))
        val isGroupId = chat.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))
        if (!isPubkey && !isGroupId) return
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
                } catch (_: Exception) { }
            }
            .setNegativeButton("Non ora") { _, _ ->
                prefs.edit().putBoolean("battery_opt_asked", true).apply()
            }
            .show()
    }

    private fun dispatchToAmber(req: AmberSignerRequest) {
        if (pending != null) {
            req.deferred.completeExceptionally(
                IllegalStateException("Un'altra operazione Amber è già in corso")
            )
            return
        }
        val pkg  = signerManager.signerPackage()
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
