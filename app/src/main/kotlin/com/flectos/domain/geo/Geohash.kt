package com.flectos.domain.geo

import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import androidx.annotation.StringRes
import com.flectos.R

/** Livello di precisione della posizione condivisa (lunghezza geohash). */
enum class Precision(val len: Int, @StringRes val labelRes: Int) {
    EXACT(9, R.string.location_precision_exact),
    APPROX(6, R.string.location_precision_approx),
    CITY(4, R.string.location_precision_city),
}

data class GeoPoint(
    val lat: Double,
    val lon: Double,
    /** Raggio d'incertezza in metri (dalla cella geohash). */
    val uncertainty: Int? = null,
    val geohash: String? = null,
)

/**
 * Geohash + geo: URI (RFC 5870) — specchio Kotlin di src/lib/geo/geohash.ts del web.
 *
 * Privacy by-design: [truncate] snappa le coordinate al centro cella PRIMA dell'invio,
 * così il dato preciso non entra mai nel messaggio quando la precisione non è EXACT.
 */
object Geohash {
    private const val BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

    fun encode(lat: Double, lon: Double, precision: Int): String {
        var idx = 0
        var bit = 0
        var evenBit = true
        val sb = StringBuilder()
        var latMin = -90.0; var latMax = 90.0
        var lonMin = -180.0; var lonMax = 180.0
        while (sb.length < precision) {
            if (evenBit) {
                val lonMid = (lonMin + lonMax) / 2
                if (lon >= lonMid) { idx = idx * 2 + 1; lonMin = lonMid } else { idx = idx * 2; lonMax = lonMid }
            } else {
                val latMid = (latMin + latMax) / 2
                if (lat >= latMid) { idx = idx * 2 + 1; latMin = latMid } else { idx = idx * 2; latMax = latMid }
            }
            evenBit = !evenBit
            if (++bit == 5) { sb.append(BASE32[idx]); bit = 0; idx = 0 }
        }
        return sb.toString()
    }

    data class Decoded(val lat: Double, val lon: Double, val latErr: Double, val lonErr: Double)

    fun decode(geohash: String): Decoded {
        var evenBit = true
        var latMin = -90.0; var latMax = 90.0
        var lonMin = -180.0; var lonMax = 180.0
        for (ch in geohash.lowercase()) {
            val cd = BASE32.indexOf(ch)
            if (cd == -1) continue
            for (n in 4 downTo 0) {
                val bitN = (cd shr n) and 1
                if (evenBit) {
                    val lonMid = (lonMin + lonMax) / 2
                    if (bitN == 1) lonMin = lonMid else lonMax = lonMid
                } else {
                    val latMid = (latMin + latMax) / 2
                    if (bitN == 1) latMin = latMid else latMax = latMid
                }
                evenBit = !evenBit
            }
        }
        return Decoded(
            lat = (latMin + latMax) / 2,
            lon = (lonMin + lonMax) / 2,
            latErr = (latMax - latMin) / 2,
            lonErr = (lonMax - lonMin) / 2,
        )
    }

    fun cellRadiusMeters(geohash: String): Int {
        val d = decode(geohash)
        val mPerDegLat = 111_320.0
        val latM = d.latErr * mPerDegLat
        val lonM = d.lonErr * mPerDegLat * cos(Math.toRadians(d.lat))
        return hypot(latM, lonM).roundToInt()
    }

    /** Tronca lat/lon alla precisione scelta (encode → decode al centro cella). */
    fun truncate(lat: Double, lon: Double, precision: Precision): GeoPoint {
        val gh = encode(lat, lon, precision.len)
        val d = decode(gh)
        return GeoPoint(lat = d.lat, lon = d.lon, uncertainty = cellRadiusMeters(gh), geohash = gh)
    }

    fun buildGeoUri(p: GeoPoint): String {
        val lat = String.format(Locale.US, "%.6f", p.lat)
        val lon = String.format(Locale.US, "%.6f", p.lon)
        val base = "geo:$lat,$lon"
        return if (p.uncertainty != null) "$base;u=${p.uncertainty}" else base
    }

    private val GEO_URI_RE = Regex(
        """geo:(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)(?:,-?\d+(?:\.\d+)?)?(?:;u=(\d+(?:\.\d+)?))?""",
        RegexOption.IGNORE_CASE
    )

    /** Estrae un geo: URI da un testo (content del messaggio). Null se assente/invalido. */
    fun parseGeoUri(text: String): GeoPoint? {
        val m = GEO_URI_RE.find(text) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180) return null
        val u = m.groupValues[3].toDoubleOrNull()?.roundToInt()
        return GeoPoint(lat, lon, u)
    }

    /** Il testo grezzo del geo: URI (per rimuoverlo dal content). */
    fun geoUriRaw(text: String): String? = GEO_URI_RE.find(text)?.value

    /** Testo del messaggio esclusa la geo: URI (l'etichetta scritta dall'utente), o null. */
    fun extractLabel(content: String): String? {
        val raw = geoUriRaw(content) ?: return null
        val label = content.replace(raw, "").removePrefix("📍").trim()
        return label.ifBlank { null }
    }
}
