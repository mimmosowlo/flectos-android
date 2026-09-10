package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-71 — i permessi dei signer esterni erano incompleti e divergenti.
 *
 * Erano due elenchi scritti a mano in due file (NIP-46 e NIP-55/Amber), diversi
 * fra loro e dal client web. Ogni kind mancante e' una funzione che, per chi
 * firma da fuori, semplicemente non va: non c'e' un errore di permesso, c'e'
 * una firma rifiutata a meta' di un'operazione.
 *
 * Ora la lista e' una sola. Questi test la tengono onesta.
 */
class SignerPermissionsTest {

    @Test
    fun copreLeChiamate() {
        // Il buco piu' grosso del lato bunker: senza questi sei kind non parte
        // ne' arriva una sola chiamata, perche' OGNI segnale e' firmato con la
        // chiave dell'utente.
        for (k in 25050..25055) {
            assertTrue("kind chiamata $k non dichiarato", SignerPermissions.KINDS.contains(k))
        }
    }

    @Test
    fun copreLeFunzioniCheFirmanoConLaChiaveDellUtente() {
        val attesi = listOf(
            0,      // profilo
            13,     // seal
            1060,   // gruppo Tipo B
            10000,  // blocchi
            10050,  // relay list DM
            22242,  // AUTH relay
            24242,  // upload Blossom
            27235,  // HTTP auth
            30000,  // rubrica
            30078,  // puntatori NIP-78
            39100, 39101, // gruppi
        )
        for (k in attesi) {
            assertTrue("kind $k non dichiarato", SignerPermissions.KINDS.contains(k))
        }
    }

    @Test
    fun nonChiedeCioCheFirmaUnaChiaveEffimera() {
        // 1059 gift wrap e 21059 involucro delle chiamate: firmati con una
        // chiave monouso generata al momento. Chiederne il permesso vorrebbe
        // dire chiedere piu' del necessario, in una modale che l'utente legge.
        assertFalse(SignerPermissions.KINDS.contains(1059))
        assertFalse(SignerPermissions.KINDS.contains(21059))
    }

    @Test
    fun nonChiedeIRumorCheNonSonoFirmati() {
        // 14 testo, 15 file, 7 reazione, 5 cancellazione: vivono dentro il seal.
        for (k in listOf(14, 15, 7, 5)) {
            assertFalse("il rumor $k non e' firmato", SignerPermissions.KINDS.contains(k))
        }
    }

    @Test
    fun nessunDoppioneEOgniVoceHaUnaDescrizione() {
        assertEquals(SignerPermissions.KINDS.size, SignerPermissions.KINDS.toSet().size)
        for ((k, d) in SignerPermissions.KIND_FIRMATI) {
            assertTrue("kind $k senza descrizione", d.length > 3)
        }
    }

    @Test
    fun laFormaNip46EquellaAttesa() {
        val p = SignerPermissions.NIP46
        assertTrue(p.contains("nip44_encrypt"))
        assertTrue(p.contains("nip44_decrypt"))
        // Nessuna delega in bianco: `sign_event` senza kind autorizzerebbe
        // QUALUNQUE evento, compresi quelli che spostano fondi o ruotano chiavi.
        assertFalse(p.contains("sign_event"))
        val forma = Regex("^(nip44_encrypt|nip44_decrypt|sign_event:\\d+)$")
        assertEquals(emptyList<String>(), p.filterNot { forma.matches(it) })
        assertEquals(SignerPermissions.KINDS.size + 2, p.size)
    }
}
