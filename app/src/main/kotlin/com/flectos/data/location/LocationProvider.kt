package com.flectos.data.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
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

    private fun hasFinePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasCoarsePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasPermission(context: Context): Boolean =
        hasFinePermission(context) || hasCoarsePermission(context)

    /** Lettura singola della posizione. Null se permesso assente o nessun fix disponibile. */
    suspend fun getCurrent(context: Context): Location? {
        val hasFine = hasFinePermission(context)
        val hasCoarse = hasCoarsePermission(context)
        if (!hasFine && !hasCoarse) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val provider = when {
            hasFine && LocationManagerCompat.hasProvider(lm, LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            LocationManagerCompat.hasProvider(lm, LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                LocationManagerCompat.hasProvider(lm, LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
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
