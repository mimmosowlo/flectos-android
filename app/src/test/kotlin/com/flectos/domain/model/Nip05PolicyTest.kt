package com.flectos.domain.model

import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class Nip05PolicyTest {
    @Test fun generatedFallbackMatchesAssetAndProvenance() {
        val base = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.resolve("nip05-policy.json").exists() }
        val bytes = base.resolve("nip05-policy.json").readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val manifest = JsonParser.parseString(base.resolve("nip05-policy.provenance.json").readText()).asJsonObject
        assertEquals(Nip05PolicyFallback.SHA256, digest)
        assertEquals(manifest.get("sha256").asString, digest)
        assertEquals(Nip05Policy.EMBEDDED, Nip05Policy.parse(bytes.toString(Charsets.UTF_8)))
        assertTrue(Nip05Names.isReserved("servizio"))
        assertEquals(2500L, Nip05Policy.EMBEDDED.priceFor(Tier.ONE_YEAR))
    }

    @Test fun refreshedPolicyControlsValidationReservedNamesAndPrices() {
        val wire = JsonParser.parseString(Nip05PolicyFallback.JSON).asJsonObject
        wire.addProperty("version", "online-test")
        wire.getAsJsonObject("name").addProperty("minLength", 4)
        wire.getAsJsonObject("name").getAsJsonArray("reserved").add("newreserved")
        wire.getAsJsonArray("tiers")[0].asJsonObject.addProperty("priceSat", 7777)
        val policy = requireNotNull(Nip05Policy.parse(wire.toString()))
        assertTrue(Nip05Names.isReserved("newreserved", policy))
        assertTrue(Nip05Names.validate("abc", policy) is Nip05Names.Validation.Error)
        assertEquals(7777L, policy.priceFor(Tier.ONE_YEAR))
    }

    @Test fun unsupportedAndMalformedSchemasAreRejected() {
        val root = JsonParser.parseString(Nip05PolicyFallback.JSON).asJsonObject
        root.addProperty("schemaVersion", 2)
        assertNull(Nip05Policy.parse(root.toString()))
        root.addProperty("schemaVersion", "1")
        assertNull(Nip05Policy.parse(root.toString()))
        root.addProperty("schemaVersion", 1)
        root.getAsJsonObject("name").addProperty("minLength", 4294967297L)
        assertNull(Nip05Policy.parse(root.toString()))
        assertNull(Nip05Policy.parse("broken"))
    }

    @Test fun futureTierIdsDoNotCrashOrCreateAnUnpricedChoice() {
        val root = JsonParser.parseString(Nip05PolicyFallback.JSON).asJsonObject
        root.getAsJsonArray("tiers").add(JsonParser.parseString("""{"id":"future","priceSat":8,"durationSec":100}"""))
        val policy = requireNotNull(Nip05Policy.parse(root.toString()))
        assertEquals(4, policy.tiers.size)
        assertEquals(Tier.entries, policy.knownTiers)
        root.getAsJsonArray("tiers").add(root.getAsJsonArray("tiers")[0].deepCopy())
        assertNull(Nip05Policy.parse(root.toString()))
    }
}
