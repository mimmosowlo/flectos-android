package com.flectos.data.remote

import android.content.Context
import java.io.File

internal const val RELAY_LOG_DISK_CAP = 200
private const val RELAY_LOG_FILE = "relay-diag.log"

private val INBOX_PUBKEY_PATH = Regex("/[0-9a-fA-F]{64}")
private val URL_QUERY_OR_FRAGMENT = Regex("[?#].*$")
private val EMBEDDED_WS_URL_QUERY = Regex("(wss?://[^\\s?#]+)[?#][^\\s]*", RegexOption.IGNORE_CASE)
private val SUB_HEX_SUFFIX = Regex("\\b(dm-inbox|dm-profiles|call-history|call|mute|contacts|nicknames|group-msgs|backup-ptr|nip65-prof|drive-[^-\\s]+)-[0-9a-fA-F]{8,}\\b")
private val DRIVE_NUMERIC_SUB = Regex("\\b(drive)--?\\d+\\b")

/**
 * Redacts personal identifiers (inbox pubkey paths and subscription hex suffixes)
 * and strips line/tab delimiters so persisted diagnostics never leak contacts,
 * message contents, or full pubkeys.
 */
internal fun redactRelayLog(url: String, msg: String): Pair<String, String> {
    val cleanUrl = url
        .replace('\n', ' ')
        .replace('\r', ' ')
        .replace('\t', ' ')
        .replace(URL_QUERY_OR_FRAGMENT, "")
        .replace(INBOX_PUBKEY_PATH, "/<inbox>")
        .trim()
    val cleanMsg = msg
        .replace('\n', ' ')
        .replace('\r', ' ')
        .replace('\t', ' ')
        .replace(EMBEDDED_WS_URL_QUERY, "$1")
        .replace(SUB_HEX_SUFFIX) { m -> "${m.groupValues[1]}-<redacted>" }
        .replace(DRIVE_NUMERIC_SUB) { m -> "${m.groupValues[1]}-<redacted>" }
        .trim()
    return cleanUrl to cleanMsg
}

/**
 * Small redacted ring buffer persisted in private app storage (`filesDir`) so
 * relay diagnostics survive process restarts after overnight disconnects.
 */
class RelayLogStore internal constructor(
    private val file: File,
    private val cap: Int = RELAY_LOG_DISK_CAP,
) {
    constructor(context: Context) : this(File(context.filesDir, RELAY_LOG_FILE))

    @Synchronized
    fun load(): List<RelayLogEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines(Charsets.UTF_8)
                .mapNotNull { line ->
                    val parts = line.split('\t', limit = 3)
                    if (parts.size != 3) return@mapNotNull null
                    val ts = parts[0].toLongOrNull() ?: return@mapNotNull null
                    val (u, m) = redactRelayLog(parts[1], parts[2])
                    RelayLogEntry(ts, u, m)
                }
                .takeLast(cap)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(entries: List<RelayLogEntry>) {
        val text = entries.takeLast(cap).joinToString("\n") { e ->
            val (u, m) = redactRelayLog(e.url, e.msg)
            "${e.ts}\t$u\t$m"
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
    }
}
