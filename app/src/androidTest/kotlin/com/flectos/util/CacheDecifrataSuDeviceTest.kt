package com.flectos.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FL-73 (audit 2026-09-21): la cache decifrata sul filesystem VERO dell'app.
 *
 * FL-39 ha aggiunto `svuotaCacheDecifrata`, chiamata al blocco dell'app: i media
 * E2EE vengono decifrati in una cartella di cache per poter essere mostrati, e
 * quel file su disco è in chiaro. Fra il blocco e il logout — che può non arrivare
 * mai — su un telefono sbloccato restavano leggibili.
 *
 * Il test in JVM copre già la logica; qui si prova quello che in JVM non è
 * verificabile: che le cartelle siano davvero quelle della cache dell'app
 * installata, create e cancellate con i permessi reali, e che il resto della
 * cache NON venga toccato.
 *
 * La seconda metà è importante quanto la prima: `svuotaCacheDecifrata` non deve
 * diventare "cancella tutta la cache". Un file di registrazione in corso
 * (`voice_*.tmp`) è un file dell'UTENTE, non un contenuto decifrato di terzi, e
 * cancellarlo mentre si registra romperebbe la registrazione (è la scelta
 * dichiarata in `CacheDecifrata.kt`).
 *
 * Nota: i nomi dei test hanno gli underscore al posto degli spazi perché queste
 * classi vengono messe in un APK di test con `minSdk 26` (DEX 038), e D8 rifiuta
 * gli spazi nei nomi dei metodi prima della DEX 040. Vale per tutti i test
 * strumentati: il commento esteso è in `SqlcipherAtRestTest`.
 */
@RunWith(AndroidJUnit4::class)
class CacheDecifrataSuDeviceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val cache: File get() = context.cacheDir

    /** Un file con del contenuto, dentro `cache/<cartella>/`. */
    private fun crea(cartella: String, nome: String) {
        val dir = File(cache, cartella)
        assertTrue(dir.exists() || dir.mkdirs())
        File(dir, nome).writeText("contenuto in chiaro")
    }

    @Before
    fun prepara() {
        File(cache, "enc_media").deleteRecursively()
        File(cache, "drive_preview").deleteRecursively()
        File(cache, "voice_test.tmp").delete()
        File(cache, "altra_cartella").deleteRecursively()
    }

    @After
    fun pulisci() {
        File(cache, "enc_media").deleteRecursively()
        File(cache, "drive_preview").deleteRecursively()
        File(cache, "voice_test.tmp").delete()
        File(cache, "altra_cartella").deleteRecursively()
    }

    @Test
    fun `la_lista_delle_cartelle_decifrate_e_quella_dichiarata`() {
        assertEquals(
            "la lista delle cartelle di contenuti decifrati è cambiata: ogni cartella nuova " +
                "va aggiunta qui E svuotata al blocco (è il difetto di forma di drive_preview)",
            listOf("enc_media", "drive_preview"),
            cacheDecifrate(),
        )
    }

    @Test
    fun `svuota_le_copie_decifrate_e_lascia_il_resto`() {
        crea("enc_media", "foto.bin")
        crea("drive_preview", "documento.bin")
        // Il residuo dichiarato: NON è un contenuto decifrato di terzi.
        File(cache, "voice_test.tmp").writeText("registrazione in corso")
        // Una cartella qualsiasi della cache, che non c'entra nulla.
        crea("altra_cartella", "altro.txt")

        val rimosse = svuotaCacheDecifrata(context)

        assertEquals("il numero di cartelle svuotate non è quello atteso", 2, rimosse)
        assertFalse("enc_media è ancora lì", File(cache, "enc_media").exists())
        assertFalse("drive_preview è ancora lì", File(cache, "drive_preview").exists())
        assertTrue(
            "la registrazione in corso è stata cancellata: è un file dell'utente, non una " +
                "copia decifrata di terzi",
            File(cache, "voice_test.tmp").exists(),
        )
        assertTrue(
            "la cache è stata svuotata oltre le due cartelle dichiarate",
            File(cache, "altra_cartella/altro.txt").exists(),
        )
    }

    @Test
    fun `chiamarla_senza_niente_da_svuotare_non_e_un_errore`() {
        // Al blocco si chiama sempre, anche al primo avvio dopo un logout: se
        // lanciasse, il blocco dell'app diventerebbe un crash.
        assertEquals(0, svuotaCacheDecifrata(context))
    }
}
