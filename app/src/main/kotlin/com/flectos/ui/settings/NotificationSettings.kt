package com.flectos.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.flectos.R
import com.flectos.data.local.BiometricRepository
import com.flectos.data.push.BackgroundStart
import com.flectos.data.push.BatteryBannerPolicy
import com.flectos.data.push.BatteryOptimizationHelper
import com.flectos.data.push.BatteryOptimizationMonitor
import com.flectos.data.push.NotificationContent
import com.flectos.data.push.PushController
import com.flectos.data.push.PushMode
import com.flectos.data.push.PushSettings
import com.flectos.data.push.PushSyncResult
import com.flectos.data.push.PushTestResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NotificationSettingsViewModel @Inject constructor(
    private val settings: PushSettings,
    private val controller: PushController,
    private val batteryOptimizationMonitor: BatteryOptimizationMonitor,
    private val notificationHelper: com.flectos.data.notifications.NotificationHelper,
    biometricRepository: BiometricRepository,
) : ViewModel() {
    val mode: StateFlow<PushMode> = settings.mode
    val content: StateFlow<NotificationContent> = settings.content
    val googleAvailable: Boolean = controller.googleAvailable
    val isIgnoringBatteryOptimizations: StateFlow<Boolean> = batteryOptimizationMonitor.isIgnoring
    val canRequestDirectBatteryExemption: Boolean = BatteryOptimizationHelper.canRequestDirectExemption()
    val biometricEnabled: StateFlow<Boolean> = biometricRepository.isEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun refreshBatteryOptimization() = batteryOptimizationMonitor.refresh()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Esito dell'ultimo cambio, da spiegare all'utente se qualcosa manca. */
    private val _result = MutableStateFlow<PushSyncResult?>(null)
    val result: StateFlow<PushSyncResult?> = _result.asStateFlow()

    private val _testBusy = MutableStateFlow(false)
    val testBusy: StateFlow<Boolean> = _testBusy.asStateFlow()

    private val _testResult = MutableStateFlow<PushTestResult?>(null)
    val testResult: StateFlow<PushTestResult?> = _testResult.asStateFlow()

    fun sendTestPush() {
        if (_testBusy.value || _busy.value) return
        _testBusy.value = true
        _testResult.value = null
        viewModelScope.launch {
            _testResult.value = runCatching { controller.sendTestPush(delaySec = 5) }
                .getOrDefault(PushTestResult.FAILED)
            _testBusy.value = false
        }
    }

    private val _hasDistributor = MutableStateFlow(false)
    val hasDistributor: StateFlow<Boolean> = _hasDistributor.asStateFlow()

    init {
        refreshDistributors()
    }

    fun refreshDistributors() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _hasDistributor.value = runCatching { controller.distributors().isNotEmpty() }.getOrDefault(false)
        }
    }

    fun setMode(mode: PushMode, activity: Activity?) {
        if (_busy.value || mode == settings.mode.value) return
        _busy.value = true
        _result.value = null
        viewModelScope.launch {
            _result.value = runCatching { controller.changeMode(mode, activity) }.getOrDefault(PushSyncResult.FAILED)
            _busy.value = false
        }
    }

    fun setContent(v: NotificationContent) {
        settings.setContent(v)
        if (v != NotificationContent.NAME_AND_TEXT) {
            notificationHelper.clearHistory()
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Impostazioni → Notifiche: come arrivano con l'app chiusa, e cosa mostrano.
 * Ogni voce dice in chiaro chi vede cosa, perche' e' una scelta di privacy.
 */
@Composable
fun NotificationSettingsCard(viewModel: NotificationSettingsViewModel = hiltViewModel()) {
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val content by viewModel.content.collectAsStateWithLifecycle()
    val biometricEnabled by viewModel.biometricEnabled.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    val testBusy by viewModel.testBusy.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val isIgnoringBatteryOptimizations by viewModel.isIgnoringBatteryOptimizations.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context.findActivity()
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasDistributor by viewModel.hasDistributor.collectAsStateWithLifecycle()
    var showManualDirectBatteryDialog by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshBatteryOptimization()
                viewModel.refreshDistributors()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                stringResource(R.string.settings_notif_mode),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Column(Modifier.selectableGroup()) {
                if (viewModel.googleAvailable) {
                    ChoiceRow(
                        stringResource(R.string.settings_notif_google),
                        stringResource(R.string.settings_notif_google_desc),
                        selected = mode == PushMode.GOOGLE, enabled = !busy,
                    ) { viewModel.setMode(PushMode.GOOGLE, activity) }
                }
                ChoiceRow(
                    stringResource(R.string.settings_notif_unifiedpush),
                    stringResource(
                        if (hasDistributor || mode == PushMode.UNIFIED_PUSH) R.string.settings_notif_unifiedpush_desc
                        else R.string.settings_notif_unifiedpush_missing
                    ),
                    selected = mode == PushMode.UNIFIED_PUSH, enabled = !busy && hasDistributor,
                ) { viewModel.setMode(PushMode.UNIFIED_PUSH, activity) }
                ChoiceRow(
                    stringResource(R.string.settings_notif_direct),
                    stringResource(R.string.settings_notif_direct_desc),
                    selected = mode == PushMode.DIRECT, enabled = !busy,
                ) {
                    val switchingToDirect = mode != PushMode.DIRECT
                    viewModel.refreshBatteryOptimization()
                    viewModel.setMode(PushMode.DIRECT, activity)
                    if (switchingToDirect && !viewModel.isIgnoringBatteryOptimizations.value) {
                        showManualDirectBatteryDialog = true
                    }
                }
                ChoiceRow(
                    stringResource(R.string.settings_notif_off),
                    stringResource(R.string.settings_notif_off_desc),
                    selected = mode == PushMode.OFF, enabled = !busy,
                ) { viewModel.setMode(PushMode.OFF, activity) }
            }
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.padding(4.dp).heightIn(max = 16.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.settings_notif_saving), style = MaterialTheme.typography.bodySmall)
                }
            }
            resultMessage(result)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (mode == PushMode.GOOGLE || mode == PushMode.UNIFIED_PUSH) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.sendTestPush() },
                    enabled = !busy && !testBusy,
                ) {
                    Text(
                        stringResource(
                            if (testBusy) R.string.settings_notif_test_sending
                            else R.string.settings_notif_test_action
                        )
                    )
                }
                when (testResult) {
                    PushTestResult.SCHEDULED -> Text(
                        stringResource(R.string.settings_notif_test_scheduled),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    PushTestResult.NOT_REGISTERED, PushTestResult.FAILED -> Text(
                        stringResource(R.string.settings_notif_test_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    null -> Unit
                }
            }
            DirectBatteryOptimizationGuide(
                mode = mode,
                isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                canRequestDirectExemption = viewModel.canRequestDirectBatteryExemption,
            )
            DirectOemBackgroundGuide(mode)
            BackgroundStartGuide(mode)
            CallPermissionsGuide()

            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Text(
                stringResource(R.string.settings_notif_content),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Column(Modifier.selectableGroup()) {
                ChoiceRow(
                    stringResource(R.string.settings_notif_content_text),
                    stringResource(R.string.settings_notif_content_text_desc),
                    selected = content == NotificationContent.NAME_AND_TEXT,
                    exposes = mode != PushMode.OFF && content == NotificationContent.NAME_AND_TEXT,
                ) { viewModel.setContent(NotificationContent.NAME_AND_TEXT) }
                ChoiceRow(
                    stringResource(R.string.settings_notif_content_name),
                    stringResource(R.string.settings_notif_content_name_desc),
                    selected = content == NotificationContent.NAME_ONLY,
                ) { viewModel.setContent(NotificationContent.NAME_ONLY) }
                ChoiceRow(
                    stringResource(R.string.settings_notif_content_none),
                    stringResource(R.string.settings_notif_content_none_desc),
                    selected = content == NotificationContent.NOTHING,
                ) { viewModel.setContent(NotificationContent.NOTHING) }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.settings_notif_lockscreen),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_notif_android_auto_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (biometricEnabled && content != NotificationContent.NOTHING) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.settings_notif_biometric_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showManualDirectBatteryDialog) {
        val canDirect = viewModel.canRequestDirectBatteryExemption
        AlertDialog(
            onDismissRequest = { showManualDirectBatteryDialog = false },
            title = { Text(stringResource(R.string.notif_battery_title)) },
            text = {
                Text(
                    stringResource(
                        if (canDirect) R.string.notif_battery_message
                        else R.string.notif_battery_message_play_settings
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showManualDirectBatteryDialog = false
                    BatteryOptimizationHelper.openExemptionFlow(context)
                }) {
                    Text(
                        stringResource(
                            if (canDirect) R.string.notif_battery_enable_action
                            else R.string.settings_notif_battery_open_settings
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualDirectBatteryDialog = false }) {
                    Text(stringResource(R.string.common_not_now))
                }
            },
        )
    }
}

@Composable
private fun DirectBatteryOptimizationGuide(
    mode: PushMode,
    isIgnoringBatteryOptimizations: Boolean,
    canRequestDirectExemption: Boolean,
) {
    if (!BatteryBannerPolicy.shouldShowInNotificationSettings(mode, isIgnoringBatteryOptimizations)) return
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.settings_notif_battery_title),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
    Text(
        stringResource(
            if (canRequestDirectExemption) R.string.settings_notif_battery_desc_direct
            else R.string.settings_notif_battery_desc_play
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(
        onClick = { BatteryOptimizationHelper.openExemptionFlow(context) },
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Text(
            stringResource(
                if (canRequestDirectExemption) R.string.notif_battery_enable_action
                else R.string.settings_notif_battery_open_settings
            )
        )
    }
}

@Composable
private fun DirectOemBackgroundGuide(mode: PushMode) {
    val context = LocalContext.current
    val oem = remember { BackgroundStart.currentDirectOem() }
    if (!BackgroundStart.shouldShowDirectOemWarning(mode, oem)) return
    val descRes = when (oem) {
        BackgroundStart.DirectOem.XIAOMI -> R.string.settings_notif_direct_oem_xiaomi
        BackgroundStart.DirectOem.SAMSUNG -> R.string.settings_notif_direct_oem_samsung
        BackgroundStart.DirectOem.OPPO_FAMILY -> R.string.settings_notif_direct_oem_oppo
        BackgroundStart.DirectOem.HUAWEI -> R.string.settings_notif_direct_oem_huawei
        BackgroundStart.DirectOem.VIVO -> R.string.settings_notif_direct_oem_vivo
        BackgroundStart.DirectOem.OTHER -> return
    }
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.settings_notif_direct_oem_title),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
    Text(
        stringResource(descRes),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(
        onClick = { BackgroundStart.openDirectOemSettings(context) },
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Text(stringResource(R.string.settings_notif_autostart_open))
    }
}

/**
 * Avvio automatico: senza, su molti telefoni chiudere l'app dalle recenti la
 * ferma del tutto e le sveglie push non arrivano piu'. Vedi [BackgroundStart].
 */
@Composable
private fun BackgroundStartGuide(mode: PushMode) {
    val context = LocalContext.current
    val vendor = remember { BackgroundStart.currentVendor() }
    // Letto una volta per apertura della schermata: l'ultima uscita non cambia
    // mentre l'utente e' qui.
    val forceStopped = remember { BackgroundStart.lastExitWasForceStop(context) }
    if (!BackgroundStart.shouldGuide(mode, vendor, forceStopped)) return
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.settings_notif_autostart_title),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
    if (forceStopped) {
        Text(
            stringResource(R.string.settings_notif_autostart_stopped),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Text(
        stringResource(R.string.settings_notif_autostart_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = { BackgroundStart.openSettings(context) }, modifier = Modifier.padding(top = 4.dp)) {
        Text(stringResource(R.string.settings_notif_autostart_open))
    }
}

@Composable
private fun CallPermissionsGuide() {
    val context = LocalContext.current
    val vendor = remember { BackgroundStart.currentVendor() }
    val canFullScreen = remember { BackgroundStart.canUseFullScreenIntent(context) }
    if (!BackgroundStart.shouldGuideCallPermissions(vendor, canFullScreen)) return
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.settings_notif_calls_bg_title),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
    Text(
        stringResource(R.string.settings_notif_calls_bg_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(
        onClick = { BackgroundStart.openCallPermissions(context) },
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Text(stringResource(R.string.settings_notif_calls_bg_open))
    }
}

@Composable
private fun resultMessage(result: PushSyncResult?): String? = when (result) {
    null, PushSyncResult.OK -> null
    PushSyncResult.NOT_AVAILABLE -> stringResource(R.string.settings_notif_err_google)
    PushSyncResult.WAITING_DISTRIBUTOR -> stringResource(R.string.settings_notif_err_distributor)
    PushSyncResult.SERVER_NOT_CONFIGURED -> stringResource(R.string.settings_notif_err_server)
    PushSyncResult.FAILED -> stringResource(R.string.settings_notif_err_failed)
}

@Composable
private fun ChoiceRow(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean = true,
    exposes: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (exposes) {
                    Modifier
                        .background(
                            Brush.horizontalGradient(
                                listOf(PostureColors.tint(), Color.Transparent)
                            )
                        )
                } else Modifier
            )
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (exposes) {
            Box(
                Modifier
                    .width(3.dp)
                    .heightIn(min = 48.dp)
                    .background(PostureColors.bar())
            )
        }
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 8.dp).weight(1f)) {
            val exposesLabel = if (exposes) stringResource(R.string.settings_exposes) else null
            val exposesColor = PostureColors.bar()
            val exposesFontSize = MaterialTheme.typography.labelSmall.fontSize
            Text(
                text = buildAnnotatedString {
                    append(title)
                    if (exposesLabel != null) {
                        append("  ·  ")
                        withStyle(
                            SpanStyle(
                                color = exposesColor,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = exposesFontSize,
                            )
                        ) {
                            append(exposesLabel)
                        }
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
