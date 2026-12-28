package com.flectos.util

import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * FL-39 (audit 2026-09-21): le copie in chiaro dei media decifrati si svuotano
 * ANCHE al blocco, non solo al logout.
 *
 * Il difetto non era una funzione sbagliata ma un momento mancante: le cartelle
 * si svuotavano al logout e nella cancellazione per recupero — due eventi che
 * possono non arrivare mai — e non quando l'app si bloccava, cioè il momento in
 * cui i file smettono di servire. Fra il blocco e il logout, su un telefono
 * sbloccato, quei plaintext restavano leggibili aprendo la cartella dell'app.
 *
 * Erano anche elencate a mano in due punti, e una era stata dimenticata:
 * `drive_preview` non la svuotava nessuno (FL-83). Per questo il test non si
 * limita a provare la funzione: verifica che la LISTA sia una sola e che chi
 * scrive media decifrati la usi.
 */
@RunWith(RobolectricTestRunner::class)
// SDK 34 e non il default: il targetSdk 36 chiede Java 21, e questo ambiente ha
// il 17. Gli altri test Robolectric del repo fanno lo stesso.
@Config(sdk = [34])
class CacheDecifrataTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `svuota le cartelle decifrate, e non tocca il resto della cache`() {
        val daSvuotare = cacheDecifrate()
        assertEquals("le cartelle decifrate sono due, e sono queste", listOf("enc_media", "drive_preview"), daSvuotare)
        for (nome in daSvuotare) {
            File(context.cacheDir, nome).apply { mkdirs() }
            File(context.cacheDir, "$nome/media.bin").writeText("plaintext")
        }
        // Un file di cache che NON è un media decifrato: non deve sparire. Un wipe
        // che cancella tutta la cache dell'app è un'altra cosa, e non è questa.
        val altro = File(context.cacheDir, "voice_123.tmp").apply { writeText("registrazione in corso") }

        val rimosse = svuotaCacheDecifrata(context)

        assertEquals(2, rimosse)
        for (nome in daSvuotare) {
            assertFalse("la cartella $nome è ancora lì", File(context.cacheDir, nome).exists())
        }
        assertTrue("ha cancellato anche ciò che non è un media decifrato", altro.exists())
    }

    @Test
    fun `ripetuta non lancia e ritorna zero quando non c'è niente da fare`() {
        // Viene chiamata a OGNI blocco: se lanciasse o contasse male, un blocco
        // normale diventerebbe un errore.
        assertEquals(0, svuotaCacheDecifrata(context))
        File(context.cacheDir, "enc_media").apply { mkdirs() }
        File(context.cacheDir, "enc_media/x.bin").writeText("x")
        assertEquals(1, svuotaCacheDecifrata(context))
        assertEquals(0, svuotaCacheDecifrata(context))
    }

    @Test
    fun `eliminaMediaDecifrati rimuove file 64-hex troncati e UUID senza toccare altri file`() {
        val dir = File(context.cacheDir, "enc_media").apply { mkdirs() }
        val hex64 = "a1b2c3d4e5".repeat(6) + "1234"
        val uuid = "12345678-9abc-def0-1234-56789abcdef0"
        val hexKey = encryptedMediaCacheKey(hex64)
        val uuidKey = encryptedMediaCacheKey(uuid)
        assertEquals(40, hexKey.length)
        assertFalse(uuidKey.contains('-'))

        val hexFile = File(dir, "$hexKey.bin").apply { writeText("hex-media") }
        val uuidFile = File(dir, "$uuidKey.jpg").apply { writeText("uuid-media") }
        val otherFile = File(dir, "ffffffffffffffffffffffffffffffffffffffff.bin").apply { writeText("keep") }

        eliminaMediaDecifrati(context, listOf(hex64, uuid))

        assertFalse("file da id 64-hex ancora presente", hexFile.exists())
        assertFalse("file da UUID ancora presente", uuidFile.exists())
        assertTrue("file estraneo eliminato", otherFile.exists())
    }

    @Test
    fun `svuotaResiduiLogout pulisce cache coil e preserva marker chiamate degli altri account`() {
        val coil3Dir = File(context.cacheDir, "coil3_disk_cache").apply { mkdirs() }
        File(coil3Dir, "entry").writeText("img3")
        val coil2Dir = File(context.cacheDir, "image_cache").apply { mkdirs() }
        File(coil2Dir, "entry").writeText("img2")

        val pubA = "aa".repeat(32)
        val pubB = "bb".repeat(32)
        val prefA = "flectos_calls_cleared_${pubA.take(16)}"
        val prefAEnc = "flectos_calls_cleared_enc_${pubA.take(16)}"
        val prefB = "flectos_calls_cleared_${pubB.take(16)}"
        val prefBEnc = "flectos_calls_cleared_enc_${pubB.take(16)}"
        context.getSharedPreferences(prefA, Context.MODE_PRIVATE).edit().putBoolean("k", true).commit()
        context.getSharedPreferences(prefAEnc, Context.MODE_PRIVATE).edit().putString("map", "encA").commit()
        context.getSharedPreferences(prefB, Context.MODE_PRIVATE).edit().putBoolean("k", true).commit()
        context.getSharedPreferences(prefBEnc, Context.MODE_PRIVATE).edit().putString("map", "encB").commit()
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        assertTrue(File(prefsDir, "$prefA.xml").exists())
        assertTrue(File(prefsDir, "$prefAEnc.xml").exists())
        assertTrue(File(prefsDir, "$prefB.xml").exists())
        assertTrue(File(prefsDir, "$prefBEnc.xml").exists())

        svuotaResiduiLogout(context, onlyPubkeyHex = pubA)

        assertFalse("coil3_disk_cache non svuotata", coil3Dir.exists())
        assertFalse("image_cache non svuotata", coil2Dir.exists())
        assertFalse("marker account uscente ancora presente", File(prefsDir, "$prefA.xml").exists())
        assertFalse("marker cifrato account uscente ancora presente", File(prefsDir, "$prefAEnc.xml").exists())
        assertTrue("marker di un altro account eliminato", File(prefsDir, "$prefB.xml").exists())
        assertTrue("marker cifrato di un altro account eliminato", File(prefsDir, "$prefBEnc.xml").exists())

        svuotaResiduiLogout(context, onlyPubkeyHex = null)
        assertFalse("marker residuo non rimosso con wipe totale", File(prefsDir, "$prefB.xml").exists())
        assertFalse("marker cifrato residuo non rimosso con wipe totale", File(prefsDir, "$prefBEnc.xml").exists())
    }
}

/**
 * Il guardiano sulla SORGENTE: la lista è una, e nessuno scrive media decifrati
 * fuori da quella lista.
 *
 * È lo stesso schema del guardiano degli avatar remoti (FL-32) e di quello di
 * `file_paths.xml` (FL-83): la condizione era duplicata a mano, in un posto è
 * stata dimenticata, e il prossimo posto sarebbe stato dimenticato allo stesso
 * modo. La proprietà è sintattica — «nessuna cartella statica di media decifrati
 * fuori da `cacheDecifrate()`» — quindi si legge il sorgente.
 */
class CacheDecifrataGuardiaTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    private fun sorgentiMain(): List<File> {
        val out = mutableListOf<File>()
        File(repoRoot(), "app/src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .forEach { out += it }
        return out
    }

    private fun leggi(rel: String) = File(repoRoot(), rel).readText()

    private val scritturaInCache = Regex("""File\([^)]*cacheDir,\s*"([A-Za-z0-9_]+)"\)""")

    @Test
    fun `nessuna cartella statica di cache fuori dalla lista dichiarata`() {
        val dichiarate = cacheDecifrate().toSet()
        val fuori = mutableListOf<String>()
        for (f in sorgentiMain()) {
            for (m in scritturaInCache.findAll(f.readText())) {
                val nome = m.groupValues[1]
                // `voice_*.tmp` non è una cartella statica (ha un timestamp nel
                // nome) e non è contenuto decifrato di terzi: vedi il commento in
                // `CacheDecifrata.kt`.
                if (nome !in dichiarate) fuori += "${f.name}: $nome"
            }
        }
        assertEquals("cartelle di cache non dichiarate in cacheDecifrate()", emptyList<String>(), fuori)
    }

    @Test
    fun `il blocco dell'app svuota le copie in chiaro`() {
        val main = leggi("app/src/main/kotlin/com/flectos/MainActivity.kt")
        assertTrue("MainActivity non svuota la cache al blocco", main.contains("svuotaCacheDecifrata("))
        // UN SOLO posto che blocca, ed è l'helper: un `_isLocked.value = true`
        // scritto altrove è un blocco che NON svuota, cioè il difetto di FL-39 che
        // rientra da una porta laterale. L'occorrenza dentro l'helper è quella
        // giusta, quindi si conta invece di vietare la stringa.
        val blocchi = Regex(Regex.escape("_isLocked.value = true")).findAll(main).count()
        assertEquals("ci sono $blocchi blocchi invece di uno: passa da `bloccaEAzzeraCache()`", 1, blocchi)
        assertTrue("manca l'helper che blocca e svuota", main.contains("fun bloccaEAzzeraCache()"))
    }

    @Test
    fun `logout e cancellazione per recupero usano la lista condivisa`() {
        for (rel in listOf(
            "app/src/main/kotlin/com/flectos/ui/settings/SettingsViewModel.kt",
            "app/src/main/kotlin/com/flectos/ui/auth/LockScreenViewModel.kt",
        )) {
            val src = leggi(rel)
            assertTrue("$rel non usa la lista condivisa", src.contains("svuotaCacheDecifrata("))
            // Il difetto di forma: le stesse cartelle scritte a mano qui.
            assertFalse("$rel torna a elencare le cartelle a mano", src.contains("\"enc_media\""))
        }
    }
}
