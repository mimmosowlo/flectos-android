package com.flectos.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.BlossomPricing
import com.flectos.data.repository.EntitlementRepository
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

sealed interface BlossomPlanState {
    object Loading : BlossomPlanState
    data class Choose(val pricing: BlossomPricing) : BlossomPlanState
    data class Invoice(val bolt11: String, val amountSat: Long?) : BlossomPlanState
    object Success : BlossomPlanState
    /** Il motivo, come RISORSA: vedi `InboxPlanState.Error`. */
    data class Error(@StringRes val messageRes: Int) : BlossomPlanState
}

/**
 * Acquisto storage Blossom: tier parametrici `<gb>gb_<1m|1y>` (prezzo lineare per
 * GB, calcolato dalle tariffe del catalogo). reserve/renew → invoice → polling.
 * Il server RICALCOLA prezzo/quota dal tier: il client non può barare.
 */
@HiltViewModel
class BlossomPlanViewModel @Inject constructor(
    private val entitlementRepository: EntitlementRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<BlossomPlanState>(BlossomPlanState.Loading)
    val state: StateFlow<BlossomPlanState> = _state.asStateFlow()

    private var pollJob: Job? = null

    init { load() }

    fun load() {
        pollJob?.cancel()
        _state.value = BlossomPlanState.Loading
        viewModelScope.launch {
            runCatching { entitlementRepository.fetchBlossomCatalog() }
                .onSuccess { cat ->
                    val p = cat.pricing
                    _state.value = if (p != null) BlossomPlanState.Choose(p)
                                   else BlossomPlanState.Error(R.string.settings_rates_unavailable)
                }
                .onFailure { _state.value = BlossomPlanState.Error(R.string.settings_plans_unavailable) }
        }
    }

    /** period = "1m" | "1y". */
    fun purchase(gb: Int, period: String) {
        pollJob?.cancel()
        _state.value = BlossomPlanState.Loading
        val tier = "${gb}gb_$period"
        viewModelScope.launch {
            runCatching { entitlementRepository.reserveOrRenew("blossom", tier) }
                .onSuccess { res ->
                    val bolt11 = res.payment?.bolt11
                    when {
                        bolt11 != null -> {
                            _state.value = BlossomPlanState.Invoice(bolt11, res.payment?.amount_sat)
                            startPolling(tier)
                        }
                        res.status == "active" -> _state.value = BlossomPlanState.Success
                        else -> _state.value = BlossomPlanState.Error(R.string.settings_invoice_unavailable)
                    }
                }
                .onFailure { _state.value = BlossomPlanState.Error(R.string.settings_purchase_failed_short) }
        }
    }

    // Completo solo quando l'entitlement è attivo SUL tier acquistato: il tier free
    // (o quello precedente) già attivo non deve far scattare il successo prima del
    // pagamento.
    private fun startPolling(targetTier: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(3000)
                val st = runCatching { entitlementRepository.status("blossom") }.getOrNull()
                if (st?.active == true && st.tier == targetTier) {
                    _state.value = BlossomPlanState.Success
                    break
                }
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
    }
}
