package com.flectos.data.push

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Versione foss: niente Google. La modalita' "Google" non compare nemmeno. */
@Module
@InstallIn(SingletonComponent::class)
object FcmModule {
    @Provides @Singleton
    fun fcmTokenSource(): FcmTokenSource = object : FcmTokenSource {
        override val available = false
        override suspend fun token(): String? = null
        override suspend fun delete() {}
    }
}
