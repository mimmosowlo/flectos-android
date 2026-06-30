package com.flectos.ui.nip05

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.Nip05Repository
import com.flectos.domain.model.EntryStatus
import com.flectos.domain.model.Nip05Names
import com.flectos.domain.model.ReserveResult
import com.flectos.domain.model.Tier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Esito del check di disponibilità del nome. */
enum class Availability { IDLE, CHECKING, AVAILABLE, TAKEN }

/** Passo del flusso di registrazione. */
enum class RegPhase { FORM, RESERVING, INVOICE, ACTIVATED }

data class Nip05UiState(
    val name: String = "",
    val nameError: String? = null,
    val availability: Availability = Availability.IDLE,
    val tier: Tier = Tier.ONE_YEAR,
    val phase: RegPhase = RegPhase.FORM,
    val reservation: ReserveResult? = null,
    val actionError: String? = null,
)

/**
 * Flusso di registrazione di un NIP-05 @flectos.com (Fase 2). Usa
 * [Nip05Repository] che firma da sé (chiave locale/Amber/NIP-46). La gestione
 * dei nomi posseduti (lista/rinnovo/revoca) sarà la Fase 3.
 */
@HiltViewModel
class Nip05ViewModel @Inject constructor(
    private val repo: Nip05Repository,
) : ViewModel() {

    private val _ui = MutableStateFlow(Nip05UiState())
    val ui: StateFlow<Nip05UiState> = _ui.asStateFlow()

    private var availabilityJob: Job? = null
    private var pollJob: Job? = null

    fun onNameChange(raw: String) {
        val name = Nip05Names.normalize(raw)
        availabilityJob?.cancel()
        val formatError = Nip05Names.validate(name)
        when {
            // Campo vuoto: nessun errore, solo stato neutro.
            name.isEmpty() ->
                _ui.update { it.copy(name = name, nameError = null, availability = Availability.IDLE) }

            formatError != null ->
                _ui.update { it.copy(name = name, nameError = formatError, availability = Availability.IDLE) }

            Nip05Names.isReserved(name) ->
                _ui.update { it.copy(name = name, nameError = "Nome riservato.", availability = Availability.IDLE) }

            else -> {
                _ui.update { it.copy(name = name, nameError = null, availability = Availability.CHECKING) }
                availabilityJob = viewModelScope.launch {
                    delay(400) // debounce digitazione
                    val taken = runCatching { repo.lookupActiveName(name) }.getOrNull() != null
                    // Applica solo se il nome non è cambiato nel frattempo.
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
                    _ui.update { it.copy(phase = RegPhase.INVOICE, reservation = res) }
                    startPolling(res.name)
                }
                .onFailure { e ->
                    _ui.update { it.copy(phase = RegPhase.FORM, actionError = e.message ?: "Errore di rete.") }
                }
        }
    }

    /** Poll dello stato finché il pagamento attiva il nome (o la prenotazione scade). */
    private fun startPolling(name: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            // ~16 min a 3s/giro: oltre la scadenza tipica della prenotazione.
            repeat(320) {
                delay(3_000)
                val status = runCatching { repo.getStatus(name) }.getOrNull() ?: return@repeat
                when (status.status) {
                    EntryStatus.ACTIVE, EntryStatus.GRACE -> {
                        _ui.update { it.copy(phase = RegPhase.ACTIVATED) }
                        return@launch
                    }
                    EntryStatus.FREE, EntryStatus.REVOKED -> {
                        _ui.update {
                            it.copy(
                                phase = RegPhase.FORM,
                                actionError = "Prenotazione scaduta senza pagamento. Riprova.",
                            )
                        }
                        return@launch
                    }
                    EntryStatus.PENDING -> Unit // continua ad attendere
                }
            }
        }
    }

    /** Ricomincia da capo (nuova registrazione). */
    fun startOver() {
        availabilityJob?.cancel()
        pollJob?.cancel()
        _ui.value = Nip05UiState()
    }

    override fun onCleared() {
        super.onCleared()
        availabilityJob?.cancel()
        pollJob?.cancel()
    }
}
