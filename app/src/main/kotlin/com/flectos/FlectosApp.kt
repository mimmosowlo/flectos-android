package com.flectos

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class FlectosApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        // PRIMA di super.onCreate(): l'inizializzazione di Hilt può essa stessa
        // crashare, e in quel caso vogliamo comunque lo stack trace.
        CrashLog.install(this)
        super.onCreate()
    }

    /**
     * Coil 3 esternalizza il network fetcher: senza una factory esplicita
     * (o senza che il classpath scanning trovi il modulo coil-network-okhttp)
     * AsyncImage non scarica gli avatar HTTPS — l'utente vede solo le iniziali
     * anche con il flag "mostra avatar esterni" attivo.
     *
     * Registriamo qui il fetcher in modo esplicito: regge anche con R8/minify
     * che potrebbero rimuovere la registrazione via androidx.startup.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory()) }
            .build()
}
