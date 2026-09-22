package com.flectos.util

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        copiaSegretoNegliAppunti(context, "nostrconnect", "nostrconnect://abc?secret=xyz", CoroutineScope(Dispatchers.Main))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("nostrconnect://abc?secret=xyz", testoAppunti())
        assertEquals("nostrconnect", clipboard.primaryClipDescription?.label?.toString())
    }

    @Test
    fun `il clip e marcato SENSITIVE su Android 13 e oltre`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio", CoroutineScope(Dispatchers.Main))
        shadowOf(Looper.getMainLooper()).idle()

        val extras = clipboard.primaryClipDescription?.extras
        assertTrue(
            "manca EXTRA_IS_SENSITIVE: il segreto sarebbe visibile in anteprima",
            extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
    }

    @Test
    fun `dopo la finestra la clipboard viene svuotata`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio", CoroutineScope(Dispatchers.Main))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nsec1esempio", testoAppunti())

        // Il timer di cancellazione è un `delay`, quindi un messaggio schedulato sul
        // main looper: si avanza l'orologio di Robolectric oltre la finestra.
        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS + 1_000, TimeUnit.MILLISECONDS)

        assertEquals("", testoAppunti())
    }

    @Test
    fun `se nel frattempo l utente ha copiato altro, il timer NON cancella il suo contenuto`() {
        copiaSegretoNegliAppunti(context, "nsec", "nsec1esempio", CoroutineScope(Dispatchers.Main))
        shadowOf(Looper.getMainLooper()).idle()

        // L'utente copia qualcos'altro: cancellarlo sarebbe un danno, non una protezione.
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("appunti-utente", "testo mio"))
        shadowOf(Looper.getMainLooper()).idleFor(SEGRETO_APPUNTI_MS + 1_000, TimeUnit.MILLISECONDS)

        assertEquals("testo mio", testoAppunti())
    }
}
