package com.flectos.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.EntitlementRepository
import com.flectos.data.repository.EntitlementTier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.annotation.StringRes
import com.flectos.R

sealed interface InboxPlanState {
    object Loading : InboxPlanState
    data class Plans(val tiers: List<EntitlementTier>) : InboxPlanState
    data class Invoice(val bolt11: String, val amountSat: Long?, val tier: String) : InboxPlanState
    object Success : InboxPlanState
    /** Il motivo, come RISORSA: il testo si risolve dove c'e' un `Context`. */
    data class Error(@StringRes val messageRes: Int) : InboxPlanState
}

/**
 * Flusso d'acquisto del piano Inbox: carica il catalogo, riserva un tier (→ invoice
 * bolt11), poi fa polling dello stato finché l'entitlement diventa attivo.
 */
@HiltViewModel
class InboxPlanViewModel @Inject constructor(
    private val entitlementRepository: EntitlementRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<InboxPlanState>(InboxPlanState.Loading)
    val state: StateFlow<InboxPlanState> = _state.asStateFlow()

    private var pollJob: Job? = null

    init { loadPlans() }

    fun loadPlans() {
        pollJob?.cancel()
        _state.value = InboxPlanState.Loading
        viewModelScope.launch {
            runCatching { entitlementRepository.fetchCatalog("inbox") }
                .onSuccess { _state.value = InboxPlanState.Plans(it) }
                .onFailure { _state.value = InboxPlanState.Error(R.string.settings_plans_unavailable) }
        }
    }

    fun purchase(tier: String) {
        pollJob?.cancel()
        _state.value = InboxPlanState.Loading
        viewModelScope.launch {
            runCatching { entitlementRepository.reserveOrRenew("inbox", tier) }
                .onSuccess { res ->
                    val bolt11 = res.payment?.bolt11
                    when {
                        bolt11 != null -> {
                            _state.value = InboxPlanState.Invoice(bolt11, res.payment?.amount_sat, tier)
                            startPolling(tier)
                        }
                        res.status == "active" -> _state.value = InboxPlanState.Success
                        else -> _state.value = InboxPlanState.Error(R.string.settings_invoice_unavailable)
                    }
                }
                .onFailure { _state.value = InboxPlanState.Error(R.string.settings_purchase_failed_short) }
        }
    }

    // Completo quando l'entitlement è attivo SUL tier acquistato: un tier diverso
    // già attivo (es. upgrade base→plus) non deve far scattare il successo prima
    // del pagamento.
    private fun startPolling(targetTier: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(3000)
                val st = runCatching { entitlementRepository.status("inbox") }.getOrNull()
                if (st?.active == true && st.tier == targetTier) {
                    _state.value = InboxPlanState.Success
                    break
                }
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
    }
}
