package com.flectos.util

import java.util.Locale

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
    const val OCTET = "application/octet-stream"

    private val VALID_MIME_RE = Regex("^[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+$")
    private val UNSAFE_FS_CHARS_RE = Regex("[:*?\"<>|]")
    private val MULTI_SPACE_RE = Regex("\\s+")
    private val WINDOWS_RESERVED_RE = Regex("^(con|prn|aux|nul|com[1-9]|lpt[1-9])$", RegexOption.IGNORE_CASE)
    private const val MAX_FILENAME_LEN = 120

    private val BIDI_CONTROLS = setOf(
        '\u00AD', '\u200B', '\u200C', '\u200D',
        '\u200E', '\u200F', '\u061C', '\u2060',
        '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
        '\u2066', '\u2067', '\u2068', '\u2069',
        '\uFEFF',
    )

    private val RISKY_EXTENSIONS = setOf(
        "exe", "msi", "msp", "bat", "cmd", "com", "scr", "pif",
        "vbs", "vbe", "js", "jse", "wsf", "wsh", "ps1", "psm1",
        "hta", "lnk", "reg", "inf", "cpl", "msc", "dll", "sys",
        "apk", "aab", "xapk", "apks", "dex", "jar",
        "sh", "bash", "zsh", "command",
        "dmg", "pkg", "app", "appimage", "deb", "rpm",
        "iso", "img", "vhd", "vhdx",
        "html", "htm", "xhtml", "mhtml", "svg", "svgz",
        "docm", "xlsm", "pptm", "dotm", "xltm", "potm", "chm",
    )

    private val RISKY_MIMES = setOf(
        "application/vnd.android.package-archive",
        "application/x-msdownload",
        "application/x-msdos-program",
        "application/x-sh",
        "application/x-csh",
        "text/html",
        "application/xhtml+xml",
        "image/svg+xml",
        "application/javascript",
        "text/javascript",
        "application/x-apple-diskimage",
        "application/x-executable",
        "application/x-dosexec",
        "application/hta",
        "application/java-archive",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.ms-excel.sheet.macroenabled.12",
        "application/vnd.ms-powerpoint.presentation.macroenabled.12",
    )

    private val FALLBACK_EXT_BY_MIME = mapOf(
        "application/pdf" to "pdf",
        "text/plain" to "txt",
        "text/csv" to "csv",
        "text/markdown" to "md",
        "application/json" to "json",
        "application/xml" to "xml",
        "text/xml" to "xml",
        "text/html" to "html",
        "application/zip" to "zip",
        "application/x-7z-compressed" to "7z",
        "application/gzip" to "gz",
        "application/x-tar" to "tar",
        "application/x-rar-compressed" to "rar",
        "application/vnd.rar" to "rar",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/epub+zip" to "epub",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "image/avif" to "avif",
        "image/bmp" to "bmp",
        "image/svg+xml" to "svg",
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "video/quicktime" to "mov",
        "video/ogg" to "ogv",
        "video/x-matroska" to "mkv",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/ogg" to "ogg",
        "audio/webm" to "webm",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/aac" to "aac",
        "audio/flac" to "flac",
    )

    /** Riduce un MIME dichiarato al primo tipo consentito, oppure octet-stream. */
    fun sanitize(declared: String?): String {
        val norm = (declared ?: "").lowercase(Locale.US).substringBefore(';').trim()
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

    /**
     * Normalizza un MIME dichiarato preservando qualsiasi tipo sintatticamente
     * valido (es. `.7z`, `.docx`, `.epub`), con fallback a `application/octet-stream`.
     */
    fun normalizeDeclared(declared: String?): String {
        val norm = (declared ?: "").lowercase(Locale.US).substringBefore(';').trim()
        if (norm.isEmpty() || norm == "*/*" || !VALID_MIME_RE.matches(norm)) return OCTET
        return norm
    }

    /**
     * Categoria di rendering derivata SOLO dall'allowlist sicura di [sanitize]:
     * `image` / `audio` / `video` solo per tipi non attivi; tutto il resto è `file`.
     */
    fun mediaCategory(declared: String?): String {
        val safe = sanitize(declared)
        return when {
            safe.startsWith("image/") -> "image"
            safe.startsWith("audio/") -> "audio"
            safe.startsWith("video/") -> "video"
            else -> "file"
        }
    }

    /** Sniff anti-markup: vero se dopo eventuale BOM UTF-8 e spazi il primo byte è '<'. */
    fun startsAsMarkup(bytes: ByteArray): Boolean {
        var i = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            i = 3
        }
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D) i++ else break
        }
        return i < bytes.size && bytes[i] == '<'.code.toByte()
    }

    /** MIME effettivo dopo la decifratura: declassa immagini che iniziano come markup. */
    fun effectiveMime(declared: String?, decryptedBytes: ByteArray): String {
        val safe = sanitize(declared)
        return if (safe.startsWith("image/") && startsAsMarkup(decryptedBytes)) OCTET else safe
    }

    /**
     * Sanitizza un nome file contro path traversal, caratteri di controllo,
     * spoofing BiDi/RTLO, dotfile, nomi riservati Windows e lunghezze eccessive.
     */
    fun sanitizeFileName(raw: String?, fallbackMime: String? = null): String {
        val lastSegment = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
        val stripped = buildString(lastSegment.length) {
            for (ch in lastSegment) {
                if (ch.isISOControl() || ch in BIDI_CONTROLS) continue
                append(ch)
            }
        }
        var cleaned = UNSAFE_FS_CHARS_RE.replace(stripped, "_")
            .replace(MULTI_SPACE_RE, " ")
            .trim()
            .trimStart('.')
            .trim()
            .trimEnd('.', ' ')
            .trim()

        if (cleaned.isEmpty()) {
            return "attachment.${fallbackExtForMime(fallbackMime)}"
        }

        if (cleaned.length > MAX_FILENAME_LEN) {
            val dot = cleaned.lastIndexOf('.')
            cleaned = if (dot > 0 && cleaned.length - dot - 1 <= 12) {
                val ext = cleaned.substring(dot)
                val base = cleaned.substring(0, MAX_FILENAME_LEN - ext.length).trimEnd()
                "${base.ifEmpty { "attachment" }}$ext"
            } else {
                cleaned.substring(0, MAX_FILENAME_LEN).trimEnd()
            }
            cleaned = cleaned.trimEnd('.', ' ').trim()
        }

        if (cleaned.isEmpty()) {
            return "attachment.${fallbackExtForMime(fallbackMime)}"
        }

        val firstDot = cleaned.indexOf('.')
        val stem = (if (firstDot > 0) cleaned.substring(0, firstDot) else cleaned).trimEnd()
        if (WINDOWS_RESERVED_RE.matches(stem)) {
            cleaned = "_$cleaned"
        }

        return cleaned.ifEmpty { "attachment.${fallbackExtForMime(fallbackMime)}" }
    }

    /**
     * Vero se l'estensione finale (dopo sanitizzazione) o il MIME normalizzato
     * appartengono a formati eseguibili, script, documenti attivi o con macro.
     */
    fun isRiskyExtension(fileName: String?, mime: String? = null): Boolean {
        val sanitized = sanitizeFileName(fileName, mime)
        val dot = sanitized.lastIndexOf('.')
        if (dot > 0 && dot < sanitized.length - 1) {
            val ext = sanitized.substring(dot + 1).lowercase(Locale.US)
            if (ext in RISKY_EXTENSIONS) return true
        }
        return normalizeDeclared(mime) in RISKY_MIMES
    }

    fun extensionBadge(fileName: String?, mime: String?): String {
        val name = (fileName ?: "").trim()
        val dot = name.lastIndexOf('.')
        if (dot > 0 && dot < name.length - 1) {
            val ext = name.substring(dot + 1).filter { it.isLetterOrDigit() }.uppercase(Locale.US)
            if (ext.length in 1..5) return ext
        }
        return fallbackExtForMime(mime).uppercase(Locale.US).take(5)
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 0L -> "0 B"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }

    private fun fallbackExtForMime(mime: String?): String =
        FALLBACK_EXT_BY_MIME[normalizeDeclared(mime)] ?: "bin"
}
