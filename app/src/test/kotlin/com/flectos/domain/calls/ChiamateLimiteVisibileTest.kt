package com.flectos.domain.calls

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-36 — «nascondi il mio indirizzo» non deve essere una promessa che non
 * possiamo mantenere.
 *
 * L'audit leggeva `CallSession.kt:774` e concludeva che l'opzione, senza un
 * entitlement TURN, non fa niente. La conclusione non regge, e la prova sta nel
 * pin: quella riga, al pin `8003cde`, è già
 *
 *     val forzato = deps.forceRelay() && risolta.hasRelay
 *
 * cioè il relay si forza **solo se esiste davvero un relay** (con
 * `iceTransportsType = RELAY` e nessun server ICE non genera candidate e la
 * chiamata non squilla), e la UI disabilita le due opzioni mostrando «Richiede
 * il piano Chiamate, oppure un tuo server TURN».
 *
 * Questo file non accompagna un fix: accompagna una **premessa corretta**, e
 * serve a un'altra cosa — a impedire che la protezione sparisca senza che
 * nessuno se ne accorga. È il guardiano di una proprietà sintattica, quindi si
 * legge il sorgente (stesso schema di `CacheDecifrataGuardiaTest`).
 *
 * Il gemello web ha lo stesso presidio (`useRelayAvailability` + `PostureBanner`
 * in `flectos-web-0.1.0.e`) e non è verificato da qui perché è un altro
 * repository: il guardiano del web sta nella sua suite.
 */
class ChiamateLimiteVisibileTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists() && dir.parentFile != null) dir = dir.parentFile
        return dir
    }

    private fun leggi(rel: String) = File(repoRoot(), rel).readText()

    private val callSession = "app/src/main/kotlin/com/flectos/domain/calls/CallSession.kt"
    private val settingsScreen = "app/src/main/kotlin/com/flectos/ui/settings/SettingsScreen.kt"

    @Test
    fun `il relay si forza solo se un relay esiste davvero`() {
        val sorgente = leggi(callSession)
        assertTrue(
            "CallSession non lega piu' la forzatura del relay all'esistenza di un relay " +
                "(deps.forceRelay() && risolta.hasRelay): senza quel legame la chiamata non parte",
            sorgente.contains("val forzato = deps.forceRelay() && risolta.hasRelay"),
        )
        // E la decisione legata e' quella che entra nella configurazione WebRTC:
        // OGNI assegnazione di `iceTransportsType` che puo' finire in RELAY deve
        // passare da `relayForced`. Se qualcuno la facesse dipendere da
        // `deps.forceRelay()` nudo, la riga sopra resterebbe verde e il
        // comportamento no: si forzerebbe il relay anche senza relay, e la
        // chiamata non partirebbe.
        val assegnazioni = Regex("""iceTransportsType\s*=\s*[\s\S]{0,90}""")
            .findAll(sorgente).map { it.value }.toList()
        assertTrue("nessuna assegnazione di iceTransportsType trovata", assegnazioni.size >= 2)
        for (a in assegnazioni) {
            if (!a.contains("RELAY")) continue
            assertTrue("un iceTransportsType = RELAY non passa da relayForced: $a", a.contains("relayForced"))
            assertTrue(
                "iceTransportsType deciso dalla preferenza nuda invece che dalla decisione legata: $a",
                !a.contains("deps.forceRelay()"),
            )
        }
        assertTrue(
            "relayForced non deriva da forzato",
            sorgente.contains("relayForced = forzato"),
        )
    }

    @Test
    fun `la UI disabilita le opzioni quando un relay non c'e' e dice perche'`() {
        val sorgente = leggi(settingsScreen)
        assertTrue(
            "SettingsScreen non calcola piu' lo stato degradato (senzaRelay)",
            sorgente.contains("val senzaRelay = relayDisponibile == false"),
        )
        assertTrue(
            "le opzioni 'nascondi il mio indirizzo' non sono piu' disabilitate senza relay",
            Regex("""enabled = [^\n]*&& !senzaRelay""").findAll(sorgente).count() >= 2,
        )
        assertTrue(
            "senza relay la schermata non dice perche' l'opzione non e' disponibile",
            sorgente.contains("R.string.settings_calls_turn_required"),
        )
        // Lo stato deve essere CHIESTO, o `relayDisponibile` resta null e la UI
        // mostra le opzioni attive: una promessa che non manteniamo.
        assertTrue(
            "la disponibilita' del relay non viene mai interrogata",
            leggi("app/src/main/kotlin/com/flectos/ui/settings/SettingsViewModel.kt")
                .contains("refreshRelayAvailability"),
        )
    }

    @Test
    fun `il motivo mostrato all'utente nomina il piano, non solo il guasto`() {
        // «Non disponibile» e' un guasto; «richiede il piano Chiamate» e' la
        // verita' che serve a chi legge: l'opzione non e' rotta, e' dietro un
        // entitlement.
        for (lingua in listOf("values", "values-it")) {
            val xml = leggi("app/src/main/res/$lingua/strings.xml")
            val m = Regex("""<string name="settings_calls_turn_required">([^<]*)</string>""").find(xml)
            assertTrue("manca settings_calls_turn_required in $lingua", m != null)
            val testo = m!!.groupValues[1].lowercase()
            assertTrue(
                "il messaggio in $lingua non nomina il piano o il server TURN: «$testo»",
                (testo.contains("piano") || testo.contains("plan") || testo.contains("subscri")) &&
                    testo.contains("turn"),
            )
        }
    }
}
