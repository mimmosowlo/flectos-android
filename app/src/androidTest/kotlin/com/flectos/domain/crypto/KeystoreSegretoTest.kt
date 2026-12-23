package com.flectos.domain.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FL-73 (audit 2026-09-21): l'AndroidKeyStore, che in JVM non esiste.
 *
 * Qui non si prova una funzione pura: si prova che il dispositivo custodisca una
 * chiave e che la usi. È il pezzo su cui poggia la cifratura a riposo
 * (`KeystoreSecretCrypto` protegge il segreto da cui deriva la passphrase del
 * database), e in JVM è tutto simulato: una chiave che in test è un array di byte
 * non dice niente su cosa succede su un telefono.
 *
 * Le quattro proprietà, e perché ognuna è load-bearing:
 *
 *  1. **funziona senza toccare l'utente.** La chiave NON è legata a un gesto
 *     biometrico (`setUserAuthenticationRequired` non c'è, di proposito): deve
 *     essere usabile all'avvio dell'app e dal `BootReceiver`, quando non c'è
 *     nessuno davanti allo schermo. Se qualcuno la legasse all'autenticazione —
 *     sembra un irrobustimento, sarebbe un blocco — questo test fallirebbe con
 *     `UserNotAuthenticatedException`. È esattamente il trade-off dichiarato
 *     nella pagina privacy (FL-35) e nel README (FL-76): qui diventa eseguibile;
 *  2. **la chiave vive nel Keystore**, con l'alias storico
 *     (`flectos_secret_key_v1`). L'alias non è un dettaglio: cambiarlo rende
 *     illeggibili i segreti già cifrati su ogni installazione esistente. Un test
 *     che lo fissa è l'unico posto dove quel nome è una promessa;
 *  3. **l'IV è nuovo a ogni cifratura.** Due cifrature dello stesso testo devono
 *     differire: con GCM un IV riusato è un guasto crittografico, non un
 *     dettaglio di formato;
 *  4. **un byte manomesso fa fallire la decifratura** (tag GCM): il ciphertext è
 *     autenticato, e il test lo dimostra su un blob vero invece di fidarsi della
 *     trasformazione scritta nel codice.
 *
 * Nota: i nomi dei test hanno gli underscore al posto degli spazi perché queste
 * classi vengono messe in un APK di test con `minSdk 26` (DEX 038), e D8 rifiuta
 * gli spazi nei nomi dei metodi prima della DEX 040. Vale per tutti i test
 * strumentati: il commento esteso è in `SqlcipherAtRestTest`.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreSegretoTest {

    // L'alias è privato in `KeystoreSecretCrypto` ed è giusto che lo resti: qui è
    // scritto a mano perché è un CONTRATTO col passato, non una costante da
    // leggere. Se il test lo importasse, un cambio dell'alias non farebbe fallire
    // niente — cioè proprio il caso da intercettare.
    private val alias = "flectos_secret_key_v1"

    private val crypto = KeystoreSecretCrypto()

    private fun nelKeystore(): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return ks.getKey(alias, null) as? SecretKey
    }

    @Test
    fun `cifra_e_decifra_senza_chiedere_niente_all_utente`() {
        val chiaro = "il segreto che apre il database".toByteArray()

        val blob = crypto.encrypt(chiaro)
        assertFalse(
            "il ciphertext contiene il testo in chiaro",
            String(blob, Charsets.ISO_8859_1).contains("il segreto"),
        )
        assertArrayEquals("il testo non torna", chiaro, crypto.decrypt(blob))

        // La chiave è nel Keystore, non in un file dell'app: è la differenza fra
        // un segreto che il dispositivo custodisce e uno che chiunque legge il
        // backup può leggere.
        val chiave = nelKeystore()
        assertTrue(
            "la chiave '$alias' non è nell'AndroidKeyStore: i segreti già cifrati su questa " +
                "installazione non sono più decifrabili, oppure la cifratura è finita altrove",
            chiave != null,
        )
        assertEquals("la chiave nel Keystore non è AES", "AES", chiave!!.algorithm)
        // E la stessa chiave riapre il blob: nessuna rotazione silenziosa.
        assertArrayEquals(chiaro, crypto.decrypt(blob))
    }

    @Test
    fun `due_cifrature_dello_stesso_testo_sono_diverse`() {
        val chiaro = ByteArray(64) { it.toByte() }
        val primo = crypto.encrypt(chiaro)
        val secondo = crypto.encrypt(chiaro)

        assertFalse(
            "due cifrature identiche: l'IV non è casuale, e con GCM un IV riusato " +
                "rivela lo XOR dei due testi",
            primo.contentEquals(secondo),
        )
        // Entrambe decifrano: la differenza non è un blob rotto.
        assertArrayEquals(chiaro, crypto.decrypt(primo))
        assertArrayEquals(chiaro, crypto.decrypt(secondo))
    }

    @Test
    fun `un_byte_manomesso_non_decifra`() {
        val blob = crypto.encrypt("messaggio autenticato".toByteArray())
        // L'ultimo byte è dentro il tag GCM: cambiarlo deve far fallire la
        // verifica, non produrre un plaintext diverso.
        val manomesso = blob.copyOf()
        manomesso[manomesso.size - 1] = (manomesso[manomesso.size - 1].toInt() xor 0x01).toByte()

        val esito = runCatching { crypto.decrypt(manomesso) }
        assertTrue(
            "un ciphertext manomesso è stato decifrato: il tag GCM non viene verificato",
            esito.isFailure,
        )
    }

    @Test
    fun `un_blob_troppo_corto_e_rifiutato`() {
        // Sotto i 12 byte di IV non c'è nemmeno un IV da leggere: `require` deve
        // fermarsi prima di costruire il cipher.
        val esito = runCatching { crypto.decrypt(ByteArray(4)) }
        assertTrue("un blob troppo corto non è stato rifiutato", esito.isFailure)
        assertTrue(
            "il rifiuto deve essere un IllegalArgumentException, non un errore di cifratura",
            esito.exceptionOrNull() is IllegalArgumentException,
        )
    }
}
