package com.flectos

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-70 (audit 2026-09-21): il Compose BOM era fermo a `2024.12.01` — ventun mesi
 * dietro il catalogo — mentre tutto il resto del toolchain era recente.
 *
 * Il bump non e' una costante da cambiare: ogni versione di Compose dichiara nelle
 * proprie AAR metadata il minimo di AGP e di `compileSdk` che pretende. Le 1.12
 * (BOM `2026.08.00` e oltre) chiedono **AGP 9.1.0**: la build si ferma con 22
 * errori di AAR metadata, e passare ad AGP 9 significa muovere Gradle, Kotlin/KSP,
 * Hilt e il plugin degli screenshot. E' una migrazione di toolchain, non un bump,
 * e va decisa — non improvvisata di nascosto.
 *
 * Quindi il valore giusto oggi e' l'ULTIMA 1.11.x (`2026.06.01` = Compose 1.11.4),
 * e questo test fissa due cose che senza un test si perdono:
 *
 *  1. un PAVIMENTO: il BOM non torna indietro. Un downgrade non fa fallire niente
 *     — la build resta verde, i test pure, e si perde silenziosamente un anno e
 *     mezzo di correzioni;
 *  2. la RAGIONE scritta accanto alla versione: chi arriva dopo deve trovare il
 *     muro di AGP 9.1 documentato dove sta la versione, non riscoprirlo con una
 *     build rossa e due ore di indagine (che e' quello che e' successo qui).
 *
 * 2026-12-04: la migrazione ad AGP 9 e' stata fatta. Il pavimento sale al BOM
 * adottato allora, e il test controlla che il commento descriva il requisito
 * nuovo (API 37.1) e che il build file lo rispetti.
 */
class ComposeBomTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    private val catalog: String = File(repoRoot(), "gradle/libs.versions.toml").readText()

    /** La versione di una chiave del `[versions]`, senza il commento accanto. */
    private fun versione(chiave: String): String {
        val m = Regex("""^$chiave\s*=\s*"([^"]+)"""", RegexOption.MULTILINE).find(catalog)
        assertTrue("manca la chiave $chiave nel version catalog", m != null)
        return m!!.groupValues[1]
    }

    /** Il pavimento: il BOM adottato con la migrazione ad AGP 9 e successivi bump. */
    private val pavimento = "2026.12.00"

    @Test
    fun `il Compose BOM non torna indietro sotto il pavimento`() {
        val attuale = versione("compose-bom")
        // Il formato e' AAAA.MM.gg: l'ordine lessicografico e' l'ordine cronologico.
        assertTrue(
            "Compose BOM $attuale e' piu' vecchio del pavimento $pavimento: un downgrade silenzioso " +
                "perde mesi di correzioni senza far fallire niente",
            attuale >= pavimento,
        )
    }

    @Test
    fun `accanto alla versione c'e' scritto cosa richiede`() {
        // La riga della versione, con il commento che la precede.
        val indice = catalog.indexOf("compose-bom = \"")
        val contesto = catalog.substring(maxOf(0, indice - 1200), indice)
        assertTrue("manca la storia FL-70 accanto a compose-bom", contesto.contains("FL-70"))
        assertTrue(
            "il commento non dice che Compose 1.12+ richiede AGP 9 e le API 37.1",
            contesto.contains("AGP 9") && contesto.contains("37.1"),
        )
        // Il toolchain che il commento descrive deve essere quello vero.
        assertTrue("l'AGP nel catalog non e' la 9.x a cui il commento si riferisce", versione("agp").startsWith("9."))
        val build = File(repoRoot(), "app/build.gradle.kts").readText()
        assertTrue(
            "il build file non compila contro le API 37.1 che Compose 1.13 pretende",
            build.contains("compileSdk = 37") && build.contains("compileSdkMinor = 1"),
        )
    }

    @Test
    fun `il catalogo resta la fonte unica delle versioni`() {
        // FL-80: le versioni di test scritte a mano nel build file erano l'unica
        // eccezione al catalog. Qui si fissa che il BOM arriva da li'.
        val build = File(repoRoot(), "app/build.gradle.kts").readText()
        assertTrue(
            "la BOM di Compose non passa piu' dal version catalog",
            build.contains("platform(libs.compose.bom)"),
        )
        assertTrue(
            "il build file fissa di nuovo una versione di Compose a mano",
            !Regex("""androidx\.compose:[^"']+:[0-9]""").containsMatchIn(build),
        )
    }
}
