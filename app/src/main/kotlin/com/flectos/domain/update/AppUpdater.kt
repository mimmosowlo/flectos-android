package com.flectos.domain.update

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/**
 * Contratto di aggiornamento in-app.
 *
 * - Varianti `play` e `foss`: implementazione no-op (`isSupported == false`), zero
 *   permesso `REQUEST_INSTALL_PACKAGES` e zero traffico verso l'endpoint release.
 * - Varianti `directPlay` e `directFoss`: controllo anonimo su `flectos.com`,
 *   download in cache privata, verifica SHA-256 e installazione via `FileProvider`.
 */
interface AppUpdater {
    val isSupported: Boolean
    val variantLabel: String
    val state: StateFlow<UpdateState>
    val autoCheckEnabled: StateFlow<Boolean>

    fun setAutoCheckEnabled(enabled: Boolean)
    suspend fun checkForUpdates(force: Boolean = false)
    suspend fun downloadUpdate()
    fun installDownloadedUpdate(context: Context): Boolean
    fun openUnknownSourcesSettings(context: Context)
    fun dismissBanner()
    fun cleanupOldApks()
}
