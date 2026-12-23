package com.flectos.di

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

@Provides
@Singleton
fun provideOkHttpClient(): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)   // WebSocket — nessun timeout di lettura
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS) // keepalive
        .build()

// disableHtmlEscaping: NIP-01 richiede JSON canonico SENZA escaping HTML.
// Lo stesso vale per la serializzazione wire degli EVENT verso i relay:
// alcuni relay ricalcolano l'id direttamente dal JSON in ingresso senza
// re-canonicalizzare, e con HTML-escaping ('=' → '=') l'id non matcha
// più quello firmato → l'evento viene rifiutato con "id does not match".
@Provides
@Singleton
fun provideGson(): Gson = GsonBuilder().disableHtmlEscaping().create()
}
