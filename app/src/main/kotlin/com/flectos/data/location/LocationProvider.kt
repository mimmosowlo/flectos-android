package com.flectos.data.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Posizione one-shot via [LocationManager] AOSP — niente Google Play Services
 * (FusedLocationProvider), coerente con la scelta privacy-first dell'app. Nessun
 * tracking continuo: una singola lettura, richiesta solo quando l'utente tocca 📍.
 */
object LocationProvider {

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Lettura singola della posizione. Null se permesso assente o nessun fix disponibile. */
    suspend fun getCurrent(context: Context): Location? {
        if (!hasPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val provider = when {
            LocationManagerCompat.hasProvider(lm, LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            LocationManagerCompat.hasProvider(lm, LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            LocationManagerCompat.hasProvider(lm, LocationManager.PASSIVE_PROVIDER) -> LocationManager.PASSIVE_PROVIDER
            else -> return null
        }
        return suspendCancellableCoroutine { cont ->
            val cancel = CancellationSignal()
            cont.invokeOnCancellation { cancel.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(
                    lm,
                    provider,
                    cancel,
                    ContextCompat.getMainExecutor(context),
                ) { loc -> cont.resume(loc) }
            } catch (_: SecurityException) {
                cont.resume(null)
            }
        }
    }
}
