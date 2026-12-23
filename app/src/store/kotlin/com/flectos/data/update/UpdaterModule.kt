package com.flectos.data.update

import android.content.Context
import com.flectos.domain.update.AppUpdater
import com.flectos.domain.update.UpdateState
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Singleton

/** Varianti store (`play`, `foss`): nessun self-updater (requisito Play Store / F-Droid). */
@Module
@InstallIn(SingletonComponent::class)
object UpdaterModule {
    @Provides
    @Singleton
    fun provideAppUpdater(): AppUpdater = object : AppUpdater {
        override val isSupported: Boolean = false
        override val variantLabel: String = ""
        override val state: StateFlow<UpdateState> = MutableStateFlow(UpdateState.Idle)
        override val autoCheckEnabled: StateFlow<Boolean> = MutableStateFlow(false)
        override fun setAutoCheckEnabled(enabled: Boolean) {}
        override suspend fun checkForUpdates(force: Boolean) {}
        override suspend fun downloadUpdate() {}
        override fun installDownloadedUpdate(context: Context): Boolean = false
        override fun openUnknownSourcesSettings(context: Context) {}
        override fun dismissBanner() {}
        override fun cleanupOldApks() {}
    }
}
