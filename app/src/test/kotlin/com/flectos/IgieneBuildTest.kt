package com.flectos

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guardrail strutturale di igiene della build Android.
 *
 * Impedisce che le protezioni anti-warning vengano disattivate per sbaglio:
 *  1. `allWarningsAsErrors.set(true)` resta attivo su Kotlin (zero warning ammessi);
 *  2. le categorie Lint azionabili (`Wakelock`, `AutoboxingStateCreation`,
 *     `ComposableNaming`, `ApplySharedPref`, `UnusedResources`) restano bloccanti;
 *  3. `build-check.yml` fallisce se compaiono nuove librerie JNI non strippabili;
 *  4. `.github/dependabot.yml` resta presente per gli aggiornamenti di sicurezza.
 */
class IgieneBuildTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    @Test
    fun `Kotlin tratta ogni warning come errore`() {
        val build = File(repoRoot(), "app/build.gradle.kts").readText()
        assertTrue(
            "manca `allWarningsAsErrors.set(true)` in app/build.gradle.kts: i warning Kotlin tornerebbero silenziosi",
            build.contains("allWarningsAsErrors.set(true)"),
        )
    }

    @Test
    fun `le categorie Lint azionabili restano errori bloccanti`() {
        val build = File(repoRoot(), "app/build.gradle.kts").readText()
        val richieste = listOf(
            "\"Wakelock\"",
            "\"WakelockTimeout\"",
            "\"AutoboxingStateCreation\"",
            "\"ComposableNaming\"",
            "\"ApplySharedPref\"",
            "\"UnusedResources\"",
        )
        for (regola in richieste) {
            assertTrue(
                "la regola Lint $regola non e' piu' configurata come errore in app/build.gradle.kts",
                build.contains(regola),
            )
        }
    }

    @Test
    fun `build-check blocca nuovi warning di strip JNI`() {
        val ci = File(repoRoot(), ".github/workflows/build-check.yml").readText()
        assertTrue(
            "manca il controllo su `Unable to strip the following libraries` in build-check.yml",
            ci.contains("Unable to strip the following libraries"),
        )
    }

    @Test
    fun `Dependabot e' configurato per GitHub Actions in un solo gruppo`() {
        val f = File(repoRoot(), ".github/dependabot.yml")
        assertTrue("manca .github/dependabot.yml", f.exists())
        val content = f.readText()
        assertTrue("manca ecosistema github-actions in dependabot.yml", content.contains("github-actions"))
        assertTrue("le PR github-actions devono essere raggruppate in groups", content.contains("groups:"))
    }
}
