package com.flectos.ui.settings

import com.flectos.util.svuotaCacheDecifrata
import android.app.Activity
import android.content.Context
import androidx.biometric.BiometricManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.BiometricRepository
import com.flectos.data.local.RelayRepository
import com.flectos.data.backup.BackupPointerService
import com.flectos.data.backup.BackupRepository
import kotlinx.coroutines.flow.asStateFlow
import com.flectos.data.local.ThemePreference
import com.flectos.data.local.ThemeRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.NostrWebSocketService
import com.flectos.data.remote.RelayStatus
import android.net.Uri
import androidx.annotation.StringRes
import com.flectos.R
import com.flectos.util.ErroreUi
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.crypto.Bech32
import com.flectos.domain.crypto.BiometricKeyManager
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip46SignerManager
import com.flectos.domain.crypto.NpubUtils
import com.flectos.domain.crypto.PasskeyEnrollResult
import com.flectos.domain.crypto.PasskeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.inject.Inject

// Attesa fra il PULL e il PUSH quando si accende una sincronizzazione. Pubblicare
// subito la lista locale sovrascriverebbe il backup remoto con quello che c'e' su
// QUESTO dispositivo — e dopo un "cancella dati", o su un telefono nuovo, e' vuoto.
// I pull sono additivi (uniscono, non rimuovono), quindi dando loro il tempo di
// arrivare il push successivo pubblica l'unione invece di una cancellazione.
private const val SYNC_PULL_GRACE_MS = 6_000L

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val relayRepository: RelayRepository,
    private val wsClient: NostrWebSocketClient,
    private val keyManager: KeyManager,
    private val profileRepository: ProfileRepository,
    private val themeRepository: ThemeRepository,
    private val biometricRepository: BiometricRepository,
    private val biometricKeyManager: BiometricKeyManager,
    private val nip46Signer: Nip46SignerManager,
    private val accountsRepository: com.flectos.data.repository.AccountsRepository,
    private val readStatusRepository: com.flectos.data.local.ReadStatusRepository,
    private val ringBudgetRepository: com.flectos.data.repository.RingBudgetRepository,
    private val identityChangeRepository: com.flectos.data.repository.IdentityChangeRepository,
    private val blockRepository: com.flectos.data.repository.BlockRepository,
    private val contactRepository: com.flectos.data.repository.ContactRepository,
    private val pushSettings: com.flectos.data.push.PushSettings,
    private val muteSyncRepository: com.flectos.data.repository.MuteSyncRepository,
    private val contactSyncRepository: com.flectos.data.repository.ContactSyncRepository,
    private val nicknameSyncRepository: com.flectos.data.repository.NicknameSyncRepository,
    private val inboxRepository: com.flectos.data.repository.InboxRepository,
    private val entitlementRepository: com.flectos.data.repository.EntitlementRepository,
    private val backupRepository: BackupRepository,
    private val callManager: com.flectos.domain.calls.CallManager,
    private val callSettingsRepository: com.flectos.data.local.CallSettingsRepository,
    private val iceServersRepository: com.flectos.data.repository.IceServersRepository,
    private val pushController: com.flectos.data.push.PushController,
    private val relaySession: com.flectos.data.remote.RelaySession,
    private val accountDataRepository: com.flectos.data.repository.AccountDataRepository,
    private val passkeyManager: PasskeyManager,
    private val databaseHolder: com.flectos.data.local.DatabaseHolder,
    private val notificationHelper: com.flectos.data.notifications.NotificationHelper,
) : ViewModel() {

    val canEnrollPasskey: Boolean
        get() = passkeyManager.isSupported && keyManager.getPrivateKeyHex() != null

    private val _passkeyBusy = MutableStateFlow(false)
    val passkeyBusy: StateFlow<Boolean> = _passkeyBusy.asStateFlow()

    private val _passkeyStatusRes = MutableStateFlow<Int?>(null)
    val passkeyStatusRes: StateFlow<Int?> = _passkeyStatusRes.asStateFlow()

    private val _passkeyErrorRes = MutableStateFlow<Int?>(null)
    val passkeyErrorRes: StateFlow<Int?> = _passkeyErrorRes.asStateFlow()

    fun enrollPasskey(activity: Activity) {
        if (_passkeyBusy.value) return
        viewModelScope.launch {
            _passkeyBusy.value = true
            _passkeyStatusRes.value = null
            _passkeyErrorRes.value = null
            when (passkeyManager.enrollPasskey(activity)) {
                PasskeyEnrollResult.Success -> _passkeyStatusRes.value = R.string.settings_passkey_saved
                PasskeyEnrollResult.Cancelled -> Unit
                PasskeyEnrollResult.PrfUnsupported -> _passkeyErrorRes.value = R.string.settings_passkey_error_prf
                PasskeyEnrollResult.RelayPublishFailed -> _passkeyErrorRes.value = R.string.settings_passkey_error_relay
                PasskeyEnrollResult.Error -> _passkeyErrorRes.value = R.string.settings_passkey_error_generic
            }
            _passkeyBusy.value = false
        }
    }

    // ── Multi-account ──────────────────────────────────────────────────────────
    private val _accounts = MutableStateFlow(accountsRepository.list())
    val accounts: StateFlow<List<com.flectos.data.repository.AccountsRepository.Account>> = _accounts
    private val _activePubkey = MutableStateFlow(accountsRepository.activePubkey())
    val activePubkey: StateFlow<String?> = _activePubkey

    fun refreshAccounts() {
        _accounts.value = accountsRepository.list()
        _activePubkey.value = accountsRepository.activePubkey()
    }

    /**
     * Attiva l'account scelto (ripristina credenziali + lo marca attivo).
     * Ritorna true se ok: la UI deve poi riavviare l'app ([AppRestart]) perché il
     * DB riparta sull'identità scelta. No-op se è già l'account attivo.
     */
    fun switchAccount(pubkeyHex: String, onSwitched: () -> Unit) {
        if (pubkeyHex == _activePubkey.value) return
        // Stesso motivo del logout: la chiamata appartiene all'identità che si
        // sta lasciando, e le credenziali TURN pure.
        callManager.teardown()
        viewModelScope.launch {
            // Le notifiche push vanno tolte all'identità che si lascia PRIMA di
            // cambiare chiave: dopo non potrebbe più firmare la richiesta, e lo
            // stesso telefono resterebbe legato a due identità.
            runCatching { pushController.leaveIdentity() }
            // Come il logout (audit 2026-12-05, A-SEC-9): i media decifrati in
            // cache sono in chiaro su disco e appartengono all'identità che si
            // lascia, e le notifiche già mostrate parlano delle sue chat.
            withContext(Dispatchers.IO) {
                svuotaCacheDecifrata(context)
                if (accountsRepository.activate(pubkeyHex)) {
                    withContext(Dispatchers.Main) { onSwitched() }
                }
            }
            notificationHelper.clearAll()
        }
    }

    val relays: StateFlow<List<String>> = relayRepository.relays
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelayRepository.DEFAULT_RELAYS)

    val relayStatuses: StateFlow<Map<String, RelayStatus>> = wsClient.relayStatuses

    /** Diario di connessione dei relay (Diagnostica). Vedi NostrWebSocketClient.relayLog. */
    val relayLog: StateFlow<List<com.flectos.data.remote.RelayLogEntry>> = wsClient.relayLog

    /** Il diario formattato, pronto da copiare e incollare. */
    fun relayLogAsText(): String {
        val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
        return relayLog.value.joinToString("\n") { e ->
            "${fmt.format(java.util.Date(e.ts))}  ${e.url.removePrefix("wss://")}  ${e.msg}"
        }
    }

    val themePreference: StateFlow<ThemePreference> = themeRepository.getTheme()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), themeRepository.getCachedTheme())

    fun setTheme(pref: ThemePreference) {
        viewModelScope.launch { themeRepository.setTheme(pref) }
    }

    val biometricEnabled: StateFlow<Boolean> = biometricRepository.isEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val pushMode: StateFlow<com.flectos.data.push.PushMode> = pushSettings.mode
    val pushContent: StateFlow<com.flectos.data.push.NotificationContent> = pushSettings.content

    data class BlockedUserItem(
        val pubkey: String,
        val displayName: String,
        val shortNpub: String,
    )

    // Utenti bloccati (per la sezione in Impostazioni), con nome/soprannome risolto.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val blockedUsers: StateFlow<List<BlockedUserItem>> = combine(
        blockRepository.blocked(),
        contactRepository.getAllNicknames(),
    ) { blockedList, nicknames ->
        blockedList.map { it.pubkey to (nicknames[it.pubkey.lowercase()] ?: nicknames[it.pubkey]) }
    }.flatMapLatest { pairs ->
        val pubkeys = pairs.map { it.first }
        if (pubkeys.isEmpty()) {
            flowOf(emptyList())
        } else {
            profileRepository.getProfiles(pubkeys).map { profileList ->
                val profileMap = profileList.associateBy { it.pubkey.lowercase() }
                pairs.map { (pk, nick) ->
                    BlockedUserItem(
                        pubkey = pk,
                        displayName = com.flectos.domain.DisplayNameResolver.resolve(nick, profileMap[pk.lowercase()], pk),
                        shortNpub = NpubUtils.npubShort(pk),
                    )
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun unblock(pubkey: String) {
        viewModelScope.launch { blockRepository.unblock(pubkey) }
    }

    // Sync cifrato dei blocchi (NIP-51 kind:10000, opt-in).
    val syncBlocks: StateFlow<Boolean> = relayRepository.syncBlocks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setSyncBlocks(enabled: Boolean) {
        viewModelScope.launch {
            relayRepository.setSyncBlocks(enabled)
            if (enabled) {
                muteSyncRepository.subscribe()
                delay(SYNC_PULL_GRACE_MS)
                muteSyncRepository.push()
            }
        }
    }

    // Sync cifrato della rubrica (NIP-51 kind:30000, opt-in).
    val syncContacts: StateFlow<Boolean> = relayRepository.syncContacts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setSyncContacts(enabled: Boolean) {
        viewModelScope.launch {
            relayRepository.setSyncContacts(enabled)
            if (enabled) {
                contactSyncRepository.subscribe()
                delay(SYNC_PULL_GRACE_MS)
                contactSyncRepository.push()
            }
        }
    }

    // Sync cifrato dei soprannomi (NIP-78 kind:30078, opt-in).
    val syncNicknames: StateFlow<Boolean> = relayRepository.syncNicknames
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setSyncNicknames(enabled: Boolean) {
        viewModelScope.launch {
            relayRepository.setSyncNicknames(enabled)
            if (enabled) {
                nicknameSyncRepository.subscribe()
                delay(SYNC_PULL_GRACE_MS)
                nicknameSyncRepository.push()
            }
        }
    }

    // Retention degli allegati chat in /allegati (giorni; 0 = mai). Default 360.
    val attachmentRetentionDays: StateFlow<Int> = relayRepository.attachmentRetentionDays
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 360)

    fun setAttachmentRetentionDays(days: Int) {
        viewModelScope.launch { relayRepository.setAttachmentRetentionDays(days) }
    }

    val compressPhotos: StateFlow<Boolean> = relayRepository.compressPhotos
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setCompressPhotos(enabled: Boolean) {
        viewModelScope.launch { relayRepository.setCompressPhotos(enabled) }
    }

    // ── Fase 4 — Inbox relay personale ──────────────────────────────────────────
    // Per-identità: la chiave in DataStore include la pubkey, perché il DataStore è
    // condiviso da tutti gli account mentre l'inbox è di uno solo.
    val inboxEnabled: StateFlow<Boolean> =
        (keyManager.getPublicKeyHex()?.let { relayRepository.inboxEnabled(it) } ?: flowOf(false))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** URL dell'inbox per l'identità corrente (per "Copia URL"), o null. */
    val inboxUrl: StateFlow<String?> = relayRepository.inboxHost
        .map { host -> keyManager.getPublicKeyHex()?.let { RelayRepository.inboxRelayUrl(host, it) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setInboxEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) inboxRepository.activate() else inboxRepository.deactivate()
        }
    }

    // Stato entitlement dell'inbox (paid-only): gating dello switch + badge retention.
    private val _inboxStatus = MutableStateFlow<com.flectos.data.repository.EntitlementStatus?>(null)
    val inboxStatus: StateFlow<com.flectos.data.repository.EntitlementStatus?> = _inboxStatus

    private val _inboxRetentionDays = MutableStateFlow<Int?>(null)
    val inboxRetentionDays: StateFlow<Int?> = _inboxRetentionDays

    /**
     * True se l'ULTIMA verifica del piano non è riuscita (rete, server, firma).
     *
     * Distinto da "nessun piano": inghiottire l'errore e mostrare `null` faceva
     * concludere all'app che l'utente non avesse un abbonamento — e il toggle gli
     * apriva la modale d'ACQUISTO pur avendolo già pagato. È successo davvero,
     * quando R8 rompeva la deserializzazione delle risposte entitlement.
     */
    private val _inboxCheckFailed = MutableStateFlow(false)
    val inboxCheckFailed: StateFlow<Boolean> = _inboxCheckFailed

    /** Rilegge stato + (se attivo) la retention del tier dal catalogo. Best-effort. */
    fun refreshInboxPlan() {
        viewModelScope.launch {
            val result = runCatching { entitlementRepository.status("inbox") }
            result.exceptionOrNull()?.let {
                android.util.Log.w("SettingsVM", "verifica piano inbox fallita: ${it.message}")
            }
            _inboxCheckFailed.value = result.isFailure
            val st = result.getOrNull()
            _inboxStatus.value = st
            val tier = st?.tier
            _inboxRetentionDays.value = if (st?.active == true && tier != null) {
                val cat = runCatching { entitlementRepository.fetchCatalog("inbox") }.getOrNull()
                cat?.firstOrNull { it.id == tier }?.quota?.retentionSec?.let { (it / 86400).toInt() }
            } else null
        }
    }

    // Uso/quota storage Blossom (sezione Spazio).
    private val _storageUsage = MutableStateFlow<com.flectos.data.repository.StorageUsage?>(null)
    val storageUsage: StateFlow<com.flectos.data.repository.StorageUsage?> = _storageUsage

    fun refreshStorage() {
        viewModelScope.launch {
            _storageUsage.value = runCatching { entitlementRepository.fetchStorageUsage() }.getOrNull()
        }
    }

    /**
     * True se il dispositivo supporta biometrica FORTE (impronta/volto).
     * DEVICE_CREDENTIAL (PIN/pattern) non è supportato con CryptoObject:
     * la passphrase del DB deve essere decifrata da hardware biometrico.
     */
    val isBiometricAvailable: Boolean by lazy {
        BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    /** Prepara il Cipher di cifratura per l'abilitazione biometrica. */
    fun prepareBiometricEnable(): Cipher = biometricKeyManager.getEncryptCipher()

    /**
     * Completa l'abilitazione biometrica dopo che l'utente si è autenticato.
     * Cifra la passphrase del DB con il cipher hardware-autenticato,
     * poi rimuove la passphrase da EncryptedSharedPreferences.
     */
    fun completeBiometricEnable(authenticatedCipher: Cipher) {
        viewModelScope.launch {
            runCatching {
                val passphrase = keyManager.getOrCreateDbPassphrase()
                val ciphertext = authenticatedCipher.doFinal(passphrase)
                val iv         = authenticatedCipher.iv
                biometricRepository.setEncryptedPassphrase(ciphertext, iv)
                biometricRepository.setEnabled(true)
                keyManager.removeDbPassphrase()
            }.onFailure { e ->
                android.util.Log.w("SettingsVM", "completeBiometricEnable fallito", e)
            }
        }
    }

    /** Prepara il Cipher di decifrazione per la disabilitazione biometrica. */
    suspend fun prepareDisableBiometric(): Cipher? {
        val (_, iv) = biometricRepository.getEncryptedPassphrase() ?: return null
        return biometricKeyManager.getDecryptCipher(iv)
    }

    /** Disabilita la biometrica senza richiedere auth (usato solo in stato inconsistente). */
    fun forceDisableBiometric() {
        viewModelScope.launch {
            biometricRepository.clearEncryptedPassphrase()
            biometricRepository.setEnabled(false)
            biometricKeyManager.deleteKey()
        }
    }

    /**
     * Completa la disabilitazione biometrica dopo che l'utente si è autenticato.
     * Decifra la passphrase e la ripristina in EncryptedSharedPreferences,
     * poi cancella i dati biometrici.
     */
    fun completeDisableBiometric(authenticatedCipher: Cipher) {
        viewModelScope.launch {
            runCatching {
                val (ciphertext, _) = biometricRepository.getEncryptedPassphrase() ?: return@launch
                val passphrase = authenticatedCipher.doFinal(ciphertext)
                withContext(Dispatchers.IO) {
                    keyManager.restoreDbPassphrase(passphrase)
                }
                biometricRepository.clearEncryptedPassphrase()
                biometricRepository.setEnabled(false)
                biometricKeyManager.deleteKey()
            }.onFailure { e ->
                android.util.Log.w("SettingsVM", "completeDisableBiometric fallito", e)
            }
        }
    }

    val npub: String get() = runCatching {
        val pubkey = keyManager.getPublicKeyHex() ?: return@runCatching "—"
        Bech32.encode("npub", pubkey)
    }.getOrElse { "—" }

    /** Il NIP-05 dichiarato nel proprio kind:0 (null = nessuno → nudge a registrarlo). */
    val myNip05: StateFlow<String?> = keyManager.getPublicKeyHex()?.let { pk ->
        profileRepository.getProfile(pk)
            .map { it?.nip05 }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    } ?: MutableStateFlow(null)

    fun addRelay(url: String) {
        viewModelScope.launch {
            runCatching {
                relayRepository.addRelay(url)
                wsClient.updateRelays(relays.value + url)
            }
        }
    }

    fun removeRelay(url: String) {
        viewModelScope.launch {
            relayRepository.removeRelay(url)
            wsClient.updateRelays(relays.value - url)
        }
    }

    fun resetRelays() {
        viewModelScope.launch {
            relayRepository.resetToDefaults()
            wsClient.updateRelays(RelayRepository.DEFAULT_RELAYS)
        }
    }

    val uploadServer: StateFlow<String> = relayRepository.uploadServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelayRepository.DEFAULT_UPLOAD_SERVER)

    fun setUploadServer(url: String) {
        viewModelScope.launch { runCatching { relayRepository.setUploadServer(url) } }
    }

    fun resetUploadServer() {
        viewModelScope.launch { relayRepository.resetUploadServer() }
    }

    val blossomServer: StateFlow<String> = relayRepository.blossomServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelayRepository.DEFAULT_BLOSSOM_SERVER)

    fun setBlossomServer(url: String) {
        viewModelScope.launch { runCatching { relayRepository.setBlossomServer(url) } }
    }

    fun resetBlossomServer() {
        viewModelScope.launch { relayRepository.setBlossomServer(RelayRepository.DEFAULT_BLOSSOM_SERVER) }
    }

    // ── Chiamate ───────────────────────────────────────────────────────────────

    val callSettings: StateFlow<com.flectos.data.local.CallSettings> =
        callSettingsRepository.settings.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            com.flectos.data.local.CallSettings(),
        )

    /**
     * Esiste un TURN utilizzabile? `null` finche' non si sa.
     *
     * Serve a non promettere una protezione che non possiamo applicare: le due
     * opzioni "nascondi il mio indirizzo" non hanno alcun effetto senza un
     * relay, e mostrarle attive sarebbe una bugia rivolta proprio a chi si e'
     * preso la briga di configurarsi. E' la stessa lezione gia' imparata sul
     * web, portata qui prima che l'errore si ripeta.
     */
    private val _relayDisponibile = MutableStateFlow<Boolean?>(null)
    val relayDisponibile: StateFlow<Boolean?> = _relayDisponibile

    private val _relaySource = MutableStateFlow<com.flectos.data.repository.IceServersRepository.Source?>(null)
    val relaySource: StateFlow<com.flectos.data.repository.IceServersRepository.Source?> = _relaySource

    private val _relayReason = MutableStateFlow<com.flectos.data.repository.IceServersRepository.Reason?>(null)
    val relayReason: StateFlow<com.flectos.data.repository.IceServersRepository.Reason?> = _relayReason

    /**
     * Interroga la rete SOLO a chiamate accese: la richiesta e' firmata NIP-98,
     * e con Amber quella firma e' un giro di andata e ritorno che non va imposto
     * a chi apre le Impostazioni per tutt'altro.
     */
    fun refreshRelayAvailability(force: Boolean = false) {
        viewModelScope.launch {
            if (!callSettingsRepository.current().callsEnabled) {
                _relayDisponibile.value = null
                _relaySource.value = null
                _relayReason.value = null
                return@launch
            }
            val cfg = runCatching { iceServersRepository.resolve(force = force) }.getOrNull()
            _relayDisponibile.value = cfg?.hasRelay ?: false
            _relaySource.value = cfg?.source
            _relayReason.value = cfg?.reason
        }
    }

    fun onCallsPlanActivated() {
        iceServersRepository.clearCache()
        refreshRelayAvailability(force = true)
    }

    fun setCallsEnabled(v: Boolean) {
        viewModelScope.launch {
            callSettingsRepository.setCallsEnabled(v)
            refreshRelayAvailability()
        }
    }

    fun setVideoCallsEnabled(v: Boolean) {
        viewModelScope.launch { callSettingsRepository.setVideoCallsEnabled(v) }
    }

    fun setCallsAllowFrom(v: com.flectos.data.local.CallsAllowFrom) {
        viewModelScope.launch { callSettingsRepository.setAllowFrom(v) }
    }

    fun setCallsRelayStrangers(v: Boolean) {
        viewModelScope.launch { callSettingsRepository.setRelayStrangers(v) }
    }

    fun setCallsForceRelay(v: Boolean) {
        viewModelScope.launch { callSettingsRepository.setForceRelay(v) }
    }

    fun saveCustomTurn(url: String, username: String, credential: String) {
        viewModelScope.launch {
            callSettingsRepository.setTurnOverride(url, username, credential)
            iceServersRepository.clearCache()
            refreshRelayAvailability()
        }
    }

    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setShowExternalAvatars(enabled: Boolean) {
        viewModelScope.launch { relayRepository.setShowExternalAvatars(enabled) }
    }

    // Parità col web: di default TRUE (vedi RelayRepository).
    val showConversationPreview: StateFlow<Boolean> = relayRepository.showConversationPreview
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    fun setShowConversationPreview(enabled: Boolean) {
        viewModelScope.launch { relayRepository.setShowConversationPreview(enabled) }
    }

    val blockScreenshots: StateFlow<Boolean> = relayRepository.blockScreenshots
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    fun setBlockScreenshots(enabled: Boolean) {
        viewModelScope.launch { relayRepository.setBlockScreenshots(enabled) }
    }

    // Discovery NIP-65 per profili/relay-list: default OFF per privacy (vedi RelayRepository).
    val relayDiscovery: StateFlow<Boolean> = relayRepository.relayDiscovery
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setRelayDiscovery(enabled: Boolean) {
        viewModelScope.launch {
            relayRepository.setRelayDiscovery(enabled)
            // Notifica ProfileRepository: al toggle ON avvia la sub kind:10002 e
            // lancia un fetch one-shot sui relay NIP-65 già scoperti; al toggle
            // OFF ciunscrrive. Senza questo hook, il toggle resterebbe solo in
            // DataStore e la sub vivrebbe della sola setTrackedContacts.
            profileRepository.onRelayDiscoveryChanged()
        }
    }

    // ── Backup/restore ─────────────────────────────────────────────────────────

    // Stato esposto alla UI; null = non ancora letto / errore di lettura.
    private val _lastBackup = MutableStateFlow<com.flectos.data.backup.BackupPointerService.Pointer?>(null)
    val lastBackup: StateFlow<com.flectos.data.backup.BackupPointerService.Pointer?> = _lastBackup.asStateFlow()

    // Stato di un'operazione in corso (true durante doBackup / doRestore).
    private val _backupBusy = MutableStateFlow(false)
    val backupBusy: StateFlow<Boolean> = _backupBusy.asStateFlow()

    // Messaggio di errore dell'ultima operazione (mostrato nella UI).
    // Descrittore, non frase: vedi `ErroreUi`.
    private val _backupError = MutableStateFlow<ErroreUi?>(null)
    val backupError: StateFlow<ErroreUi?> = _backupError.asStateFlow()

    /** Ripristino riuscito: un avviso, non un errore (prima finiva in rosso). */
    private val _backupRestored = MutableStateFlow(false)
    val backupRestored: StateFlow<Boolean> = _backupRestored.asStateFlow()

    private val _autoBackupOn: StateFlow<Boolean> = relayRepository.autoBackupOn
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    // Esposto pubblicamente per il binding `by collectAsStateWithLifecycle()` in Compose.
    val autoBackupOn: StateFlow<Boolean> = _autoBackupOn

    fun setAutoBackupOn(enabled: Boolean) {
        viewModelScope.launch { relayRepository.setAutoBackupOn(enabled) }
    }

    fun refreshLastBackup() {
        viewModelScope.launch {
            try {
                _lastBackup.value = backupRepository.lastBackupInfo()
                _backupError.value = null
            } catch (e: Exception) {
                _backupError.value = ErroreUi(R.string.settings_backup_read_error, e.message)
            }
        }
    }

    fun doBackup() {
        if (_backupBusy.value) return
        viewModelScope.launch {
            _backupBusy.value = true
            _backupError.value = null
            try {
                backupRepository.doBackup()
                _lastBackup.value = backupRepository.lastBackupInfo()
            } catch (e: Exception) {
                _backupError.value = ErroreUi(R.string.settings_backup_run_error, e.message)
            } finally {
                _backupBusy.value = false
            }
        }
    }

    fun doRestore() {
        if (_backupBusy.value) return
        viewModelScope.launch {
            _backupBusy.value = true
            _backupError.value = null
            _backupRestored.value = false
            try {
                backupRepository.doRestore()
                _backupRestored.value = true
            } catch (e: Exception) {
                _backupError.value = ErroreUi(R.string.settings_backup_restore_error, e.message)
            } finally {
                _backupBusy.value = false
            }
        }
    }

    /**
     * SECURITY: rimuovere identità + TUTTI gli artifatti residui.
     *  - chiavi: EncryptedSharedPreferences.clear()
     *  - connessioni websocket aperte: chiuse
     *  - Foreground Service: fermato (altrimenti continuerebbe a girare senza identità)
     *  - messaggi storici: cancellati dal DB (non più leggibili da chi prende il device)
     *  - notifiche residue: cancellate
     */
    fun logout(onDone: () -> Unit) {
        viewModelScope.launch {
            // PRIMA di tutto il resto: una chiamata in corso non deve
            // sopravvivere al logout. Senza questo il media P2P continuava a
            // fluire, microfono e fotocamera restavano aperti e il servizio in
            // foreground vivo — con l'utente convinto di essere uscito. E la
            // cache delle credenziali TURN passava all'identità successiva, che
            // avrebbe usato l'entitlement di quella precedente.
            callManager.teardown()
            // Finché la chiave c'è ancora: toglie questo telefono dalle notifiche
            // push dell'identità che esce. Ha un tetto di tempo interno.
            runCatching { pushController.leaveIdentity() }
            relaySession.stop()
            wsClient.disconnectAll()

            // Letti PRIMA di cancellare chiavi o registro (A-SEC-2).
            val pubkeyUscente = keyManager.getPublicKeyHex()
            val dbNameUscente = accountsRepository.activeDbName()

            withContext(Dispatchers.IO) {
                // Audit 2026-12-05 (A-SEC-2): azzera TUTTE le tabelle Room (incluse
                // pending_group_invites, blocked_users, deleted_messages,
                // ephemeral_timers, saved_contacts che prima restavano piene),
                // chiude SQLCipher e cancella FISICAMENTE il file DB dell'identità
                // uscente. Senza la cancellazione del file, al re-login successivo
                // `openDbNonBiometric` trovava il file orfano senza passphrase e
                // bloccava l'app con "dati non più apribili".
                if (databaseHolder.isReady()) {
                    runCatching { databaseHolder.get().clearAllTables() }
                    databaseHolder.closeAndReset()
                }
                runCatching { context.deleteDatabase(dbNameUscente) }
                    .onFailure { android.util.Log.e("SettingsVM", "Outgoing DB deletion failed (${it::class.java.simpleName})") }
            }
            // Chiudi la sessione NIP-46 prima di cancellare le chiavi.
            if (keyManager.isNip46Login()) nip46Signer.disconnect()
            // Rimuovi l'identità uscente dal registro multi-account PRIMA di decidere
            // se esistono altri account sul dispositivo e quali marker locali cancellare.
            val plan = withContext(Dispatchers.IO) {
                runCatching {
                    pubkeyUscente?.let {
                        accountsRepository.remove(it)
                        if (dbNameUscente == com.flectos.data.repository.AccountsRepository.LEGACY_DB_NAME) {
                            accountsRepository.clearLegacyOwnerIf(it)
                        }
                    }
                }.onFailure { android.util.Log.w("SettingsVM", "Rimozione account dal registro fallita: ${it.message}") }

                val computed = LogoutPolicy.plan(accountsRepository.list().map { it.pubkeyHex })
                // Media E2E decifrati in cache (plaintext su disco, FL-39).
                svuotaCacheDecifrata(context)
                com.flectos.util.svuotaResiduiLogout(
                    context,
                    onlyPubkeyHex = if (computed.wipeSharedPassphrase) null else pubkeyUscente,
                )
                // Metadati locali fuori dal DB (timestamp di lettura e registro squilli).
                if (computed.wipeSharedPassphrase) {
                    runCatching { readStatusRepository.clear() }
                } else {
                    pubkeyUscente?.let { runCatching { readStatusRepository.clearOwner(it) } }
                }
                runCatching { ringBudgetRepository.azzeraTutto() }
                pubkeyUscente?.let { runCatching { identityChangeRepository.clearOwner(it) } }
                if (computed.wipeSharedPassphrase) {
                    biometricRepository.clearEncryptedPassphrase()
                    biometricRepository.setEnabled(false)
                    biometricKeyManager.deleteKey()
                    keyManager.clear()
                } else {
                    keyManager.clearIdentityOnly(pubkeyUscente)
                    computed.nextActivePubkey?.let { accountsRepository.activate(it) }
                }
                computed
            }
            @Suppress("UNUSED_VARIABLE") val _donePlan = plan

            com.flectos.ui.navigation.IncomingShare.clearAll()
            NostrWebSocketService.stop(context)
            notificationHelper.clearAll()
            // Riavvio pulito del processo (come switchAccount e onLockLogout): distrugge
            // tutti i repository @Singleton e i vecchi DAO legati al DB appena chiuso,
            // garantendo che il login successivo (Passkey / nsec / Amber / NIP-46) parta
            // da uno stato pulito senza file orfani né schermata di errore DB.
            com.flectos.AppRestart.restart(context)
            onDone()
        }
    }

    // ── I dati che l'operatore conserva (GDPR art. 15, 17, 20) ─────────────────
    //
    // L'informativa promette che export e cancellazione si fanno «dalla
    // schermata impostazioni». Era vero sul web e non qui: una promessa
    // mantenuta su un client solo e' una promessa non mantenuta.

    /** Lo stato dei due comandi. Uno alla volta: sono entrambi lenti e firmati. */
    sealed interface DatiAccount {
        data object Fermo : DatiAccount
        data object InCorso : DatiAccount

        /**
         * C'e' un documento da consegnare all'utente.
         *
         * Il JSON resta QUI finche' non viene scritto: la scelta della
         * destinazione e' un giro nel selettore di sistema, e nel frattempo il
         * processo puo' essere ricreato. Tenerlo nel ViewModel e non in una
         * variabile della schermata significa che una rotazione non perde
         * l'unico export che l'utente ha in mano — e nel caso della
         * cancellazione quell'export non si puo' richiedere di nuovo.
         */
        data class DaSalvare(
            val json: String,
            val nomeFile: String,
            @StringRes val messaggio: Int,
            /** Quante righe sono state rimosse, solo dopo una cancellazione. */
            val riepilogo: Map<String, Int>?,
        ) : DatiAccount

        /** Il motivo arriva gia' tradotto dal repository (`CodiciApi`). */
        data class Errore(val motivo: String) : DatiAccount
    }

    private val _datiAccount = MutableStateFlow<DatiAccount>(DatiAccount.Fermo)
    val datiAccount: StateFlow<DatiAccount> = _datiAccount

    fun esportaDatiAccount() {
        if (_datiAccount.value is DatiAccount.InCorso) return
        _datiAccount.value = DatiAccount.InCorso
        viewModelScope.launch {
            runCatching { accountDataRepository.esporta() }
                .onSuccess {
                    _datiAccount.value = DatiAccount.DaSalvare(
                        json = it,
                        nomeFile = nomeFile("flectos-export"),
                        messaggio = R.string.settings_data_export_saved,
                        riepilogo = null,
                    )
                }
                .onFailure { _datiAccount.value = DatiAccount.Errore(motivoDi(it)) }
        }
    }

    fun eliminaAccountSulServer() {
        if (_datiAccount.value is DatiAccount.InCorso) return
        _datiAccount.value = DatiAccount.InCorso
        viewModelScope.launch {
            runCatching { accountDataRepository.elimina() }
                .onSuccess {
                    _datiAccount.value = DatiAccount.DaSalvare(
                        json = it.copiaFinale,
                        nomeFile = nomeFile("flectos-cancellazione"),
                        messaggio = R.string.settings_data_deleted,
                        riepilogo = it.cancellato,
                    )
                }
                .onFailure { _datiAccount.value = DatiAccount.Errore(motivoDi(it)) }
        }
    }

    /**
     * Scrive il documento dove l'utente ha scelto.
     *
     * Lo stato torna a `Fermo` SOLO se la scrittura riesce: se fallisce resta
     * `DaSalvare`, cosi' il pulsante «Salva il file» e' ancora li' e l'utente
     * puo' riprovare con un'altra destinazione. Dopo una cancellazione quel
     * documento non e' richiedibile una seconda volta.
     */
    private val savingExport = java.util.concurrent.atomic.AtomicBoolean(false)

    fun salvaDatiAccount(uri: Uri) {
        val stato = _datiAccount.value as? DatiAccount.DaSalvare ?: return
        if (!savingExport.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { flusso ->
                        flusso.write(stato.json.toByteArray(Charsets.UTF_8))
                    } ?: error("openOutputStream returned null for $uri")
                    _datiAccount.compareAndSet(stato, DatiAccount.Fermo)
                }.onFailure {
                    android.util.Log.w("SettingsVM", "Scrittura export fallita: ${it.message}")
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            R.string.settings_data_save_failed,
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            } finally {
                savingExport.set(false)
            }
        }
    }

    fun chiudiDatiAccount() {
        _datiAccount.value = DatiAccount.Fermo
    }

    /**
     * Il motivo da mostrare.
     *
     * `AccountDataException` porta gia' la frase tradotta (il repository la
     * risolve con `CodiciApi`); qualunque altra eccezione e' un guasto di
     * trasporto, e li' il messaggio di sistema e' inglese e tecnico: meglio la
     * nostra frase sulla rete.
     */
    private fun motivoDi(e: Throwable): String =
        (e as? com.flectos.data.repository.AccountDataException)?.message
            ?: context.getString(R.string.nip05_error_network)

    /** `flectos-export-2026-09-19.json`: la data serve a non sovrascrivere il precedente. */
    private fun nomeFile(prefisso: String): String {
        val giorno = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        return "$prefisso-$giorno.json"
    }
}
