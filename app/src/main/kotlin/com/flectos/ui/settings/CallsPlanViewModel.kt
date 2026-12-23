package com.flectos.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.R
import com.flectos.data.repository.EntitlementRepository
import com.flectos.data.repository.EntitlementTier
import com.flectos.data.repository.IceServersRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.roundToLong

sealed interface CallsPlanState {
    object Loading : CallsPlanState
    data class Plans(val tiers: List<EntitlementTier>) : CallsPlanState
    data class Invoice(val bolt11: String, val amountSat: Long?, val tier: String) : CallsPlanState
    object Success : CallsPlanState
    data class Error(@StringRes val messageRes: Int) : CallsPlanState
}

/**
 * Average cost per day in satoshis for multi-day Calls tiers, or null when
 * the tier has no fixed duration or spans a single day.
 */
fun callsPerDaySat(tier: EntitlementTier): Long? {
    val durationSec = tier.durationSec ?: return null
    val days = max(1L, (durationSec / 86400.0).roundToLong())
    if (days <= 1L) return null
    return (tier.priceSat.toDouble() / days).roundToLong()
}

/**
 * In-app purchase flow for the Flectos Calls TURN relay plan (`calls` service):
 * loads catalog, reserves or renews a duration tier, displays Lightning invoice,
 * and polls status until newly activated or extended.
 */
@HiltViewModel
class CallsPlanViewModel @Inject constructor(
    private val entitlementRepository: EntitlementRepository,
    private val iceServersRepository: IceServersRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<CallsPlanState>(CallsPlanState.Loading)
    val state: StateFlow<CallsPlanState> = _state.asStateFlow()

    private var pollJob: Job? = null

    init { loadPlans() }

    fun loadPlans() {
        pollJob?.cancel()
        _state.value = CallsPlanState.Loading
        viewModelScope.launch {
            runCatching { entitlementRepository.fetchCatalog("calls") }
                .onSuccess { tiers ->
                    _state.value = CallsPlanState.Plans(tiers.sortedBy { it.priceSat })
                }
                .onFailure {
                    _state.value = CallsPlanState.Error(R.string.settings_plans_unavailable)
                }
        }
    }

    fun purchase(tier: String) {
        pollJob?.cancel()
        _state.value = CallsPlanState.Loading
        viewModelScope.launch {
            val before = runCatching { entitlementRepository.status("calls") }.getOrNull()
            val wasActive = before?.active == true
            val baselinePaidUntil = before?.paid_until ?: 0L
            runCatching { entitlementRepository.reserveOrRenew("calls", tier) }
                .onSuccess { res ->
                    val bolt11 = res.payment?.bolt11
                    when {
                        bolt11 != null -> {
                            _state.value = CallsPlanState.Invoice(bolt11, res.payment.amount_sat, tier)
                            startPolling(wasActive, baselinePaidUntil)
                        }
                        res.status == "active" -> {
                            iceServersRepository.clearCache()
                            _state.value = CallsPlanState.Success
                        }
                        else -> _state.value = CallsPlanState.Error(R.string.settings_invoice_unavailable)
                    }
                }
                .onFailure {
                    _state.value = CallsPlanState.Error(R.string.settings_purchase_failed_short)
                }
        }
    }

    // Detects both first activation and renewal of an already-active plan
    // (where tier may stay the same while paid_until increases).
    private fun startPolling(wasActive: Boolean, baselinePaidUntil: Long) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(3000)
                val st = runCatching { entitlementRepository.status("calls") }.getOrNull()
                if (st?.active == true && (!wasActive || (st.paid_until ?: 0L) > baselinePaidUntil)) {
                    iceServersRepository.clearCache()
                    _state.value = CallsPlanState.Success
                    break
                }
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
    }
}
