package com.flectos.ui.update

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.domain.update.AppUpdater
import com.flectos.domain.update.UpdateState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val updater: AppUpdater,
) : ViewModel() {

    val isSupported: Boolean = updater.isSupported
    val variantLabel: String = updater.variantLabel
    val state: StateFlow<UpdateState> = updater.state
    val autoCheckEnabled: StateFlow<Boolean> = updater.autoCheckEnabled

    fun maybeAutoCheck() {
        if (!isSupported) return
        updater.cleanupOldApks()
        viewModelScope.launch {
            updater.checkForUpdates(force = false)
        }
    }

    fun checkNow() {
        if (!isSupported) return
        viewModelScope.launch {
            updater.checkForUpdates(force = true)
        }
    }

    fun download() {
        if (!isSupported) return
        viewModelScope.launch {
            updater.downloadUpdate()
        }
    }

    fun install(context: Context): Boolean = updater.installDownloadedUpdate(context)

    fun openPermissionSettings(context: Context) {
        updater.openUnknownSourcesSettings(context)
    }

    fun setAutoCheck(enabled: Boolean) {
        updater.setAutoCheckEnabled(enabled)
    }

    fun dismissBanner() {
        updater.dismissBanner()
    }
}
