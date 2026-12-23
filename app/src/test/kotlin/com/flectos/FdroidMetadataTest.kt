package com.flectos

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guardrail strutturale per la distribuzione F-Droid (variante `foss`):
 *  1. licenza MIT presente nella root del repository;
 *  2. metadati Fastlane presenti e nei limiti di lunghezza F-Droid (en-US / it-IT);
 *  3. `app/build.gradle.kts` esclude `dependenciesInfo` e il plugin Google Services
 *     sui build puramente `foss`;
 *  4. ricetta `docs/fdroid/com.flectos.app.yml` coerente con `foss` e licenza MIT.
 */
class FdroidMetadataTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    @Test
    fun `la licenza MIT e' presente nella root`() {
        val license = File(repoRoot(), "LICENSE")
        assertTrue("manca LICENSE nella root del repository", license.exists())
        val text = license.readText()
        assertTrue("LICENSE deve dichiarare la licenza MIT", text.contains("MIT License"))
    }

    @Test
    fun `i metadati Fastlane rispettano i limiti F-Droid e l'icona e' PNG valida`() {
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (locale in listOf("en-US", "it-IT")) {
            val base = File(repoRoot(), "fastlane/metadata/android/$locale")
            val title = File(base, "title.txt")
            val shortDesc = File(base, "short_description.txt")
            val fullDesc = File(base, "full_description.txt")
            val icon = File(base, "images/icon.png")

            assertTrue("manca $title", title.exists())
            assertTrue("manca $shortDesc", shortDesc.exists())
            assertTrue("manca $fullDesc", fullDesc.exists())
            assertTrue("manca $icon", icon.exists())

            val titleLen = title.readText().trim().length
            val shortLen = shortDesc.readText().trim().length
            val fullLen = fullDesc.readText().trim().length

            assertTrue("title.txt ($locale) vuoto o > 50 caratteri: $titleLen", titleLen in 1..50)
            assertTrue("short_description.txt ($locale) vuoto o > 80 caratteri: $shortLen", shortLen in 1..80)
            assertTrue("full_description.txt ($locale) vuoto o > 4000 caratteri: $fullLen", fullLen in 1..4000)

            val header = icon.inputStream().use { it.readNBytes(8) }
            assertArrayEquals("icon.png ($locale) non e' un PNG valido", pngMagic, header)
        }
    }

    @Test
    fun `build gradle disabilita dependenciesInfo ed esclude google-services nei build foss`() {
        val build = File(repoRoot(), "app/build.gradle.kts").readText()
        assertTrue("includeInApk deve restare false per F-Droid", build.contains("includeInApk = false"))
        assertTrue("includeInBundle deve restare false per F-Droid", build.contains("includeInBundle = false"))
        assertTrue(
            "com.google.gms.google-services deve essere protetto da isFossOnlyBuild",
            build.contains("isFossOnlyBuild") && build.contains("com.google.gms.google-services"),
        )
    }

    @Test
    fun `la ricetta fdroiddata e' presente e punta al flavor foss`() {
        val recipe = File(repoRoot(), "docs/fdroid/com.flectos.app.yml")
        assertTrue("manca docs/fdroid/com.flectos.app.yml", recipe.exists())
        val text = recipe.readText()
        assertTrue("manca License: MIT in com.flectos.app.yml", text.contains("License: MIT"))
        assertTrue("manca gradle: [foss] in com.flectos.app.yml", text.contains("gradle:") && text.contains("- foss"))
        assertTrue("manca riferimento APK foss in com.flectos.app.yml", text.contains("app-foss-release-unsigned.apk"))
    }
}
