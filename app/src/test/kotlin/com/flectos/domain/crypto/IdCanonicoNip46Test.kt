package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FL-78 (audit 2026-09-21): l'id dell'evento da far firmare via NIP-46 era
 * calcolato con `gson.toJson(listOf(0, pubkey, createdAt, kind, tags, content))`.
 * Gson applica le SUE regole (HTML-escaping, formato dei numeri, ordine dei campi
 * dell'oggetto) invece di quelle di NIP-01: su un content con caratteri da
 * escapare l'id calcolato non è quello dei relay, la firma vale solo per noi, e il
 * relay risponde "invalid: event id does not match".
 *
 * Ora quel percorso usa `NostrEventVerifier.computeId`, la stessa funzione con cui
 * VERIFICHIAMO gli eventi in ingresso (testata contro i vettori d'oro di
 * nostr-tools). Questo test tiene insieme le due parti della proprietà: il codice
 * che calcola, e il fatto che l'id di un content "difficile" resti quello canonico.
 */
class IdCanonicoNip46Test {

    private val sorgente: String by lazy {
        listOf(
            File("app/src/main/kotlin/com/flectos/domain/crypto/Nip46SignerManager.kt"),
            File("src/main/kotlin/com/flectos/domain/crypto/Nip46SignerManager.kt"),
        ).firstOrNull { it.isFile }
            ?.readText()
            ?: error("Nip46SignerManager.kt non trovato dalla directory di lavoro")
    }

    @Test
    fun `il percorso NIP-46 calcola l id con il serializzatore canonico`() {
        assertTrue(
            "il calcolo dell'id non passa da NostrEventVerifier.computeId",
            sorgente.contains("NostrEventVerifier.computeId(event)"),
        )
    }

    @Test
    fun `non calcola piu l id con Gson`() {
        assertFalse(
            "l'id è di nuovo calcolato con Gson: divergerebbe dai relay",
            sorgente.contains("gson.toJson(elements)"),
        )
    }

    @Test
    fun `un content con caratteri da escapare resta NOn escaped nella serializzazione canonica`() {
        // È il caso che Gson sbagliava: `=` (padding base64), `<`, `&`, `'`.
        // NIP-01 vuole il JSON con gli escape minimi: questi caratteri restano
        // letterali, e l'id che ne deriva è quello che ricalcolano i relay.
        val content = "aGVsbG8=+<&>'\"\\"
        val event = NostrEvent(
            id = "",
            pubkey = "a".repeat(64),
            createdAt = 1_700_000_000,
            kind = 13,
            tags = listOf(listOf("p", "b".repeat(64))),
            content = content,
            sig = "",
        )
        val serializzato = NostrEventVerifier.serialize(event)
        assertTrue("il padding base64 è stato escapato", serializzato.contains("aGVsbG8=+"))
        assertTrue("i caratteri < & sono stati escapati", serializzato.contains("<&>"))
        assertFalse("compare un escape HTML", serializzato.contains("\\u003"))
        assertEquals(64, NostrEventVerifier.computeId(event).length)
    }
}
