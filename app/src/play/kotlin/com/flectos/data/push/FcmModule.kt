package com.flectos.data.push

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.firebase.messaging.FirebaseMessaging
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Singleton
import kotlin.coroutines.resume

@Module
@InstallIn(SingletonComponent::class)
object FcmModule {
    @Provides @Singleton
    fun fcmTokenSource(@ApplicationContext context: Context): FcmTokenSource = FirebaseTokenSource(context)
}

/**
 * Il token si genera solo quando serve (auto-init spento nel manifest): chi non
 * sceglie "Google" non viene mai registrato presso Firebase.
 */
// getToken/deleteToken sono deprecati da firebase-messaging 26 a favore di
// register()/unregister(), che pero' consegnano il token solo in
// FlectosFirebaseService.onRegistered: cambia il flusso, va provato sul
// telefono prima di passare. Fino ad allora restano, e funzionano.
@Suppress("DEPRECATION")
private class FirebaseTokenSource(private val context: Context) : FcmTokenSource {
    override val available: Boolean
        get() = GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    override suspend fun token(): String? = suspendCancellableCoroutine { cont ->
        // Acceso solo ora, e ricordato da Firebase: cosi' i rinnovi del token
        // (onNewToken) continuano ad arrivare anche dopo un riavvio.
        FirebaseMessaging.getInstance().isAutoInitEnabled = true
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            cont.resume(if (task.isSuccessful) task.result else null)
        }
    }

    override suspend fun delete() {
        FirebaseMessaging.getInstance().isAutoInitEnabled = false
        suspendCancellableCoroutine { cont ->
            FirebaseMessaging.getInstance().deleteToken().addOnCompleteListener { cont.resume(Unit) }
        }
    }
}
