package com.flectos.data.update

import com.flectos.domain.update.AppUpdater
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Varianti direct (`directPlay`, `directFoss`): collega il self-updater verificato. */
@Module
@InstallIn(SingletonComponent::class)
abstract class UpdaterModule {
    @Binds
    @Singleton
    abstract fun bindAppUpdater(impl: DirectAppUpdater): AppUpdater
}
