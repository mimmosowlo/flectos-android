package com.flectos.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flectos.di.DatabaseModule
import com.flectos.di.DbUnreadableException
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FL-73 (audit 2026-09-21): i moduli di sicurezza che in JVM sono finti.
 *
 * Il database è la cosa più importante che l'app scrive su disco: messaggi,
 * `group_keys` (che dai relay NON si ricostruiscono) e contatti. Che sia cifrato
 * a riposo è una promessa del README e della pagina privacy, ma finché l'unico
 * test era in JVM la promessa non era mai stata provata: Robolectric *simula*
 * Android, non esegue SQLCipher, quindi il file su disco non esisteva.
 *
 * Qui il file esiste davvero, nella cartella dati dell'app, sul filesystem del
 * device. Le proprietà verificate sono quattro, e sono quelle che si pagano
 * care se si rompono:
 *
 *  1. il file NON è un SQLite in chiaro (l'header cifrato non è
 *     `SQLite format 3\0`): è la differenza fra un database protetto e uno
 *     leggibile da chiunque abbia il telefono in mano;
 *  2. con la passphrase giusta i dati tornano, dopo la chiusura: la cifratura
 *     non deve costare il contenuto;
 *  3. con la passphrase SBAGLIATA l'apertura fallisce in un modo preciso
 *     (`DbUnreadableException`) e — questa è la parte che protegge l'utente —
 *     il file NON viene cancellato e resta leggibile con la chiave giusta.
 *     Prima di FL-38/FL-40 qui si cancellava e si ricreava: un dato integro
 *     veniva distrutto perché non si aveva più la chiave per leggerlo;
 *  4. `allowRecreate = true` è l'unico caso in cui il file si rifà da zero, ed è
 *     il caso in cui il chiamante ha appena coniato una passphrase nuova (primo
 *     avvio). Il nuovo file è cifrato come il primo.
 *
 * Il DB di prova ha un nome suo (`flectos-test-atrest.db`): non tocca quello
 * dell'app installata, che sul device di prova può contenere dati veri.
 *
 * ── Perché i nomi dei test hanno gli underscore e non gli spazi ──────────────
 *
 * In `app/src/test` (JVM) la convenzione è `fun \`una frase con spazi\`()`. Qui
 * no, e non è una svista: queste classi finiscono in un APK di TEST con il
 * `minSdk 26` dell'app, cioè DEX versione 038, e D8 rifiuta gli spazi nei nomi
 * dei metodi prima della versione 040 (Android 14). Il sintomo è una build che
 * fallisce in `:app:dexBuilderDebugAndroidTest` con
 * «Space characters in SimpleName ... are not allowed prior to DEX version 040»,
 * cioè un errore che non parla né di test né di nomi. Gli underscore tengono il
 * nome leggibile e la build in piedi.
 */
@RunWith(AndroidJUnit4::class)
class SqlcipherAtRestTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val nome = "flectos-test-atrest.db"
    private val passphrase = "passphrase-di-prova-FL-73".toByteArray()

    private val file: File get() = context.getDatabasePath(nome)

    /** I primi 16 byte di un SQLite in chiaro: `SQLite format 3\0`. */
    private val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    private fun eInChiaro(): Boolean {
        if (!file.exists() || file.length() < magic.size) return false
        return file.inputStream().use { stream ->
            val testa = ByteArray(magic.size)
            stream.read(testa) == magic.size && testa.contentEquals(magic)
        }
    }

    /** Crea il DB cifrato di partenza: una tabella `prova` con una riga. */
    @Before
    fun prepara() {
        context.deleteDatabase(nome)
        val db = DatabaseModule.openDatabase(context, passphrase, nome)
        db.openHelper.writableDatabase.execSQL("CREATE TABLE prova (v TEXT)")
        db.openHelper.writableDatabase.execSQL("INSERT INTO prova (v) VALUES ('ciao')")
        db.close()
    }

    @After
    fun pulisci() {
        context.deleteDatabase(nome)
    }

    /** La riga scritta da [prepara], letta da un'apertura nuova. */
    private fun leggiProva(): String? {
        val db = DatabaseModule.openDatabase(context, passphrase, nome)
        return try {
            db.openHelper.readableDatabase.query("SELECT v FROM prova").use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `su_disco_non_c_e_un_SQLite_in_chiaro_e_i_dati_tornano`() {
        assertTrue("il DB di prova non è stato creato", file.exists())
        assertFalse(
            "il file del database è un SQLite in chiaro: la cifratura a riposo non sta " +
                "facendo niente (header 'SQLite format 3')",
            eInChiaro(),
        )
        assertEquals("i dati non tornano dopo la chiusura", "ciao", leggiProva())
    }

    @Test
    fun `una_passphrase_sbagliata_non_distrugge_il_database`() {
        val esito = runCatching {
            DatabaseModule.openDatabase(context, "passphrase-sbagliata".toByteArray(), nome)
        }
        assertTrue(
            "una passphrase sbagliata deve dare DbUnreadableException, non un errore generico: " +
                "è il tipo su cui i chiamanti distinguono 'non si apre' da 'non c'è'",
            esito.exceptionOrNull() is DbUnreadableException,
        )
        assertTrue("il file è stato cancellato da un'apertura fallita", file.exists())
        // La prova che conta: il dato è ancora tutto lì.
        assertEquals(
            "il database non è più leggibile con la passphrase giusta: l'apertura fallita " +
                "lo ha danneggiato o sostituito",
            "ciao",
            leggiProva(),
        )
    }

    @Test
    fun `solo_allowRecreate_ricrea_il_file_e_il_nuovo_e_cifrato`() {
        val db = DatabaseModule.openDatabase(
            context,
            "passphrase-nuova".toByteArray(),
            nome,
            allowRecreate = true,
        )
        val rimasta = db.openHelper.readableDatabase
            .query("SELECT name FROM sqlite_master WHERE type='table' AND name='prova'")
            .use { it.moveToFirst() }
        db.close()

        assertFalse(
            "dopo una ricreazione autorizzata la tabella di prova è ancora lì: il file " +
                "vecchio non è stato sostituito",
            rimasta,
        )
        assertTrue("dopo la ricreazione il file non esiste", file.exists())
        assertFalse("il file ricreato non è cifrato", eInChiaro())
        // Il nuovo file si apre con la passphrase nuova, e non con la vecchia.
        val riaperto = DatabaseModule.openDatabase(context, "passphrase-nuova".toByteArray(), nome)
        riaperto.close()
        assertTrue(
            "il file ricreato si apre ancora con la passphrase vecchia: la ricreazione non " +
                "ha davvero riscritto il file",
            runCatching { DatabaseModule.openDatabase(context, passphrase, nome) }.isFailure,
        )
    }

    @Test
    fun `un_database_in_chiaro_vecchio_viene_sostituito_non_letto`() {
        // Il percorso di migrazione da un'installazione pre-cifratura: il file ha
        // l'header di SQLite in chiaro, quindi `openDatabase` lo riconosce e lo
        // cancella invece di provare ad aprirlo come se fosse cifrato (che
        // fallirebbe, e con `allowRecreate=false` bloccherebbe l'app per sempre).
        context.deleteDatabase(nome)
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            out.write(magic)
            out.write(ByteArray(4096)) // abbastanza per non sembrare troncato
        }
        assertTrue("il file in chiaro di prova non è stato scritto", eInChiaro())

        val db = DatabaseModule.openDatabase(context, passphrase, nome)
        db.close()

        assertFalse("il database in chiaro non è stato sostituito", eInChiaro())
        // E il nuovo database è apribile e vuoto (nessuna tabella `prova`).
        val db2 = DatabaseModule.openDatabase(context, passphrase, nome)
        val tabelle = db2.openHelper.readableDatabase
            .query("SELECT name FROM sqlite_master WHERE type='table' AND name='prova'")
            .use { it.moveToFirst() }
        db2.close()
        assertFalse(tabelle)
    }
}
