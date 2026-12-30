package com.flectos.domain.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestParserTest {

    private val shaPlay = "a".repeat(64)
    private val shaFoss = "b".repeat(64)

    private fun sampleJson(
        versionCode: Int = 10601,
        versionName: String = "0.1.6.a",
        minVersionCode: Int = 0,
        playUrl: String = "https://flectos.com/api/android/apk/flectos-v0.1.6.a-direct-play.apk",
        fossUrl: String = "https://flectos.com/api/android/apk/flectos-v0.1.6.a-direct-foss.apk",
        playSha: String = shaPlay,
        playSize: Long = 42_000_000L,
    ): String = """
        {
          "versionCode": $versionCode,
          "versionName": "$versionName",
          "minVersionCode": $minVersionCode,
          "publishedAt": "2026-12-13T22:00:00Z",
          "notes": {
            "it": "Note in italiano",
            "en": "Notes in English"
          },
          "apks": {
            "directPlay": {
              "filename": "flectos-v0.1.6.a-direct-play.apk",
              "sha256": "$playSha",
              "size": $playSize,
              "url": "$playUrl"
            },
            "directFoss": {
              "filename": "flectos-v0.1.6.a-direct-foss.apk",
              "sha256": "$shaFoss",
              "size": 39000000,
              "url": "$fossUrl"
            }
          }
        }
    """.trimIndent()

    @Test
    fun `parses valid directPlay and directFoss updates with localized notes`() {
        val resPlay = UpdateManifestParser.parse(sampleJson(), currentVersionCode = 10504, expectedVariant = "directPlay", languageTag = "it")
        assertTrue(resPlay is ManifestParseResult.UpdateAvailable)
        val uPlay = (resPlay as ManifestParseResult.UpdateAvailable).update
        assertEquals(10601, uPlay.versionCode)
        assertEquals("0.1.6.a", uPlay.versionName)
        assertEquals("flectos-v0.1.6.a-direct-play.apk", uPlay.apkFilename)
        assertEquals(shaPlay, uPlay.sha256)
        assertEquals("Note in italiano", uPlay.notes)
        assertFalse(uPlay.required)

        val resFoss = UpdateManifestParser.parse(sampleJson(), currentVersionCode = 10504, expectedVariant = "directFoss", languageTag = "en")
        assertTrue(resFoss is ManifestParseResult.UpdateAvailable)
        val uFoss = (resFoss as ManifestParseResult.UpdateAvailable).update
        assertEquals("flectos-v0.1.6.a-direct-foss.apk", uFoss.apkFilename)
        assertEquals(shaFoss, uFoss.sha256)
        assertEquals("Notes in English", uFoss.notes)
    }

    @Test
    fun `blocks downgrade and same version`() {
        assertEquals(
            ManifestParseResult.UpToDate,
            UpdateManifestParser.parse(sampleJson(versionCode = 10601), currentVersionCode = 10601, expectedVariant = "directPlay"),
        )
        assertEquals(
            ManifestParseResult.UpToDate,
            UpdateManifestParser.parse(sampleJson(versionCode = 10500), currentVersionCode = 10601, expectedVariant = "directPlay"),
        )
    }

    @Test
    fun `marks update required when minVersionCode exceeds current`() {
        val res = UpdateManifestParser.parse(sampleJson(minVersionCode = 10600), currentVersionCode = 10504, expectedVariant = "directPlay")
        assertTrue((res as ManifestParseResult.UpdateAvailable).update.required)
    }

    @Test
    fun `rejects untrusted host, http scheme, bad sha256, and oversized apk`() {
        assertTrue(
            UpdateManifestParser.parse(
                sampleJson(playUrl = "https://evil.example/api/android/apk/flectos-v0.1.6.a-direct-play.apk"),
                currentVersionCode = 10504,
                expectedVariant = "directPlay",
            ) is ManifestParseResult.Invalid,
        )
        assertTrue(
            UpdateManifestParser.parse(
                sampleJson(playUrl = "http://flectos.com/api/android/apk/flectos-v0.1.6.a-direct-play.apk"),
                currentVersionCode = 10504,
                expectedVariant = "directPlay",
            ) is ManifestParseResult.Invalid,
        )
        assertTrue(
            UpdateManifestParser.parse(
                sampleJson(playSha = "not-a-sha"),
                currentVersionCode = 10504,
                expectedVariant = "directPlay",
            ) is ManifestParseResult.Invalid,
        )
        assertTrue(
            UpdateManifestParser.parse(
                sampleJson(playSize = UpdateManifestParser.MAX_APK_BYTES + 1),
                currentVersionCode = 10504,
                expectedVariant = "directPlay",
            ) is ManifestParseResult.Invalid,
        )
    }

    @Test
    fun `rejects store variants`() {
        assertTrue(
            UpdateManifestParser.parse(sampleJson(), currentVersionCode = 1, expectedVariant = "play")
                is ManifestParseResult.Invalid,
        )
        assertTrue(
            UpdateManifestParser.parse(sampleJson(), currentVersionCode = 1, expectedVariant = "")
                is ManifestParseResult.Invalid,
        )
    }

    @Test
    fun `verifyArchiveMetadata checks packageName, versionCode monotonicity and signing cert digest`() {
        val certA = setOf("a".repeat(64))
        val certB = setOf("b".repeat(64))
        assertTrue(
            UpdateManifestParser.verifyArchiveMetadata(
                archivePackageName = "com.flectos.app",
                archiveVersionCode = 10601L,
                expectedPackageName = "com.flectos.app",
                targetVersionCode = 10601,
                installedVersionCode = 10600L,
                archiveCertDigests = certA,
                installedCertDigests = certA,
            ),
        )
        assertFalse(
            UpdateManifestParser.verifyArchiveMetadata(
                archivePackageName = "com.evil.app",
                archiveVersionCode = 10601L,
                expectedPackageName = "com.flectos.app",
                targetVersionCode = 10601,
                installedVersionCode = 10600L,
                archiveCertDigests = certA,
                installedCertDigests = certA,
            ),
        )
        assertFalse(
            UpdateManifestParser.verifyArchiveMetadata(
                archivePackageName = "com.flectos.app",
                archiveVersionCode = 10600L,
                expectedPackageName = "com.flectos.app",
                targetVersionCode = 10601,
                installedVersionCode = 10600L,
                archiveCertDigests = certA,
                installedCertDigests = certA,
            ),
        )
        assertFalse(
            UpdateManifestParser.verifyArchiveMetadata(
                archivePackageName = "com.flectos.app",
                archiveVersionCode = 10601L,
                expectedPackageName = "com.flectos.app",
                targetVersionCode = 10601,
                installedVersionCode = 10600L,
                archiveCertDigests = certB,
                installedCertDigests = certA,
            ),
        )
        assertFalse(
            UpdateManifestParser.verifyArchiveMetadata(
                archivePackageName = "com.flectos.app",
                archiveVersionCode = 10601L,
                expectedPackageName = "com.flectos.app",
                targetVersionCode = 10601,
                installedVersionCode = 10600L,
                archiveCertDigests = emptySet(),
                installedCertDigests = certA,
            ),
        )
    }

    @Test
    fun `shouldThrottleAutoCheck handles elapsed intervals, zero baseline, and backwards clock skew`() {
        val interval = 12L * 60L * 60L * 1000L
        assertFalse(UpdateManifestParser.shouldThrottleAutoCheck(nowMs = 10_000L, lastCheckMs = 0L, intervalMs = interval))
        assertTrue(UpdateManifestParser.shouldThrottleAutoCheck(nowMs = 10_000L + interval - 1L, lastCheckMs = 10_000L, intervalMs = interval))
        assertFalse(UpdateManifestParser.shouldThrottleAutoCheck(nowMs = 10_000L + interval, lastCheckMs = 10_000L, intervalMs = interval))
        assertFalse(UpdateManifestParser.shouldThrottleAutoCheck(nowMs = 5_000L, lastCheckMs = 10_000L, intervalMs = interval))
    }
}
