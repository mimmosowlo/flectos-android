package com.flectos.util

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * FL-52 (audit 2026-09-21): il codice di pairing NIP-46 contiene il `secret` e
 * veniva copiato con un `ClipData.newPlainText` nudo, mentre dieci righe più sotto
 * la nsec aveva due protezioni. Qui si verifica che ORA le abbiano entrambe,
 * perché è la funzione condivisa a darle: se qualcuno tornasse a un
 * `newPlainText` diretto per un segreto nuovo, questi test non lo vedrebbero — ma
 * il commento della funzione sì, ed è il posto in cui la prossima aggiunta guarda.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardSegretoTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val clipboard: ClipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun testoAppunti(): String? =
        clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    @Test
    fun `il segreto finisce negli appunti con la sua etichetta`() {
        copiaSegretoNegliAppunti(context, "nostrconnect", "nostrconnect://abc?secret=xyz")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("nostrconnect://abc?secret=xyz", testoAppunti())
        assertEquals("nostrconnect", clipboard.primaryClipDescription?.label?.toString())
    }

    @Test
    fun `il clip e marcato SENSITIVE su Android 13 e oltre`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio")
        shadowOf(Looper.getMainLooper()).idle()

        val extras = clipboard.primaryClipDescription?.extras
        assertTrue(
            "manca EXTRA_IS_SENSITIVE: il segreto sarebbe visibile in anteprima",
            extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
    }

    /**
     * FL-83: la marca "sensibile" deve esserci anche SOTTO Android 13.
     *
     * `android.content.extra.IS_SENSITIVE` esiste nel framework da API 33, ma e'
     * solo un extra dentro un `PersistableBundle`: la chiave e' una stringa, e un
     * consumatore che la conosce la vede anche su API 26-32. Prima del fix l'intero
     * blocco stava dentro `if (SDK_INT >= TIRAMISU)`, quindi su API 30 il clip
     * usciva NUDO. Qui si fissa API 30, cioe' esattamente il caso che il
     * version-gate sbagliava, e si legge la chiave come stringa letterale (la
     * costante del framework non esiste a compile-time sotto 33).
     */
    @Test
    @Config(sdk = [30])
    fun `il clip e marcato SENSITIVE anche sotto Android 13`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio")
        shadowOf(Looper.getMainLooper()).idle()

        val extras = clipboard.primaryClipDescription?.extras
        assertTrue(
            "manca l'extra sensibile su API 30: il clip resta nudo e la sola " +
                "protezione e' lo svuotamento a 30 secondi",
            extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true,
        )
    }

    @Test
    fun `dopo la finestra la clipboard viene svuotata`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nsec1esempio", testoAppunti())

        // Il timer di cancellazione è un `delay`, quindi un messaggio schedulato sul
        // main looper: si avanza l'orologio di Robolectric oltre la finestra.
        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS + 1_000, TimeUnit.MILLISECONDS)

        assertTrue(testoAppunti().isNullOrEmpty())
    }

    @Test
    @Config(sdk = [27])
    fun `sotto API 28 svuota la clipboard con clip vuoto`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1vecchio")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nsec1vecchio", testoAppunti())

        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS + 1_000, TimeUnit.MILLISECONDS)
        assertEquals("", testoAppunti())
    }

    @Test
    fun `una seconda copia ravvicinata cancella il timer precedente`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1primo")
        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS - 5_000, TimeUnit.MILLISECONDS)
        copiaSegretoNegliAppunti(context, "nsec", "nsec1secondo")
        shadowOf(Looper.getMainLooper()).idleFor(10_000, TimeUnit.MILLISECONDS)
        assertEquals("nsec1secondo", testoAppunti())

        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS, TimeUnit.MILLISECONDS)
        assertTrue(testoAppunti().isNullOrEmpty())
    }

    @Test
    fun `il timer sopravvive alla schermata che ha copiato il segreto`() {
        // FL-45: prima il timer girava sullo scope del composable, quindi uscire
        // dalla schermata lo cancellava e il segreto restava negli appunti per
        // sempre. Qui non c'è nessuno scope del chiamante da cancellare: il job
        // appartiene alla funzione, quindi la cancellazione avviene comunque.
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nsec1esempio", testoAppunti())

        // "La schermata sparisce": nessun riferimento al chiamante esiste più.
        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS + 1_000, TimeUnit.MILLISECONDS)
        assertTrue(testoAppunti().isNullOrEmpty())
    }

    @Test
    fun `se nel frattempo l utente ha copiato altro, il timer NON cancella il suo contenuto`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio")
        shadowOf(Looper.getMainLooper()).idle()

        // L'utente copia qualcos'altro: cancellarlo sarebbe un danno, non una protezione.
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("appunti-utente", "testo mio"))
        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS + 1_000, TimeUnit.MILLISECONDS)

        assertEquals("testo mio", testoAppunti())
    }
}
