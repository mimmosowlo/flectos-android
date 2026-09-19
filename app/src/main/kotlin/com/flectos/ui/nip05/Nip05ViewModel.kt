package com.flectos.ui.nip05

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.Nip05Exception
import com.flectos.data.repository.Nip05Repository
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.model.EntryStatus
import com.flectos.domain.model.MyName
import com.flectos.domain.model.Nip05Names
import com.flectos.domain.model.ReservePayment
import com.flectos.domain.model.Tier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.flectos.R
import com.flectos.util.ErroreUi
import androidx.annotation.StringRes

/** Esito del check di disponibilità del nome. */
enum class Availability { IDLE, CHECKING, AVAILABLE, TAKEN }

/** Passo del flusso di registrazione/rinnovo. */
enum class RegPhase { FORM, RESERVING, INVOICE, ACTIVATED }

data class Nip05UiState(
    // --- Registrazione ---
    val name: String = "",
    val nameError: Nip05Names.Validation.Error? = null,
    val availability: Availability = Availability.IDLE,
    val tier: Tier = Tier.ONE_YEAR,
    val phase: RegPhase = RegPhase.FORM,
    val actionError: ErroreUi? = null,
    // --- Invoice (condiviso reserve/renew) ---
    val invoiceName: String = "",            // local-part, senza @flectos.com
    val invoicePayment: ReservePayment? = null,
    val invoiceAmountSat: Long = 0,
    // --- I miei nomi ---
    val myNames: List<MyName> = emptyList(),
    val namesLoading: Boolean = false,
    val namesLoaded: Boolean = false,
    val autoLoadNames: Boolean = true,
    val busyName: String? = null,            // nome con un'azione in corso
    val rowError: Int? = null,
    val currentNip05: String? = null,        // nip05 dichiarato nel proprio kind:0
)

/**
 * Registrazione + gestione dei NIP-05 @flectos.com (Fase 2 + 3a). Usa
 * [Nip05Repository] che firma da sé (chiave locale/Amber/NIP-46). Il "usa come
 * mio NIP-05" (pubblicazione kind:0) arriva nella Fase 3b.
 */
@HiltViewModel
class Nip05ViewModel @Inject constructor(
    private val repo: Nip05Repository,
    private val profileRepo: ProfileRepository,
    keyManager: KeyManager,
) : ViewModel() {

    private val myPubkey: String? = keyManager.getPublicKeyHex()

    private val _ui = MutableStateFlow(
        // Con Amber/NIP-46 la lista richiede una firma (popup del signer): non la
        // carichiamo all'apertura, l'utente la chiede esplicitamente. Con chiave
        // locale la firma è silenziosa → carichiamo subito.
        Nip05UiState(autoLoadNames = !keyManager.isAmberLogin() && !keyManager.isNip46Login()),
    )
    val ui: StateFlow<Nip05UiState> = _ui.asStateFlow()

    private var availabilityJob: Job? = null
    private var pollJob: Job? = null
    private var pollTargetExpiry: Long? = null // rinnovo: scadenza minima attesa

    init {
        if (_ui.value.autoLoadNames) loadMyNames()
        // Osserva il nip05 dichiarato nel proprio kind:0 per marcare quale nome
        // è quello attualmente impostato come identità.
        myPubkey?.let { pk ->
            profileRepo.getProfile(pk)
                .onEach { p -> _ui.update { it.copy(currentNip05 = p?.nip05) } }
                .launchIn(viewModelScope)
        }
    }

    /** Imposta `name@flectos.com` come proprio NIP-05 (pubblica il kind:0). */
    fun useAsMyNip05(name: String) {
        if (_ui.value.busyName != null) return
        _ui.update { it.copy(busyName = name, rowError = null) }
        viewModelScope.launch {
            runCatching { profileRepo.setProfileNip05("$name@flectos.com") }
                .onSuccess { _ui.update { it.copy(busyName = null) } }
                .onFailure { e ->
                    _ui.update { it.copy(busyName = null, rowError = R.string.nip05_error_set) }
                }
        }
    }

    // ── Registrazione: nome + disponibilità ──────────────────────────────────

    fun onNameChange(raw: String) {
        val name = Nip05Names.normalize(raw)
        availabilityJob?.cancel()
        val formatError = Nip05Names.validate(name).takeIf { it is Nip05Names.Validation.Error }
        when {
            name.isEmpty() ->
                _ui.update { it.copy(name = name, nameError = null, availability = Availability.IDLE) }
            formatError is Nip05Names.Validation.Error ->
                _ui.update { it.copy(name = name, nameError = formatError, availability = Availability.IDLE) }
            Nip05Names.isReserved(name) ->
                _ui.update {
                    it.copy(
                        name = name,
                        nameError = Nip05Names.Validation.Error(R.string.nip05_reserved),
                        availability = Availability.IDLE
                    )
                }
            else -> {
                _ui.update { it.copy(name = name, nameError = null, availability = Availability.CHECKING) }
                availabilityJob = viewModelScope.launch {
                    delay(400) // debounce
                    val taken = runCatching { repo.lookupActiveName(name) }.getOrNull() != null
                    if (_ui.value.name == name) {
                        _ui.update {
                            it.copy(availability = if (taken) Availability.TAKEN else Availability.AVAILABLE)
                        }
                    }
                }
            }
        }
    }

    fun selectTier(tier: Tier) = _ui.update { it.copy(tier = tier) }

    fun canReserve(): Boolean {
        val s = _ui.value
        return s.name.isNotEmpty() &&
            s.nameError == null &&
            s.availability == Availability.AVAILABLE &&
            s.phase == RegPhase.FORM
    }

    fun reserve() {
        if (!canReserve()) return
        val s = _ui.value
        _ui.update { it.copy(phase = RegPhase.RESERVING, actionError = null) }
        viewModelScope.launch {
            runCatching { repo.reserve(s.name, s.tier) }
                .onSuccess { res ->
                    pollTargetExpiry = null
                    enterInvoice(res.name, res.payment, res.payment.amountSat ?: s.tier.priceSat.toLong())
                }
                .onFailure { e ->
                    _ui.update {
                        it.copy(phase = RegPhase.FORM, actionError = erroreDiPrenotazione(e))
                    }
                }
        }
    }

    // ── I miei nomi: lista / rinnovo / revoca / ripristino ────────────────────

    fun loadMyNames() {
        if (_ui.value.namesLoading) return
        _ui.update { it.copy(namesLoading = true, rowError = null) }
        viewModelScope.launch {
            runCatching { repo.listMyNames() }
                .onSuccess { list ->
                    _ui.update {
                        it.copy(myNames = list.sortedBy { n -> n.name }, namesLoading = false, namesLoaded = true)
                    }
                }
                .onFailure { e ->
                    _ui.update {
                        it.copy(namesLoading = false, namesLoaded = true, rowError = R.string.nip05_error_load)
                    }
                }
        }
    }

    fun renew(name: String, tier: Tier) {
        if (_ui.value.busyName != null) return
        _ui.update { it.copy(busyName = name, rowError = null) }
        viewModelScope.launch {
            runCatching { repo.renew(name, tier) }
                .onSuccess { res ->
                    pollTargetExpiry = res.wouldExpireAt
                    _ui.update { it.copy(busyName = null) }
                    enterInvoice(res.name, res.payment, res.payment.amountSat ?: tier.priceSat.toLong())
                }
                .onFailure { e ->
                    _ui.update { it.copy(busyName = null, rowError = R.string.nip05_error_renew) }
                }
        }
    }

    /**
     * Distingue «il server ha risposto e ha detto perche'» da «non ci siamo
     * arrivati».
     *
     * Prima era sempre `nip05_error_network`, e un 409 «nome gia' preso» si
     * leggeva «Errore di rete»: l'utente andava a cercare un problema di
     * connessione che non c'era, invece di cambiare nome. Il motivo del server
     * arriva gia' tradotto da `CodiciApi`, quindi qui basta mostrarlo.
     *
     * `code != null` e' il discrimine giusto: lo imposta solo il ramo che ha
     * letto una RISPOSTA HTTP. Un timeout o un DNS che non risolve lanciano
     * un'altra eccezione, senza codice, e restano «errore di rete» — che li'
     * e' la verita'.
     */
    private fun erroreDiPrenotazione(e: Throwable): ErroreUi {
        val motivo = (e as? Nip05Exception)?.takeIf { it.code != null }?.message
        return if (motivo.isNullOrBlank()) ErroreUi(R.string.nip05_error_network)
        else ErroreUi(R.string.nip05_error_reason, motivo)
    }

    fun revoke(name: String) = rowAction(name, R.string.nip05_error_revoke) { repo.revoke(name) }

    fun restore(name: String) = rowAction(name, R.string.nip05_error_restore) { repo.restore(name) }

    private fun rowAction(name: String, @StringRes errMsg: Int, block: suspend () -> Unit) {
        if (_ui.value.busyName != null) return
        _ui.update { it.copy(busyName = name, rowError = null) }
        viewModelScope.launch {
            runCatching { block() }
                .onSuccess {
                    _ui.update { it.copy(busyName = null) }
                    loadMyNames()
                }
                .onFailure { e ->
                    _ui.update { it.copy(busyName = null, rowError = errMsg) }
                }
        }
    }

    // ── Invoice + polling (condiviso reserve/renew) ──────────────────────────

    private fun enterInvoice(name: String, payment: ReservePayment, amountSat: Long) {
        _ui.update {
            it.copy(phase = RegPhase.INVOICE, invoiceName = name, invoicePayment = payment, invoiceAmountSat = amountSat)
        }
        startPolling(name)
    }

    private fun startPolling(name: String) {
        pollJob?.cancel()
        val target = pollTargetExpiry
        pollJob = viewModelScope.launch {
            repeat(320) { // ~16 min a 3s/giro
                delay(3_000)
                val st = runCatching { repo.getStatus(name) }.getOrNull() ?: return@repeat
                val activeNow = st.status == EntryStatus.ACTIVE || st.status == EntryStatus.GRACE
                // Rinnovo: serve che la scadenza sia AVANZATA (o lifetime = null).
                val targetReached = target == null || st.expiresAt == null || st.expiresAt >= target
                if (activeNow && targetReached) {
                    _ui.update { it.copy(phase = RegPhase.ACTIVATED) }
                    loadMyNames()
                    return@launch
                }
                if (st.status == EntryStatus.FREE || st.status == EntryStatus.REVOKED) {
                    _ui.update {
                        it.copy(
                            phase = RegPhase.FORM,
                            actionError = ErroreUi(R.string.nip05_error_expired)
                        )
                    }
                    return@launch
                }
            }
        }
    }

    /** Torna al form per una nuova registrazione (mantiene la lista dei nomi). */
    fun startOver() {
        availabilityJob?.cancel()
        pollJob?.cancel()
        pollTargetExpiry = null
        _ui.update {
            it.copy(
                name = "", nameError = null, availability = Availability.IDLE, tier = Tier.ONE_YEAR,
                phase = RegPhase.FORM, actionError = null,
                invoiceName = "", invoicePayment = null, invoiceAmountSat = 0,
            )
        }
        loadMyNames()
    }

    override fun onCleared() {
        super.onCleared()
        availabilityJob?.cancel()
        pollJob?.cancel()
    }
}
