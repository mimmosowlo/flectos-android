package com.flectos.util

import android.app.Activity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * FL-75 (audit 2026-09-21): l'app non bloccava i tocchi provenienti da una finestra
 * estranea che la copre (tapjacking). Su API 26-30 il sistema non lo fa da sé, e il
 * bersaglio tipico è il pulsante che l'utente crede di premere per un'altra ragione.
 *
 * Due proprietà, perché una sola non basta:
 *  1. la funzione applica il flag alla decor view (qui, su un'Activity vera di
 *     Robolectric: `filterTouchesWhenObscured` è una proprietà della View e si
 *     legge);
 *  2. MainActivity la CHIAMA. Senza questa seconda, il flag esisterebbe in una
 *     funzione che nessuno invoca — che è il modo in cui questa protezione mancava.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TapjackingTest {

    @Test
    fun `la decor view filtra i tocchi da finestre oscurate`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        bloccaTocchiDaFinestreOscurate(activity.window)
        assertTrue(
            "filterTouchesWhenObscured non è attivo: i tocchi passano da un overlay",
            activity.window.decorView.filterTouchesWhenObscured,
        )
    }

    @Test
    fun `MainActivity la invoca`() {
        val sorgente = listOf(
            File("app/src/main/kotlin/com/flectos/MainActivity.kt"),
            File("src/main/kotlin/com/flectos/MainActivity.kt"),
        ).firstOrNull { it.isFile }
            ?.readText()
            ?: error("MainActivity.kt non trovato dalla directory di lavoro")
        assertTrue(
            "MainActivity non applica la protezione anti-tapjacking",
            sorgente.contains("bloccaTocchiDaFinestreOscurate(window)"),
        )
    }
}
