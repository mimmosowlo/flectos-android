package com.flectos.domain.crypto

object NpubUtils {
    fun npubShort(pubkeyHex: String): String = runCatching {
        val npub = Bech32.encode("npub", pubkeyHex)
        "${npub.take(10)}…${npub.takeLast(6)}"
    }.getOrElse { "${pubkeyHex.take(8)}…${pubkeyHex.takeLast(6)}" }

    /** npub completa (bech32); ripiega sull'hex se l'encoding fallisce. */
    fun npub(pubkeyHex: String): String = runCatching {
        Bech32.encode("npub", pubkeyHex)
    }.getOrElse { pubkeyHex }
}
