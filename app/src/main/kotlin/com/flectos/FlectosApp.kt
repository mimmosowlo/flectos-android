package com.flectos

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.flectos.data.calls.CallCoordinator
import com.flectos.data.remote.HttpsSafeRedirectInterceptor
import com.flectos.data.remote.PublicIpDns
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class FlectosApp : Application(), SingletonImageLoader.Factory {

    /**
     * Suoneria, notifiche e servizio delle chiamate. Iniettato qui e non in un
     * ViewModel perché una chiamata deve squillare anche con l'app chiusa: è
     * anche ciò che fa esistere CallManager fin dall'avvio del processo, e
     * quindi la sottoscrizione ai segnali NIP-AC.
     */
    @Inject lateinit var callCoordinator: CallCoordinator
    @Inject lateinit var wsClient: com.flectos.data.remote.NostrWebSocketClient

    override fun onCreate() {
        // PRIMA di super.onCreate(): l'inizializzazione di Hilt può essa stessa
        // crashare, e in quel caso vogliamo comunque lo stack trace.
        CrashLog.install(this)
        com.flectos.data.push.PushSettings.migrateIfNeeded(this)
        super.onCreate()
        // Dopo super: l'iniezione dei campi avviene lì dentro.
        wsClient.attachLogStore(com.flectos.data.remote.RelayLogStore(this))
        callCoordinator.start()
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
    private val coilHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .dns(PublicIpDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(HttpsSafeRedirectInterceptor(maxRedirects = 3))
            .build()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory({ coilHttpClient })) }
            .build()
}
