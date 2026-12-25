package com.flectos

import android.widget.Toast
import android.provider.OpenableColumns
import com.flectos.ui.navigation.IncomingContact
import com.flectos.ui.navigation.IncomingShare
import com.flectos.util.SafeMime
import com.flectos.domain.contact.ContactInputParser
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
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.flectos.util.svuotaCacheDecifrata
import com.flectos.domain.settings.BloccoAppPolicy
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
import com.flectos.di.DbUnreadableException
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import javax.inject.Inject
import com.flectos.util.bloccaTocchiDaFinestreOscurate

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var signerManager: AmberSignerManager
    @Inject lateinit var keyManager: KeyManager
    @Inject lateinit var appState: AppStateTracker
    @Inject lateinit var themeRepository: ThemeRepository
    @Inject lateinit var biometricRepository: BiometricRepository
    @Inject lateinit var biometricKeyManager: BiometricKeyManager
    @Inject lateinit var pushController: com.flectos.data.push.PushController
    @Inject lateinit var notificationHelper: NotificationHelper
    @Inject lateinit var callNotifier: com.flectos.data.notifications.CallNotifier
    @Inject lateinit var callRinger: com.flectos.data.calls.CallRinger
    @Inject lateinit var databaseHolder: DatabaseHolder
    @Inject lateinit var relaySession: com.flectos.data.remote.RelaySession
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

    /**
     * Il database esiste ma non è apribile con quello che abbiamo (passphrase
     * persa, Keystore invalidato, errore all'avvio). NON si risolve da soli
     * cancellando: dentro ci sono lo storico e le `group_keys`, che dai relay
     * non tornano. LockScreen lo mostra e offre l'unica uscita possibile come
     * scelta esplicita dell'utente.
     */
    /**
     * Blocca l'app e svuota le copie in chiaro dei media decifrati (FL-39).
     *
     * Le due cose stanno insieme perché hanno lo stesso momento: quando la
     * schermata sparisce dietro il blocco, i file che quella schermata mostrava
     * non servono più, e lasciarli su disco significa plaintext leggibile su un
     * telefono che qualcuno può prendere. Prima si svuotavano solo al logout —
     * che può non arrivare mai.
     *
     * La cancellazione va su IO e non si aspetta: il blocco deve essere immediato,
     * e un file che sparisce un istante dopo non è un rischio.
     */
    private fun bloccaEAzzeraCache() {
        _isLocked.value = true
        lifecycleScope.launch(Dispatchers.IO) { svuotaCacheDecifrata(applicationContext) }
    }

    private val _dbUnreadable = MutableStateFlow(false)
    val dbUnreadable: StateFlow<Boolean> = _dbUnreadable

    // `elapsedRealtime`, non l'orologio di sistema: quello si sposta a mano dalle
    // impostazioni, e spostarlo indietro accorciava il tempo passato in sfondo.
    private var backgroundedAt = 0L

    /**
     * Il telefono è bloccato (keyguard) mentre questa Activity è visibile: succede
     * solo durante una chiamata, quando compare sopra il blocco del telefono come
     * fa il telefono normale (decisione D2). In quel caso il resto dell'app NON
     * deve vedersi: la UI mette un velo opaco sotto la schermata di chiamata.
     */
    private val _telefonoBloccato = MutableStateFlow(false)
    val telefonoBloccato: StateFlow<Boolean> = _telefonoBloccato

    private fun aggiornaTelefonoBloccato() {
        _telefonoBloccato.value = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
    }

    /** C'è una chiamata sullo schermo: il prompt biometrico aspetta che finisca. */
    private val _chiamataVisibile = MutableStateFlow(false)
    val chiamataVisibile: StateFlow<Boolean> = _chiamataVisibile

    /**
     * Sblocco del telefono durante una chiamata: il velo non serve più, e da qui
     * l'utente è davvero tornato nell'app, quindi il cronometro del blocco si
     * chiude adesso (vedi [onStart]). Lo spegnimento dello schermo aggiorna solo
     * lo stato del keyguard.
     */
    private val sbloccoTelefono = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            aggiornaTelefonoBloccato()
            val unlocked = intent.action == Intent.ACTION_USER_PRESENT
            if (unlocked && !_telefonoBloccato.value &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            ) {
                chiudiCronometroBlocco()
            }
            // Su alcune ROM (es. Realme/ColorOS) `isKeyguardLocked` si aggiorna al
            // frame successivo dopo USER_PRESENT / SCREEN_ON: ricontrolliamo subito.
            if (unlocked || intent.action == Intent.ACTION_SCREEN_ON) {
                window.decorView.post {
                    aggiornaTelefonoBloccato()
                    if (!_telefonoBloccato.value &&
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                    ) {
                        chiudiCronometroBlocco()
                    }
                }
            }
        }
    }

    /**
     * La schermata di chiamata compare sopra il blocco del telefono e, per lo
     * squillo, accende lo schermo. Solo finché c'è una chiamata: a riposo
     * l'Activity torna dietro il blocco come qualunque altra app.
     */
    private fun applicaChiamataSopraBlocco(stato: com.flectos.domain.calls.CallSession.State) {
        val sopra = BloccoAppPolicy.mostraChiamataSopraBlocco(stato)
        val accendi = BloccoAppPolicy.accendiSchermo(stato)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(sopra)
            setTurnScreenOn(accendi)
        } else {
            @Suppress("DEPRECATION")
            val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            @Suppress("DEPRECATION")
            val voluti = (if (sopra) WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED else 0) or
                (if (accendi) WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON else 0)
            window.setFlags(voluti, flags)
        }
        aggiornaTelefonoBloccato()
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val LOCK_AFTER_BG_MS = 5 * 60 * 1000L
        // Gli stessi veli di enableEdgeToEdge() per la navigazione a tre tasti.
        private val SCRIM_NAV_CHIARO = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val SCRIM_NAV_SCURO = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)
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
                try {
                    databaseHolder.supply(
                        DatabaseModule.openDatabase(applicationContext, passphrase, activeDbName())
                    )
                } catch (e: DbUnreadableException) {
                    // La biometrica ha funzionato ma la passphrase che ne è uscita
                    // non apre il database. Non si cancella niente: si resta
                    // bloccati e lo si dice.
                    Log.e(TAG, "Sblocco riuscito ma DB non apribile", e)
                    withContext(Dispatchers.Main) { _dbUnreadable.value = true }
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    _isLocked.value = false
                    _dbUnreadable.value = false
                    startRelays()
                }
            }
        } else {
            _isLocked.value = false
            // Risveglia subito i relay dopo uno sblocco biometrico a processo già caldo,
            // così eventuali messaggi arrivati durante il blocco compaiono senza attese.
            relaySession.wakeForPush()
        }
    }

    /**
     * Chiamato da FlectosNavHost quando l'autenticazione biometrica è stata invalidata
     * e l'utente ha scelto di cancellare tutti i dati.
     */
    /**
     * Relay, inbox e chiamate per l'app aperta, in qualunque modalita' di
     * notifica; il servizio sempre acceso solo in connessione diretta.
     */
    private fun startRelays() {
        relaySession.start()
        NostrWebSocketService.syncWithMode(this)
    }

    /**
     * "Cancella tutti i dati e ricomincia" dalla schermata di blocco.
     *
     * Si riavvia il processo invece di navigare al login: se l'app è partita già
     * bloccata il NavHost non è mai stato composto, e `navigate("login")` lanciava
     * IllegalStateException (A-UX-1). Il riavvio è anche la pulizia più completa:
     * repository, cache in memoria, sessioni NIP-46 e chiamate muoiono col processo.
     */
    fun onLockLogout() {
        NostrWebSocketService.stop(this)
        AppRestart.restart(this)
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
            startRelays()
            syncPush()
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
        val dbName = activeDbName()
        val dbFile = applicationContext.getDatabasePath(dbName)
        val esistente = keyManager.getDbPassphrase()

        if (esistente == null && dbFile.exists()) {
            // C'è un database cifrato e non abbiamo la sua passphrase. Coniarne
            // una nuova qui — che è ciò che faceva getOrCreateDbPassphrase — non
            // recuperava niente: rendeva soltanto il file illeggibile, e a valle
            // veniva scambiato per corrotto e cancellato. Fermarsi è l'unica
            // risposta onesta.
            Log.e(TAG, "Database presente ma passphrase assente: non ne conio una nuova")
            bloccaEAzzeraCache()
            _dbUnreadable.value = true
            return
        }

        // Nessun file: primo avvio o dopo un reset esplicito. Qui coniare è giusto,
        // e la ricreazione è autorizzata perché non c'è nulla da perdere.
        val passphrase = esistente ?: keyManager.getOrCreateDbPassphrase()
        try {
            withContext(Dispatchers.IO) {
                databaseHolder.supply(
                    DatabaseModule.openDatabase(
                        applicationContext,
                        passphrase,
                        dbName,
                        allowRecreate = !dbFile.exists(),
                    )
                )
            }
        } catch (e: DbUnreadableException) {
            Log.e(TAG, "Apertura DB fallita: resto bloccato, decide l'utente", e)
            bloccaEAzzeraCache()
            _dbUnreadable.value = true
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
        // FL-75 (audit 2026-09-21): FLAG_SECURE protegge dallo SGUARDO (screenshot,
        // anteprima nei recenti), questo protegge dal TOCCO: un overlay invisibile
        // sopra un pulsante che l'utente crede di premere per un'altra ragione. Da
        // API 31 il sistema lo fa da sé per le app con target S+, su 26-30 è l'unica
        // difesa.
        bloccaTocchiDaFinestreOscurate(window)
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

        // D2: la chiamata compare sopra il blocco del telefono, come WhatsApp.
        // Applicazione sincrona immediata sullo stato corrente prima del collector,
        // cosi' su ROM MIUI/Android meno recenti il WindowManager vede i flag gia' al primo frame.
        val initialCallStatus = callManager.state.value.status
        _chiamataVisibile.value = BloccoAppPolicy.mostraChiamataSopraBlocco(initialCallStatus)
        applicaChiamataSopraBlocco(initialCallStatus)
        callManager.state
            .map { it.status }
            .distinctUntilChanged()
            .onEach {
                _chiamataVisibile.value = BloccoAppPolicy.mostraChiamataSopraBlocco(it)
                applicaChiamataSopraBlocco(it)
            }
            .launchIn(lifecycleScope)
        // ACTION_USER_PRESENT / SCREEN_ON / SCREEN_OFF sono broadcast di sistema:
        // su Android 14+ vanno registrati con RECEIVER_EXPORTED, altrimenti il
        // sistema puo' scartare USER_PRESENT lasciando `_telefonoBloccato = true`
        // (schermo nero fisso allo sblocco). Il receiver non si fida mai del
        // broadcast: interroga sempre `KeyguardManager.isKeyguardLocked`.
        ContextCompat.registerReceiver(
            this, sbloccoTelefono,
            android.content.IntentFilter(Intent.ACTION_USER_PRESENT).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )

        // Inizializzazione sincrona del DB e dello stato di lock PRIMA di setContent.
        // Questo evita la race condition in cui il NavHost renderebbe "conversations"
        // e creerebbe ViewModel (che richiedono il DB) prima che DatabaseHolder sia pronto.
        if (keyManager.hasKeys()) {
            runBlocking {
                try {
                    val biometricEnabled = biometricRepository.isEnabled.first()
                    val hasEncryptedPass = biometricRepository.getEncryptedPassphrase() != null

                    // Lo STATO DEL SENSORE non entra più in questa decisione.
                    //
                    // Prima la condizione includeva `canAuthenticate(...) == SUCCESS`, e
                    // quando era falsa il ramo `else` spegneva la biometrica, cancellava
                    // la passphrase cifrata e la chiave Keystore — cioè distruggeva
                    // l'UNICA copia della passphrase SQLCipher, visto che abilitare il
                    // blocco chiama `removeDbPassphrase()`. Da lì l'apertura falliva, il
                    // database veniva cancellato e l'app partiva SBLOCCATA con la nsec
                    // ancora al suo posto.
                    //
                    // Il punto è che `canAuthenticate` risponde "non ora" per motivi
                    // TEMPORANEI: sensore occupato, HAL momentaneamente giù, e su
                    // parecchi OEM dopo cinque tentativi falliti. Cioè bastava sbagliare
                    // il dito cinque volte davanti al telefono di qualcun altro per
                    // togliergli il secondo fattore in silenzio e portargli via i dati.
                    //
                    // Ora: se il blocco è configurato, si resta bloccati. Punto. Il
                    // sensore lo interroga LockScreen, che sa già distinguere "riprova"
                    // da "chiave invalidata per sempre" e in quel secondo caso offre
                    // all'utente un'azione esplicita e distruttiva — che è l'unico posto
                    // in cui una scelta del genere può stare.
                    if (biometricEnabled && hasEncryptedPass) {
                        bloccaEAzzeraCache()
                    } else {
                        if (biometricEnabled) {
                            // Setup davvero incompleto: la biometrica risulta attiva ma la
                            // passphrase cifrata non c'è (aggiornamento da una versione
                            // senza crypto-binding). Qui non c'è niente da preservare —
                            // quella copia non esiste — quindi spegnere è corretto.
                            // Il database NON viene toccato: se ne occupa openDbNonBiometric,
                            // che si rifiuta di coniare una passphrase nuova sopra un file
                            // esistente.
                            Log.w(TAG, "Biometrica attiva ma senza passphrase cifrata: disattivo il blocco")
                            biometricRepository.setEnabled(false)
                            biometricRepository.clearEncryptedPassphrase()
                            biometricKeyManager.deleteKey()
                        }
                        openDbNonBiometric()
                    }
                } catch (e: Throwable) {
                    // ROBUSTEZZA AVVIO: un errore qui non deve propagarsi da onCreate,
                    // o l'app crasha a ogni avvio senza via d'uscita. Ma il vecchio
                    // fallback "spegni la biometrica e apri comunque" era la stessa
                    // porta distruttiva del ramo sopra, raggiungibile da qualunque
                    // eccezione. Ora si resta BLOCCATI e non si tocca nulla: al più
                    // l'utente riavvia, nel peggiore dei casi usa l'azione esplicita
                    // di LockScreen. Nessun dato sparisce da solo.
                    Log.e(TAG, "Init avvio fallito: resto bloccato senza modificare nulla", e)
                    bloccaEAzzeraCache()
                    _dbUnreadable.value = true
                }
            }
        }

        requestNotificationPermissionIfNeeded()

        // Il Service viene avviato solo se il DB è già pronto (no biometrica).
        // Con biometrica attiva, il Service parte in onBiometricUnlocked().
        if (keyManager.hasKeys() && databaseHolder.isReady()) {
            startRelays()
            requestIgnoreBatteryOptimizationsIfNeeded()
        }
        // Notifiche push: riallinea il server alla modalita' scelta e
        // all'identita' attiva. Non serve il database, solo la chiave.
        if (keyManager.hasKeys()) syncPush()

        handleNotificationIntent(intent)
        // Solo al primo avvio: dopo una rotazione l'intent e' lo stesso e il
        // dialog si riaprirebbe a ogni ricreazione dell'Activity.
        if (savedInstanceState == null) handleContactIntent(intent)
        handleCallAccept(intent)

        setContent {
            val themePreference by themeRepository.getTheme()
                .collectAsState(initial = ThemePreference.SYSTEM)
            val darkTheme = when (themePreference) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT  -> false
                ThemePreference.DARK   -> true
            }
            // Icone di status bar e barra di navigazione secondo il tema SCELTO:
            // con un tema forzato diverso dal sistema restavano quelle del sistema,
            // scure su nero o chiare su chiaro, cioè invisibili (A-UX-3).
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(SCRIM_NAV_CHIARO, SCRIM_NAV_SCURO) { darkTheme },
                )
                onDispose { }
            }
            FlectosTheme(darkTheme = darkTheme) {
                FlectosNavHost(
                    openChat    = openChat,
                    onChatOpened = { consumeOpenChat() },
                    onLoggedIn  = { onLoggedIn() },
                    isLocked    = isLocked,
                    telefonoBloccato = telefonoBloccato,
                    chiamataVisibile = chiamataVisibile,
                    dbUnreadable = dbUnreadable,
                    onUnlocked  = { passphrase -> onBiometricUnlocked(passphrase) },
                    onLockLogout = { onLockLogout() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val currentCallStatus = callManager.state.value.status
        _chiamataVisibile.value = BloccoAppPolicy.mostraChiamataSopraBlocco(currentCallStatus)
        applicaChiamataSopraBlocco(currentCallStatus)
        handleNotificationIntent(intent)
        handleCallAccept(intent)
        handleContactIntent(intent)
    }

    /**
     * Link `nostr:` (NIP-21) aperto da un'altra app, oppure testo/file condiviso
     * verso Flectos (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`).
     *
     * - `ACTION_VIEW` (`nostr:`): compila "Nuova chat" senza inviare nulla.
     * - `ACTION_SEND` / `ACTION_SEND_MULTIPLE` con stream/clipData URI: accetta SOLO
     *   URI `content://` non puntati al nostro `FileProvider`, e apre il selettore di
     *   destinazione (Messaggi salvati, chat, gruppo o Drive).
     * - `ACTION_SEND` con `text/plain`: se il testo contiene un contatto/invito noto
     *   apre "Nuova chat"; altrimenti apre il selettore di destinazione per inviarlo
     *   in una chat o nei Messaggi salvati.
     */
    private fun extractSharedUris(intent: Intent): List<Uri> {
        val raw = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (streamUri != null) raw.add(streamUri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (list != null) raw.addAll(list)
            }
        }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { raw.add(it) }
            }
        }
        return raw.distinct()
    }

    private fun handleContactIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                val text = when {
                    uri.scheme.equals("nostr", ignoreCase = true) -> uri.toString()
                    uri.scheme.equals("https", ignoreCase = true) &&
                        uri.host.equals("flectos.com", ignoreCase = true) &&
                        uri.path?.startsWith("/c/") == true ->
                        uri.path?.removePrefix("/c/")?.trim()?.takeIf { it.isNotEmpty() } ?: return
                    else -> return
                }
                val found = ContactInputParser.findIn(text)
                if (found == null) {
                    Toast.makeText(this, R.string.contact_intent_unrecognized, Toast.LENGTH_LONG).show()
                    return
                }
                IncomingContact.offer(ContactInputParser.displayForm(found))
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val uris = extractSharedUris(intent)
                if (uris.isNotEmpty()) {
                    val ownPkg = applicationContext.packageName
                    val allowed = uris.filter { IncomingShare.isAllowedUri(it.scheme, it.authority, ownPkg) }
                    if (allowed.isEmpty()) {
                        Toast.makeText(this, R.string.share_target_unsupported_uri, Toast.LENGTH_LONG).show()
                        return
                    }
                    if (allowed.size > IncomingShare.MAX_SHARED_FILES) {
                        Toast.makeText(
                            this,
                            getString(R.string.share_target_limit_notice, IncomingShare.MAX_SHARED_FILES),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    val sharedFiles = IncomingShare.capSharedFiles(allowed).map { streamUri ->
                        val mime = SafeMime.normalizeDeclared(contentResolver.getType(streamUri) ?: intent.type)
                        var rawName: String? = null
                        runCatching {
                            contentResolver.query(
                                streamUri,
                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                null, null, null,
                            )?.use { c ->
                                if (c.moveToFirst() && !c.isNull(0)) rawName = c.getString(0)
                            }
                        }
                        val safeName = IncomingShare.sanitizeFileName(rawName, mime)
                        IncomingShare.SharedFile(streamUri, mime, safeName)
                    }
                    val caption = IncomingShare.composeSharedText(
                        intent.getStringExtra(Intent.EXTRA_SUBJECT),
                        intent.getStringExtra(Intent.EXTRA_TEXT),
                    )
                    IncomingShare.offer(IncomingShare.SharedPayload.Files(sharedFiles, caption))
                    return
                }
                val rawTextFromExtra = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
                val rawText = rawTextFromExtra ?: run {
                    val clip = intent.clipData
                    var foundText: String? = null
                    if (clip != null) {
                        for (i in 0 until clip.itemCount) {
                            val candidate = clip.getItemAt(i)?.coerceToText(this)?.toString()?.trim()
                            if (!candidate.isNullOrEmpty()) {
                                foundText = candidate
                                break
                            }
                        }
                    }
                    foundText
                }
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotEmpty() }
                val found = rawText?.let { ContactInputParser.findIn(it) }
                if (found != null) {
                    IncomingContact.offer(ContactInputParser.displayForm(found))
                } else {
                    val combined = IncomingShare.composeSharedText(subject, rawText) ?: return
                    IncomingShare.offer(IncomingShare.SharedPayload.Text(combined))
                }
            }
        }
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

        // Questa Activity è il launcher: `exported="true"`, nessun
        // `android:permission`. Finché l'unico controllo era "l'extra c'è ed è
        // true", QUALSIASI app installata poteva fare
        //   am start -n com.flectos/.MainActivity --ez accept_call true
        // mentre il telefono squillava, e la chiamata veniva accettata: microfono
        // aperto, fotocamera pure se la chiamata era video, risposta 25051
        // pubblicata, audio in viaggio verso il peer. Nessun tocco dell'utente,
        // e RECORD_AUDIO già concesso a chiunque abbia mai fatto una chiamata.
        //
        // Il token sta solo nel PendingIntent della nostra notifica, che le altre
        // app non possono leggere, ed è monouso.
        val token = intent.getStringExtra(CallNotifier.EXTRA_ACCEPT_TOKEN)
        intent.removeExtra(CallNotifier.EXTRA_ACCEPT_TOKEN)
        if (!callManager.consumeAcceptToken(token)) {
            Log.w(TAG, "accept_call senza token valido: ignorato")
            return
        }

        // Niente controllo sul blocco dell'app: dalla decisione D2 rispondere si
        // può anche col blocco alzato, dalla schermata di chiamata che sta sopra
        // (FlectosNavHost). Rifiutare qui il "Rispondi" della notifica costringeva
        // a toccarlo due volte e non proteggeva niente in più. Resta il token
        // monouso qui sopra: è quello che tiene fuori le altre app.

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

    override fun onDestroy() {
        runCatching { unregisterReceiver(sbloccoTelefono) }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Rete deterministica allo sblocco del telefono: quando il keyguard sparisce
        // davvero la finestra riprende il focus e `isKeyguardLocked` e' false.
        // Durante una chiamata sopra il blocco (D2), `isKeyguardLocked` resta true
        // anche con `hasFocus == true`, quindi il velo nero sotto la chiamata resta.
        aggiornaTelefonoBloccato()
        if (hasFocus && !_telefonoBloccato.value) {
            chiudiCronometroBlocco()
        }
    }

    override fun onResume() {
        super.onResume()
        appState.isForeground = true
        aggiornaTelefonoBloccato()
        window.decorView.post { aggiornaTelefonoBloccato() }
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
        aggiornaTelefonoBloccato()
        if (_telefonoBloccato.value) {
            // Siamo visibili SOPRA il blocco del telefono: è una chiamata (D2), non
            // l'utente che torna nell'app. Si blocca se il tempo è scaduto, ma il
            // cronometro resta aperto: azzerarlo qui permetteva a uno squillo ogni
            // 4 minuti di tenere l'app sbloccata per sempre, senza che nessuno
            // sbloccasse il telefono. Si chiude allo sblocco (USER_PRESENT).
            valutaBlocco()
        } else {
            chiudiCronometroBlocco()
        }
        riprendiRelay()
    }

    /** Blocca se il tempo passato dall'ultima uscita supera la soglia. */
    private fun valutaBlocco() {
        val elapsed = if (backgroundedAt > 0) android.os.SystemClock.elapsedRealtime() - backgroundedAt else 0L
        // La regola sta in `BloccoAppPolicy`, che è pura e verificata: qui resta
        // solo l'effetto. Una chiamata NON rimanda più il blocco (A-SEC-1): la
        // sua schermata compare sopra quella di blocco, vedi FlectosNavHost.
        if (BloccoAppPolicy.valuta(elapsed, LOCK_AFTER_BG_MS) == BloccoAppPolicy.Esito.BLOCCA) {
            val shouldLock = runBlocking {
                biometricRepository.isEnabled.first() && keyManager.hasKeys() &&
                biometricRepository.getEncryptedPassphrase() != null
            }
            if (shouldLock) bloccaEAzzeraCache()
        }
    }

    /** L'utente è davvero di nuovo nell'app: si valuta il blocco e si azzera. */
    private fun chiudiCronometroBlocco() {
        valutaBlocco()
        backgroundedAt = 0L
    }

    /**
     * Ritorno in primo piano: relay, inbox e chiamate devono ripartire da soli.
     *
     * Anche col blocco biometrico attivo: il DB resta aperto mentre l'app e'
     * bloccata (lo sblocco "sblocca soltanto l'UI"), e i relay giravano gia' in
     * background — fermarli qui vorrebbe dire non ricevere niente finche' l'utente
     * non sblocca. Il servizio va riavviato perche' puo' essersi fermato nel
     * frattempo (quota dataSync esaurita, fine della finestra di una sveglia push).
     * Il tempo passato in background lo misura RelaySession, non questa Activity:
     * Android puo' distruggerla in background e ricrearla al ritorno, e un
     * cronometro tenuto qui ripartirebbe da zero proprio nel caso che conta.
     */
    private fun riprendiRelay() {
        relaySession.onForeground()
        notificationHelper.cancelWakeNotification()
        callNotifier.cancelLockedIncomingCall()
        callRinger.stopIfLockedFallback()
        // Al primo avvio il DB non e' ancora aperto: il servizio lo allinea startRelays.
        // In modalita' Google / UnifiedPush / Spente ferma subito eventuali servizi
        // residui o finestre di sveglia rimaste aperte.
        if (keyManager.hasKeys() && databaseHolder.isReady()) NostrWebSocketService.syncWithMode(this)
    }

    override fun onStop() {
        super.onStop()
        appState.isForeground = false
        // Un cronometro già aperto non si riscrive: se eravamo sopra il blocco del
        // telefono per una chiamata, il tempo conta da quando l'utente era uscito.
        if (backgroundedAt == 0L) backgroundedAt = android.os.SystemClock.elapsedRealtime()
        relaySession.onBackground()
    }

    private fun syncPush() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { pushController.onAppStart() }
                .onFailure { Log.w(TAG, "sync push fallito: ${it.message}") }
        }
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

    /**
     * Chiede l'esenzione dall'ottimizzazione batteria SOLO dopo il login e SOLO
     * quando serve davvero: modalita' DIRECT attiva su dispositivi/varianti senza
     * sveglie Google FCM (e mai nel flavor `play`, dove il permesso non e' dichiarato
     * per rispetto delle policy Play Store).
     */
    private fun requestIgnoreBatteryOptimizationsIfNeeded() {
        if (BuildConfig.FLAVOR == "play") return
        if (!pushController.keepsServiceRunning) return
        if (pushController.googleAvailable) return
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        val prefs = getSharedPreferences("flectos_ui", MODE_PRIVATE)
        if (prefs.getBoolean("battery_opt_asked", false)) return
        android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.notif_battery_title))
            .setMessage(getString(R.string.notif_battery_message))
            .setPositiveButton(getString(R.string.common_continue)) { _, _ ->
                prefs.edit().putBoolean("battery_opt_asked", true).apply()
                try {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    ))
                } catch (_: Exception) { }
            }
            .setNegativeButton(getString(R.string.common_not_now)) { _, _ ->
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
