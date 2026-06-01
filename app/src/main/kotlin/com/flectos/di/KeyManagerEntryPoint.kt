package com.flectos.di

import com.flectos.domain.crypto.KeyManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface KeyManagerEntryPoint {
    fun keyManager(): KeyManager
}
