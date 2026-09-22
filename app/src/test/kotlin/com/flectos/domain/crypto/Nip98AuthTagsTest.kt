package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom

/**
 * FL-24: gli endpoint HTTP firmati (`/api/nip05/names`, `/api/entitlement/status`,
 * `/api/blossom/usage`, …) bruciano l'`event.id` dell'evento NIP-98 (kind:27235) e
 * rifiutano il riuso con 401 `AUTH_REPLAY`.
 *
 * L'evento veniva costruito con `created_at = System.currentTimeMillis() / 1000` —
 * granularità di UN SECONDO — e con i soli tag `u`/`method`/`payload`. Due
 * richieste identiche partite nello stesso secondo (doppio clic su "Revoca",
 * polling che si sovrappone) producevano un evento byte per byte identico, quindi
 * con lo STESSO id: la seconda veniva rifiutata come replay, e l'utente vedeva un
 * errore su un'operazione già andata a buon fine.
 *
 * La correzione è il tag `nonce` con 16 byte casuali: NIP-98 obbliga solo `u` e
 * `method` e non vieta tag aggiuntivi (il `payload` è già un tag FLECTOS in più),
 * l'`id` dell'evento copre TUTTI i tag, e il server ignora i tag che non conosce.
 *
 * I test qui sotto tengono separate due cose: le TRE proprietà che il server
 * verifica (che non devono cambiare) e l'UNICA proprietà nuova che serve al fix —
 * due richieste nello stesso secondo hanno id diversi. L'ultimo test documenta il
 * meccanismo dell'attacco e resta verde anche dopo il fix, perché è la ragione
 * per cui il nonce esiste.
 *
 * Test PURO JVM: nessuna API Android, nessun Robolectric.
 */
class Nip98AuthTagsTest {

    private val url = "https://flectos.com/api/entitlement/status"
    private val method = "GET"
    private val payloadHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private val pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"

    // Lo stesso secondo per tutti gli eventi del test: è la condizione del difetto.
    private val stessoSecondo = 1_767_000_000L

    private fun tag(tags: List<List<String>>, nome: String): String? =
        tags.firstOrNull { it.firstOrNull() == nome }?.getOrNull(1)

    /**
     * L'evento come lo costruisce la produzione in `Nip17.createNip98AuthEventAny`:
     * `id` e `sig` vuoti in ingresso, kind:27235, content vuoto. L'id è quello
     * canonico NIP-01 di `NostrEventVerifier.computeId` — la STESSA funzione che
     * usa la produzione (`Nip17.computeEventId` e `Nip17.eventIdOf` delegano lì),
     * non una reimplementazione che potrebbe divergere.
     */
    private fun evento(tags: List<List<String>>): NostrEvent {
        val vuoto = NostrEvent(
            id = "",
            pubkey = pubkey,
            createdAt = stessoSecondo,
            kind = 27235,
            tags = tags,
            content = "",
            sig = "",
        )
        return vuoto.copy(id = NostrEventVerifier.computeId(vuoto))
    }

    /** Un `SecureRandom` che riempie i byte con un valore noto: rende l'hex verificabile. */
    private fun rngFinto(byte: Byte): SecureRandom = object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            bytes.fill(byte)
        }
    }

    // ── L'invariante che il fix introduce ─────────────────────────────────────

    @Test
    fun `due richieste identiche nello stesso secondo con nonce diversi hanno id diversi`() {
        val primo = evento(nip98AuthTags(url, method, payloadHash, nonceNip98()))
        val secondo = evento(nip98AuthTags(url, method, payloadHash, nonceNip98()))

        // È la condizione esatta del difetto: stesso url, stesso metodo, stesso
        // payload, stesso created_at. L'unica differenza è il nonce.
        assertEquals(primo.createdAt, secondo.createdAt)
        assertEquals(primo.kind, 27235)
        // Prima l'id: è l'invariante vera, ed è il primo confronto che salta
        // quando due richieste nello stesso secondo collidono.
        assertNotEquals(
            "due richieste identiche nello stesso secondo condividono l'id: il server le legge come replay",
            primo.id,
            secondo.id,
        )
        assertNotEquals(primo.tags, secondo.tags)
    }

    @Test
    fun `il nonce e' l'unica differenza tra i tag di due richieste identiche`() {
        val primo = nip98AuthTags(url, method, payloadHash, nonceNip98())
        val secondo = nip98AuthTags(url, method, payloadHash, nonceNip98())

        // I tre tag verificati dal server sono identici: il fix non li tocca.
        assertEquals(primo.take(3), secondo.take(3))
        assertEquals(3, primo.size - 1)
        assertEquals("nonce", primo.drop(3).single().first())
        assertNotEquals(primo.drop(3), secondo.drop(3))
    }

    // ── I tag che il server verifica non devono cambiare ──────────────────────

    @Test
    fun `i tag u method e payload restano nell'ordine e con lo stesso valore`() {
        val tags = nip98AuthTags(url, method, payloadHash, nonceNip98())

        assertEquals(4, tags.size)
        assertEquals(listOf("u", url), tags[0])
        assertEquals(listOf("method", method), tags[1])
        assertEquals(listOf("payload", payloadHash), tags[2])
    }

    @Test
    fun `c'e' esattamente un tag nonce di 32 esadecimali minuscoli`() {
        val tags = nip98AuthTags(url, method, payloadHash, nonceNip98())
        val nonce = tags.filter { it.firstOrNull() == "nonce" }

        assertEquals("il tag nonce deve essere esattamente uno", 1, nonce.size)
        assertEquals(2, nonce.single().size)
        val valore = nonce.single()[1]
        assertEquals(32, valore.length)
        assertTrue("nonce non esadecimale minuscolo: $valore", Regex("^[0-9a-f]{32}$").matches(valore))
    }

    // ── Il generatore del nonce ───────────────────────────────────────────────

    @Test
    fun `duecento nonce consecutivi sono tutti diversi`() {
        val visti = HashSet<String>(400)
        repeat(200) { giro ->
            assertTrue("nonce ripetuto al giro $giro", visti.add(nonceNip98()))
        }
        assertEquals(200, visti.size)
    }

    @Test
    fun `il nonce sono 16 byte resi in esadecimale minuscolo`() {
        // Il valore dipende solo dai byte del generatore: con un RNG noto l'hex
        // è predicibile, e si vede che sono 16 byte e che le lettere sono
        // minuscole (0xAB → "ab", mai "AB").
        // 16 byte → 32 caratteri esadecimali, due per byte.
        assertEquals("00".repeat(16), nonceNip98(rngFinto(0x00)))
        assertEquals("ab".repeat(16), nonceNip98(rngFinto(0xAB.toByte())))
        assertEquals("ff".repeat(16), nonceNip98(rngFinto(0xFF.toByte())))
    }

    // ── Documentazione del meccanismo (verde anche dopo il fix) ───────────────

    @Test
    fun `senza nonce due liste di tag identiche producono lo stesso id`() {
        // I tre tag che l'app costruiva PRIMA del fix. Nessun nonce: due richieste
        // nello stesso secondo serializzano lo stesso array NIP-01, quindi lo
        // stesso SHA-256, quindi lo stesso id. Non è un'eventualità rara: è
        // aritmetica, e il server che brucia gli id la trasforma in un errore.
        val prima = listOf(listOf("u", url), listOf("method", method), listOf("payload", payloadHash))
        val dopo = listOf(listOf("u", url), listOf("method", method), listOf("payload", payloadHash))

        assertEquals(prima, dopo)
        assertEquals(NostrEventVerifier.computeId(evento(prima)), NostrEventVerifier.computeId(evento(dopo)))
        // E con il nonce in coda smettono di collidere: è tutto il fix.
        assertNotEquals(
            evento(nip98AuthTags(url, method, payloadHash, nonceNip98())).id,
            evento(nip98AuthTags(url, method, payloadHash, nonceNip98())).id,
        )
    }

    // ── La produzione usa davvero la funzione pura ────────────────────────────

    @Test
    fun `Nip17 costruisce i tag con nip98AuthTags e un nonce fresco`() {
        val sorgente = listOf(
            File("app/src/main/kotlin/com/flectos/domain/crypto/Nip17.kt"),
            File("src/main/kotlin/com/flectos/domain/crypto/Nip17.kt"),
        ).firstOrNull { it.isFile }
            ?.readText()
            ?: error("Nip17.kt non trovato dalla directory di lavoro")

        assertTrue(
            "createNip98AuthEventAny non delega i tag alla funzione pura",
            sorgente.contains("nip98AuthTags(url, method, payloadHash, nonceNip98())"),
        )
        assertFalse(
            "i tre tag di NIP-98 sono di nuovo costruiti a mano in Nip17: il nonce sparirebbe",
            sorgente.contains("""listOf(listOf("u", url), listOf("method", method), listOf("payload", payloadHash))"""),
        )
    }
}
