package com.flectos.data.calls

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/**
 * I due lock che tengono viva una chiamata a schermo spento.
 *
 * Gira sotto Robolectric perché il valore di questa classe è quasi tutto nelle
 * chiamate al sistema: un test puro non direbbe niente. Quello che si verifica è
 * l'invariante che conta — si prendono, e si LASCIANO. Un wake lock dimenticato
 * non si nota (nessuna spia dice "CPU sveglia") e consuma la batteria di chi lo
 * lascia in giro, ed è il difetto classico di questa API.
 *
 * Ciò che Robolectric NON può dire: con quale livello il lock è stato chiesto
 * (`PARTIAL` e non `SCREEN_*`, vedi il commento in CallDeviceLocks). Il livello è
 * una costante nel codice, e un test che la rileggesse non proverebbe niente.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallDeviceLocksTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun locks() = CallDeviceLocks(context)

    private fun wakeLock() = ShadowPowerManager.getLatestWakeLock()

    private fun wifiLockAttivi() = shadowOf(context.getSystemService(WifiManager::class.java)).activeLockCount

    @Test
    fun `prende il lock della CPU e quello del wifi`() {
        val l = locks()
        assertFalse(l.attivo)
        l.acquire()
        assertTrue(l.attivo)
        assertTrue(wakeLock().isHeld)
        assertEquals(1, wifiLockAttivi())
    }

    @Test
    fun `rilascia tutto`() {
        val l = locks()
        l.acquire()
        l.release()
        assertFalse(l.attivo)
        assertFalse(wakeLock().isHeld)
        assertEquals(0, wifiLockAttivi())
    }

    @Test
    fun `due chiamate consecutive non prendono due lock`() {
        // La seconda chiamata riusa il servizio dello stesso processo: senza
        // idempotenza si accumulerebbero lock che nessuno rilascia.
        val l = locks()
        l.acquire()
        l.acquire()
        assertEquals(1, wifiLockAttivi())
        l.release()
        assertFalse(l.attivo)
        assertEquals(0, wifiLockAttivi())
    }

    @Test
    fun `rilasciare senza aver preso non rompe niente`() {
        // Succede davvero: `onDestroy` del servizio arriva anche quando il
        // foreground è stato rifiutato e i lock non sono mai stati presi.
        val l = locks()
        l.release()
        l.release()
        assertFalse(l.attivo)
        assertEquals(0, wifiLockAttivi())
    }

    @Test
    fun `i lock non sono contati per riferimento`() {
        // Con il conteggio attivo, un `release()` in più di un `acquire()`
        // lascerebbe la CPU sveglia fino al riavvio del telefono. Con il
        // conteggio spento il primo rilascio libera, che è ciò che si vuole per
        // una risorsa legata alla vita di una chiamata.
        val l = locks()
        l.acquire()
        val lock = shadowOf(wakeLock())
        assertFalse(lock.isReferenceCounted)
        assertTrue(lock.tag.isNotBlank())
        l.release()
    }

    @Test
    fun `il modo del wifi lock segue la versione di Android`() {
        // `WIFI_MODE_FULL_LOW_LATENCY` esiste da Android 10: chiederlo su un
        // sistema più vecchio lancerebbe, e una chiamata non deve cadere per una
        // costante.
        @Suppress("DEPRECATION")
        val vecchio = WifiManager.WIFI_MODE_FULL_HIGH_PERF
        assertEquals(vecchio, CallDeviceLocks.modoWifiLock(Build.VERSION_CODES.P))
        assertEquals(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, CallDeviceLocks.modoWifiLock(Build.VERSION_CODES.Q))
        assertEquals(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            CallDeviceLocks.modoWifiLock(Build.VERSION_CODES.UPSIDE_DOWN_CAKE),
        )
    }

    @Test
    fun `prossimita si attiva e viene rilasciata anche da release`() {
        val l = locks()
        assertFalse(l.prossimitaAttiva)
        l.setProximityEnabled(true)
        // Robolectric può segnalare isWakeLockLevelSupported=true o false a seconda dell'SDK;
        // in entrambi i casi il rilascio non deve mai lanciare e deve tornare a false.
        l.release()
        assertFalse(l.prossimitaAttiva)
    }
}
