package com.flectos.domain.model

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Versioned wire policy. Unknown tier IDs are retained but never offered by an
 * older client; labels remain Android resources. Invoice amounts are separate.
 */
data class Nip05PolicyTier(val id: String, val priceSat: Long, val durationSec: Long?)
data class Nip05Policy(
    val version: String,
    val minLength: Int,
    val maxLength: Int,
    val pattern: String,
    val reserved: Set<String>,
    val tiers: List<Nip05PolicyTier>,
) {
    val knownTiers: List<Tier> get() = tiers.mapNotNull { Tier.fromWire(it.id) }
    fun priceFor(tier: Tier): Long? = tiers.firstOrNull { it.id == tier.wire }?.priceSat
    fun matches(name: String): Boolean = Regex(pattern).matches(name)

    companion object {
        val EMBEDDED: Nip05Policy by lazy { requireNotNull(parse(Nip05PolicyFallback.JSON)) }

        fun parse(json: String): Nip05Policy? = runCatching {
            val root = JsonParser.parseString(json).asJsonObject
            require(root.positive("schemaVersion") == 1L)
            val version = root.string("version")
            require(version.isNotEmpty() && version.length <= 80)
            val name = root.getAsJsonObject("name")
            val min = name.positive("minLength").also { require(it <= 128) }.toInt()
            val max = name.positive("maxLength").also { require(it <= 128) }.toInt()
            require(min in 1..max)
            val pattern = name.string("pattern")
            require(pattern.length <= 128 && pattern.startsWith("^") && pattern.endsWith("$"))
            Regex(pattern)
            val reserved = name.getAsJsonArray("reserved")
            require(reserved.size() <= 4096)
            val names = reserved.map {
                require(it.isJsonPrimitive && it.asJsonPrimitive.isString)
                it.asString.also { n -> require(n.matches(Regex("^[a-z0-9_-]{1,128}$"))) }
            }.toSet()
            val rawTiers = root.getAsJsonArray("tiers")
            require(rawTiers.size() in 1..32)
            val tiers = rawTiers.map {
                val obj = it.asJsonObject
                val id = obj.string("id").also { require(it.matches(Regex("^[a-z0-9_]{1,40}$"))) }
                require(obj.has("durationSec"))
                Nip05PolicyTier(id, obj.positive("priceSat"), if (obj.get("durationSec").isJsonNull) null else obj.positive("durationSec"))
            }
            require(tiers.map { it.id }.toSet().size == tiers.size)
            require(tiers.any { Tier.fromWire(it.id) != null })
            Nip05Policy(version, min, max, pattern, names, tiers)
        }.getOrNull()

        private fun JsonObject.string(key: String): String {
            val element = get(key)
            require(element != null && element.isJsonPrimitive && element.asJsonPrimitive.isString)
            return element.asString
        }
        private fun JsonObject.positive(key: String): Long {
            val element = get(key)
            require(element != null && element.isJsonPrimitive && element.asJsonPrimitive.isNumber)
            val number = element.asBigDecimal
            require(number.stripTrailingZeros().scale() <= 0 && number.signum() > 0 && number <= 9007199254740991L.toBigDecimal())
            return number.longValueExact()
        }
    }
}

enum class Nip05PolicySource { NETWORK, CACHE, EMBEDDED }
data class Nip05PolicyState(val policy: Nip05Policy, val source: Nip05PolicySource)
