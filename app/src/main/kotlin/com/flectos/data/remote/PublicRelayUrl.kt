package com.flectos.data.remote

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Difesa SSRF per relay scoperti da terzi (NIP-65 / kind:10002 / kind:10050):
 * impedisce che un contatto ostile induca l'app ad aprire WebSocket verso
 * indirizzi di loopback, LAN (RFC1918), link-local, CGNAT o ULA IPv6 (A-SEC-10).
 *
 * I relay configurati manualmente dall'utente NON passano da questo filtro.
 */
object PublicRelayUrl {

    private val FORBIDDEN_HOST_SUFFIXES = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".home.arpa",
    )

    /**
     * Controllo sincrono su schema e host letterale: accetta solo `wss://` verso
     * host che non siano loopback, suffissi locali o IP letterali privati.
     */
    fun isSafePublicRelayUrl(url: String): Boolean {
        val uri = try {
            URI(url.trim())
        } catch (_: Exception) {
            return false
        }
        if (!uri.scheme.equals("wss", ignoreCase = true)) return false
        if (uri.rawUserInfo != null) return false
        val rawHost = uri.host?.trim()?.trimEnd('.')?.lowercase() ?: return false
        if (rawHost.isEmpty()) return false
        if (rawHost == "localhost" || FORBIDDEN_HOST_SUFFIXES.any { rawHost.endsWith(it) }) {
            return false
        }
        val unbracketed = if (rawHost.startsWith("[") && rawHost.endsWith("]")) {
            rawHost.substring(1, rawHost.length - 1)
        } else {
            rawHost
        }
        // Se è un IP letterale (IPv4 o IPv6), verifica subito senza DNS.
        if (isIpLiteral(unbracketed)) {
            val addr = runCatching { InetAddress.getByName(unbracketed) }.getOrNull() ?: return false
            return isPublicAddress(addr)
        }
        return true
    }

    /**
     * Verifica completa con risoluzione DNS: ogni indirizzo risolto per l'host deve
     * essere pubblicamente instradabile (chiude il DNS verso 127.0.0.1 / RFC1918).
     */
    fun resolvesToPublicIp(
        url: String,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ): Boolean {
        if (!isSafePublicRelayUrl(url)) return false
        val host = runCatching { URI(url.trim()).host?.trim()?.trimEnd('.') }.getOrNull() ?: return false
        val unbracketed = if (host.startsWith("[") && host.endsWith("]")) {
            host.substring(1, host.length - 1)
        } else {
            host
        }
        val addrs = runCatching { resolver(unbracketed) }.getOrNull() ?: return false
        return addrs.isNotEmpty() && addrs.all { isPublicAddress(it) }
    }

    fun isPublicAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        return when (addr) {
            is Inet4Address -> isPublicIpv4(addr.address)
            is Inet6Address -> isPublicIpv6(addr.address)
            else -> false
        }
    }

    private fun isPublicIpv4(b: ByteArray): Boolean {
        if (b.size != 4) return false
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        return when {
            b0 == 0 -> false                                    // 0.0.0.0/8
            b0 == 10 -> false                                   // 10.0.0.0/8 (RFC1918)
            b0 == 100 && b1 in 64..127 -> false                 // 100.64.0.0/10 (CGNAT)
            b0 == 127 -> false                                  // 127.0.0.0/8 (loopback)
            b0 == 169 && b1 == 254 -> false                     // 169.254.0.0/16 (link-local)
            b0 == 172 && b1 in 16..31 -> false                  // 172.16.0.0/12 (RFC1918)
            b0 == 192 && b1 == 0 && b2 == 0 -> false            // 192.0.0.0/24 (IETF)
            b0 == 192 && b1 == 0 && b2 == 2 -> false            // 192.0.2.0/24 (TEST-NET-1)
            b0 == 192 && b1 == 168 -> false                     // 192.168.0.0/16 (RFC1918)
            b0 == 198 && (b1 == 18 || b1 == 19) -> false        // 198.18.0.0/15 (benchmark)
            b0 == 198 && b1 == 51 && b2 == 100 -> false         // 198.51.100.0/24 (TEST-NET-2)
            b0 == 203 && b1 == 0 && b2 == 113 -> false          // 203.0.113.0/24 (TEST-NET-3)
            b0 >= 224 -> false                                  // multicast + reserved
            else -> true
        }
    }

    private fun isPublicIpv6(b: ByteArray): Boolean {
        if (b.size != 16) return false
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        val b3 = b[3].toInt() and 0xFF
        val b4 = b[4].toInt() and 0xFF
        val b5 = b[5].toInt() and 0xFF
        // Unique Local Address fc00::/7
        if ((b0 and 0xFE) == 0xFC) return false
        // Link-local fe80::/10
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false
        // 6to4 2002::/16 (embeds IPv4 and can bypass IPv4 filters)
        if (b0 == 0x20 && b1 == 0x02) return false
        // Teredo 2001::/32
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return false
        // Benchmarking 2001:2::/48
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x02 && b4 == 0x00 && b5 == 0x00) return false
        // ORCHID / ORCHIDv2 2001:10::/28, 2001:20::/28
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && ((b3 and 0xF0) == 0x10 || (b3 and 0xF0) == 0x20)) return false
        // Documentation 2001:db8::/32
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return false
        // Discard-only 0100::/64
        if (b0 == 0x01 && b1 == 0x00 && (2..7).all { b[it] == 0.toByte() }) return false
        // Local-use NAT64 0064:ff9b:1::/48
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B && b4 == 0x00 && b5 == 0x01) return false
        // IPv4-mapped ::ffff:a.b.c.d, IPv4-translated ::ffff:0:a.b.c.d, NAT64 64:ff9b::a.b.c.d
        val isV4Mapped = (0..9).all { b[it] == 0.toByte() } &&
            b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()
        val isV4Translated = (0..7).all { b[it] == 0.toByte() } &&
            b[8] == 0xFF.toByte() && b[9] == 0xFF.toByte() &&
            b[10] == 0.toByte() && b[11] == 0.toByte()
        val isNat64 = b0 == 0x00 && b1 == 0x64 &&
            b2 == 0xFF && b3 == 0x9B &&
            (4..11).all { b[it] == 0.toByte() }
        if (isV4Mapped || isV4Translated || isNat64) {
            return isPublicIpv4(b.copyOfRange(12, 16))
        }
        // IPv4-compatible ::a.b.c.d (tutti zero nei primi 12 byte)
        if ((0..11).all { b[it] == 0.toByte() }) {
            return isPublicIpv4(b.copyOfRange(12, 16))
        }
        return true
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true // IPv6
        // IPv4 decimale o numerica (es. 127.0.0.1, 2130706433, 0x7f000001)
        return host.all { it.isDigit() || it == '.' } || host.startsWith("0x")
    }
}

/**
 * Risolve [hostname] rifiutando suffissi locali e qualsiasi indirizzo non pubblico.
 */
internal fun lookupPublicIps(
    hostname: String,
    resolver: (String) -> List<InetAddress>,
): List<InetAddress> {
    val clean = hostname.trim().trimEnd('.').lowercase()
    if (clean.isEmpty() || clean == "localhost" ||
        clean.endsWith(".localhost") || clean.endsWith(".local") ||
        clean.endsWith(".internal") || clean.endsWith(".home.arpa")
    ) {
        throw java.net.UnknownHostException("Blocked non-public host")
    }
    val addrs = resolver(hostname)
    if (addrs.isEmpty() || addrs.any { !PublicRelayUrl.isPublicAddress(it) }) {
        throw java.net.UnknownHostException("Host resolves to non-public IP")
    }
    return addrs
}

/**
 * DNS OkHttp che rifiuta loopback, RFC1918, link-local, CGNAT e ULA IPv6 per
 * proteggere fetch HTTP verso URL remoti non fidati (Blossom peer, Coil, NIP-05).
 */
object PublicIpDns : okhttp3.Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        lookupPublicIps(hostname) { okhttp3.Dns.SYSTEM.lookup(it) }
}

/**
 * Segue redirect HTTP sicuri (max [maxRedirects] hop) solo per GET/HEAD e solo
 * verso URL HTTPS, rimuovendo Authorization/Cookie e forzando no-referrer.
 * Combinato con [PublicIpDns] sul client, valida l'IP pubblico a ogni hop.
 */
class HttpsSafeRedirectInterceptor(
    private val maxRedirects: Int = 3,
) : okhttp3.Interceptor {

    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        var currentRequest = chain.request()
        var response = chain.proceed(currentRequest)
        if (currentRequest.method != "GET" && currentRequest.method != "HEAD") {
            return response
        }
        var hops = 0
        while (response.code in REDIRECT_CODES) {
            val location = response.header("Location")?.trim()
            if (location.isNullOrEmpty()) return response
            hops++
            if (hops > maxRedirects) {
                response.close()
                throw java.io.IOException("Too many redirects")
            }
            val nextUrl = currentRequest.url.resolve(location)
            if (nextUrl == null || !nextUrl.isHttps) {
                response.close()
                throw java.io.IOException("Blocked non-HTTPS redirect")
            }
            response.close()
            currentRequest = currentRequest.newBuilder()
                .url(nextUrl)
                .removeHeader("Authorization")
                .removeHeader("Cookie")
                .header("Referrer-Policy", "no-referrer")
                .build()
            response = chain.proceed(currentRequest)
        }
        return response
    }

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
