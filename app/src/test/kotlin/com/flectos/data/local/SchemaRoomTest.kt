package com.flectos.data.local

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lo schema Room committato: cosa si può verificare da un test, e cosa no.
 *
 * ── Cosa NON si può verificare da qui, e va detto ────────────────────────
 *
 * La prima versione di questo test confrontava le colonne dello schema con le
 * proprietà delle entità, per scoprire «una proprietà aggiunta senza migrazione».
 * **Non funziona**, e il modo in cui l'ho scoperto è l'esperimento che vale la
 * pena raccontare: aggiungendo a mano `provaColonnaSenzaMigrazione` a
 * `MessageEntity` e lanciando la build, KSP **riesporta lo schema della stessa
 * versione** — `18.json` cambia in place (nuova colonna nel `createSql`, e
 * `identityHash` da `f18e63db…` a `3cac7108…`) — e la build **riesce**. Quindi il
 * file che il test legge è già stato riscritto dal codice: il confronto è
 * vacuo, e un test che sembra fare qualcosa che non può fare è peggio di nessun
 * test.
 *
 * Cosa succede davvero in quel caso: sul dispositivo con un database v18 già
 * creato, l'`identityHash` atteso non combacia più con quello memorizzato, e Room
 * fallisce al primo accesso («Room cannot verify the data integrity»). La difesa
 * è il **bump di versione + migrazione**, che è una pratica, non un file.
 * Registrato come osservazione nello stato del rimedio.
 *
 * ── Cosa si verifica qui ─────────────────────────────────────────────────
 *
 *  1. il numero di versione dichiarato in `@Database` combacia con lo schema più
 *     alto esportato: una versione bumpata senza esportare (o un export orfano)
 *     è rossa, e sono i due casi che rompono `MigrationTestHelper`;
 *  2. ogni entità dichiara la sua tabella per nome — il nome finisce nel formato
 *     dei backup (`tables["messages"]`) e nelle migrazioni, quindi non deve
 *     dipendere dal nome della classe;
 *  3. ogni file dichiara dentro la versione che il suo nome promette — la copia di
 *     uno schema è il caso che prende — e **non** che le impronte siano diverse:
 *     una migrazione di soli dati ha la stessa `identityHash` ed è legittima;
 *  4. la decisione di FL-77 (i nomi delle colonne restano) è scritta dove sta lo
 *     schema, con le due ragioni che la reggono. Se qualcuno cancella il
 *     documento per "pulizia", la decisione sparisce.
 */
class SchemaRoomTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists() && dir.parentFile != null) dir = dir.parentFile
        return dir
    }

    private val cartellaSchema = File(repoRoot(), "app/schemas/com.flectos.data.local.AppDatabase")
    private val cartellaEntita = File(repoRoot(), "app/src/main/kotlin/com/flectos/data/local/entities")
    private val database = File(repoRoot(), "app/src/main/kotlin/com/flectos/data/local/AppDatabase.kt")

    /** versione -> contenuto del file esportato. */
    private fun schemi(): Map<Int, String> =
        (cartellaSchema.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f -> f.name.removeSuffix(".json").toIntOrNull()?.let { it to f.readText() } }
            .toMap()

    @Test
    fun `la versione dichiarata nel database combacia con lo schema piu' alto esportato`() {
        val versione = Regex("""version\s*=\s*(\d+)""").find(database.readText())?.groupValues?.get(1)?.toInt()
        assertTrue("non trovo `version = N` in AppDatabase.kt", versione != null)
        val piuAlto = schemi().keys.max()
        assertEquals(
            "AppDatabase dichiara la versione $versione ma lo schema più alto esportato è $piuAlto: " +
                "una versione bumpata senza esportare rompe MigrationTestHelper",
            piuAlto,
            versione,
        )
        assertTrue("manca lo schema della versione corrente ($versione)", schemi().containsKey(versione))
    }

    @Test
    fun `ogni entita' dichiara la sua tabella per nome`() {
        // `@Entity` senza `tableName` prende il nome della classe: qui non succede,
        // e il test lo fissa perché il nome della tabella finisce nel formato dei
        // backup e in una migrazione.
        val senzaNome = (cartellaEntita.listFiles { x -> x.name.endsWith("Entity.kt") } ?: emptyArray())
            .filterNot { it.readText().contains("tableName") }
            .map { it.name }
        assertEquals("entità senza tableName esplicito", emptyList<String>(), senzaNome)
    }

    @Test
    fun `ogni file dichiara dentro la versione che il suo nome promette`() {
        // Il caso che questo prende è la COPIA di uno schema: `cp 18.json 19.json`
        // (o un export incollato a mano) porta dentro `"version": 18` e il nome
        // dice 19 — e una migrazione scritta contro quel file descrive la forma
        // sbagliata.
        //
        // NON si controlla invece che due versioni abbiano `identityHash` diverse:
        // l'ho provato bumpando la versione senza toccare lo schema, e KSP crea il
        // file nuovo con la STESSA impronta (f18e63db… in 18 e 19). Sembrava un
        // errore e non lo è: una migrazione di soli DATI — ribaltare un campo,
        // correggere righe — non cambia lo schema e bumpa comunque la versione.
        // Vietarlo sarebbe un falso positivo su una pratica legittima.
        val sbagliati = schemi().filter { (versione, testo) ->
            Regex(""""version"\s*:\s*(\d+)""").find(testo)?.groupValues?.get(1)?.toInt() != versione
        }.keys.sorted()
        assertEquals("file di schema il cui contenuto dichiara un'altra versione", emptyList<Int>(), sbagliati)
    }

    @Test
    fun `la decisione sui nomi delle colonne e' scritta dove sta lo schema`() {
        // Il documento sta in `app/schemas/README.md`, non dentro la cartella del
        // database: quella la legge Room, ed è meglio non metterci file che non
        // siano schemi.
        val doc = File(repoRoot(), "app/schemas/README.md")
        assertTrue("manca app/schemas/README.md: la decisione di FL-77 non è più scritta", doc.isFile)
        val testo = doc.readText()
        assertTrue(
            "il documento non dice che i nomi sono già nelle entità Kotlin",
            testo.contains("entities") || testo.contains("entità"),
        )
        assertTrue(
            "il documento non dice che rinominare romperebbe i backup",
            testo.contains("BackupRepository") || testo.contains("backup"),
        )
        assertTrue("il documento non nomina il finding che ha deciso", testo.contains("FL-77"))
    }
}
