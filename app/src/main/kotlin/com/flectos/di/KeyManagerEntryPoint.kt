package com.flectos.di

import com.flectos.data.local.BiometricRepository
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.repository.AccountsRepository
import com.flectos.domain.crypto.BiometricKeyManager
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface KeyManagerEntryPoint {
    fun keyManager(): KeyManager
    fun biometricRepository(): BiometricRepository
    fun biometricKeyManager(): BiometricKeyManager
    fun databaseHolder(): DatabaseHolder
    fun accountsRepository(): AccountsRepository
    fun backgroundDbOpener(): com.flectos.data.local.BackgroundDbOpener
}
