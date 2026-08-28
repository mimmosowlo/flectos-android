package com.flectos.domain.drive

/**
 * Puntatore al manifest del Drive: evento NIP-78 (kind:30078) addressable con
 * d-tag "flectos/drive", replaceable → l'ultimo manifest sostituisce il vecchio.
 * Content NIP-44 self-encrypted { sha256 del manifest, server Blossom,
 * prev? = riferimento al manifest immediatamente precedente }. Spec interop
 * col web (`lib/drive/pointer.ts`).
 *
 * Self-healing: il campo [prev] è una rete di sicurezza per il rollback
 * autonomo: se il manifest corrente risulta illeggibile / corrotto, il client
 * può ripiegare sul manifest precedente senza perdere lo stato. I puntatori
 * legacy (senza `prev`) sono ancora validi: il rollback semplicemente non
 * scatta.
 *
 * Anti-clobber (L4): distinguere "mai esistito" da "illegibile" è CRITICO.
 * "Mai esistito" (= `Absent`) → si può partire da vuoto. "Illegibile" (=
 * `Unreadable`) → NON trattare come vuoto: un upload successivo
 * sovrascriverebbe il puntatore reale (perdita dati). Per questo la fetch
 * del puntatore non ritorna solo `null` ma un `PointerFetch` con i 4 stati.
 */
data class ManifestRef(
    val sha256: String,
    val server: String,
)

data class DrivePointer(
    val sha256: String,
    val server: String,
    /** Riferimento al manifest immediatamente precedente (rollback). */
    val prev: ManifestRef? = null,
)

/** Stato della serializzazione: sempre lowercase per il sha256. */
fun serializeDrivePointer(p: DrivePointer): String {
    val map = linkedMapOf<String, Any>(
        "sha256" to p.sha256.lowercase(),
        "server" to p.server,
    )
    p.prev?.let { prev ->
        map["prev"] = linkedMapOf<String, Any>(
            "sha256" to prev.sha256.lowercase(),
            "server" to prev.server,
        )
    }
    // Serializzazione deterministica (Gson) per riproducibilità cross-platform.
    return com.google.gson.Gson().toJson(map)
}

private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)

/**
 * Parsing deterministico di un content di puntatore. Ritorna `null` per
 * payload malformato (sha256 non 64 hex, server vuoto, JSON invalido).
 * NON distingue "mai esistito" da "illegibile" — quello è il job del
 * `PointerFetch` (vedi doc sopra).
 */
fun parseDrivePointer(json: String): DrivePointer? {
    val o = runCatching {
        com.google.gson.Gson().fromJson(json, com.google.gson.JsonObject::class.java)
    }.getOrNull() ?: return null

    val base = parseRef(o) ?: return null
    val prev = o.get("prev")?.takeIf { !it.isJsonNull }?.let { parseRef(it.asJsonObject) }
    return if (prev != null) DrivePointer(base.sha256, base.server, prev) else DrivePointer(base.sha256, base.server)
}

private fun parseRef(o: com.google.gson.JsonObject): ManifestRef? {
    val sha = o.get("sha256")?.takeIf { !it.isJsonNull }?.asString ?: return null
    val server = o.get("server")?.takeIf { !it.isJsonNull }?.asString ?: return null
    if (!HEX64.matches(sha) || server.isBlank()) return null
    return ManifestRef(sha.lowercase(), server)
}