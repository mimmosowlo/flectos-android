package com.flectos

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-76 (audit 2026-09-21): il README prometteva più di quanto il meccanismo
 * mantenga.
 *
 * Diceva: «Messages are stored on-device with SQLCipher — your data stays
 * private **even if the device is compromised**». La prima metà è vera, la
 * seconda no: la chiave del database sta nel Keystore e non è legata a un prompt
 * di autenticazione (vedi FL-35), quindi chi esegue codice come l'app — o chi
 * usa l'app mentre è sbloccata — legge ciò che legge l'app. La cifratura at-rest
 * difende il FILE, non il processo.
 *
 * Il test è un guardiano EDITORIALE, non di comportamento: fissa due cose che
 * possono essere vere solo leggendo il testo — che non si torni a promettere
 * invulnerabilità, e che i limiti restino scritti. Non è pedanteria: una
 * promessa più larga del meccanismo è il modo in cui un utente smette di
 * proteggersi per conto suo.
 */
class ReadmeLimitiTest {

    private val readme: String = File(repoRoot(), "README.md").readText()

    /** La radice del repo: questo test vive in `app/src/test/kotlin/com/flectos/`. */
    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists() && dir.parentFile != null) dir = dir.parentFile
        return dir
    }

    /**
     * Le formule che promettono invulnerabilità. Sono vietate perché nessuna è
     * vera: la cifratura at-rest non protegge da un processo compromesso, e
     * "anche se il device è compromesso" è esattamente ciò che un lettore
     * capisce come "non devo fare niente".
     */
    private val promesseAssolute = listOf(
        "even if the device is compromised",
        "anche se il dispositivo è compromesso",
        "your data stays private even",
        "i tuoi dati restano privati anche",
    )

    @Test
    fun `il README non promette invulnerabilita`() {
        for (frase in promesseAssolute) {
            assertFalse(
                "il README torna a promettere più del meccanismo: «$frase»",
                readme.contains(frase, ignoreCase = true),
            )
        }
    }

    @Test
    fun `i limiti sono scritti, e non solo in una lingua`() {
        // Se qualcuno cancellasse la sezione per "semplificare", il README
        // tornerebbe a raccontare solo la parte comoda.
        assertTrue("manca la sezione dei limiti", readme.contains("What this does NOT protect"))
        for (tema in listOf("Metadata", "compromised", "cache", "Notification")) {
            assertTrue("il limite «$tema» non è più documentato", readme.contains(tema))
        }
        // Le stesse voci in italiano: il README è bilingue, e la versione
        // italiana non deve restare indietro su ciò che NON è protetto.
        for (tema in listOf("Metadati", "Dispositivo compromesso", "cache", "Anteprime")) {
            assertTrue("il limite «$tema» manca nella versione italiana", readme.contains(tema))
        }
    }

    @Test
    fun `la promessa sulla cifratura locale dice cosa protegge davvero`() {
        // La formulazione onesta: protegge il FILE a riposo, non l'app in
        // esecuzione. È la distinzione che il testo precedente cancellava.
        assertTrue(
            "manca la distinzione fra file a riposo e app in esecuzione",
            readme.contains("protects the FILE at rest") || readme.contains("protects the file at rest"),
        )
    }
}
