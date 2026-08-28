package com.flectos.util

/**
 * Riduce un MIME dichiarato al più vicino tipo NON attivo consentito. Porting
 * di `safeBlobMime` del web (`Sito web/flectos-web-0.1.0.e/src/lib/media/mediaCrypto.ts`).
 *
 * Il `file-type` del media viaggia nei tag del rumor kind:15, che è UNSIGNED
 * dentro il gift wrap NIP-59: NIP-44/NIP-17 danno confidenzialità + auth del
 * wrapper, NON integrità delle affermazioni del mittente. Quindi il MIME
 * dichiarato è INPUT dell'attaccante. Se il blob lo eredita, un file
 * `text/html` o `image/svg+xml` aperto come documento top-level esegue script
 * con l'origine Flectos (stored XSS: potrebbe leggere DB-key/nsec).
 *
 * Difesa alla sorgente: ogni volta che si passa un MIME "del mittente" a un
 * componente esterno (`Intent.ACTION_VIEW` in particolare) lo si riduce prima
 * a un valore inerte (`application/octet-stream`) se non è nella allowlist.
 * Tutto il resto (svg, html, xml, js…) diventa octet-stream — inerte, Android
 * lo scarica invece di renderizzarlo.
 *
 * Tre insiemi consentiti:
 * - RASTER_IMAGE: formati immagine NON attivi (svg/xml/html esclusi per
 *   costruzione).
 * - SAFE_AUDIO / SAFE_VIDEO: formati media senza vettore di script.
 * - application/pdf e text/plain: scaricati, mai renderizzati inline.
 *
 * Puro: niente dipendenze Android, esportato per unit-test puri.
 */
object SafeMime {
    private val RASTER_IMAGE = setOf(
        "png", "jpeg", "webp", "gif", "avif", "bmp"
    )
    private val SAFE_AUDIO = setOf(
        "mpeg", "mp4", "ogg", "webm", "wav", "x-wav", "aac", "flac", "3gpp", "x-m4a"
    )
    private val SAFE_VIDEO = setOf(
        "mp4", "webm", "ogg", "quicktime", "3gpp", "x-matroska"
    )
    private const val OCTET = "application/octet-stream"

    /** Riduce un MIME dichiarato al primo tipo consentito, oppure octet-stream. */
    fun sanitize(declared: String?): String {
        val norm = (declared ?: "").lowercase().substringBefore(';').trim()
        val slash = norm.indexOf('/')
        if (slash < 0) return OCTET
        val type = norm.substring(0, slash)
        val sub = norm.substring(slash + 1)
        return when (type) {
            "image" -> if (sub in RASTER_IMAGE) "image/$sub" else OCTET
            "audio" -> if (sub in SAFE_AUDIO) "audio/$sub" else OCTET
            "video" -> if (sub in SAFE_VIDEO) "video/$sub" else OCTET
            "application" -> if (sub == "pdf") norm else OCTET
            "text" -> if (sub == "plain") norm else OCTET
            else -> OCTET
        }
    }
}
