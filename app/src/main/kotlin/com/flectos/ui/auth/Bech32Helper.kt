package com.flectos.ui.auth

import com.flectos.domain.crypto.Bech32

object Bech32Helper {
    /**
     * Converte una chiave privata hex (64 char) in nsec1... (NIP-19 Bech32).
     * Lancia eccezione se [privHex] non è valido — gestita con runCatching nel caller.
     */
    fun encodeNsec(privHex: String): String {
        return Bech32.encode("nsec", privHex)
    }
}
