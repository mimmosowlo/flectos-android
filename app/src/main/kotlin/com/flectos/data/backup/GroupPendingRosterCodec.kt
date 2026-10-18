package com.flectos.data.backup

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Room stores the candidate as TEXT; canonical backups exchange a JSON object. */
internal fun groupRowToCanonical(row: JsonObject): JsonObject = row.deepCopy().apply {
    val pending = get("pendingRoster")
    if (pending != null && pending.isJsonPrimitive && pending.asJsonPrimitive.isString) {
        val candidate = runCatching { JsonParser.parseString(pending.asString) }.getOrNull()
        if (candidate?.isJsonObject == true) add("pendingRoster", candidate) else remove("pendingRoster")
    }
}

/** Accept canonical web objects and older Android rows whose candidate was TEXT. */
internal fun groupRowToRoom(row: JsonObject): JsonObject = row.deepCopy().apply {
    val pending = get("pendingRoster")
    if (pending?.isJsonObject == true) addProperty("pendingRoster", pending.toString())
    else if (pending != null && !pending.isJsonNull && !(pending.isJsonPrimitive && pending.asJsonPrimitive.isString)) remove("pendingRoster")
}
