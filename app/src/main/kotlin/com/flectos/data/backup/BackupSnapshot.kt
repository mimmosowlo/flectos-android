package com.flectos.data.backup

/**
 * Snapshot completo del DB locale, cifrato e caricato su Blossom. Parità con
 * `lib/backup/snapshot.ts` del web.
 *
 * Lo snapshot è un insieme di tabelle serializzate come `Map<String, List<String>>`
 * (nome tabella → lista di righe serializzate come stringa JSON). Ogni riga
 * è un'entity Room serializzata con Gson al salvataggio e deserializzata al
 * restore. I campi non presenti nella entity (es. colonne aggiunte in una
 * migration successiva) sono semplicemente assenti dalla riga — Room non li
 * vede.
 *
 * Il formato è JSON, cifrato AES-GCM con la DB-key dell'identità. La cifratura
 * usa `DriveCrypto.encryptBytes` (vedi BackupCrypto) per interoperabilità col
 * formato del Drive, byte-per-byte col web.
 *
 * `dbVersion` è la versione dello schema Room al momento del backup. Un
 * restore su uno schema più vecchio è tecnicamente possibile (Room ignora
 * colonne sconosciute) ma non testato — meglio loggare un warning se la
 * differenza è significativa.
 */
data class BackupSnapshot(
    val pubkey: String,
    val dbVersion: Int,
    val createdAt: Long,
    /**
     * Chiave: nome della tabella (es. "messages"). Valore: lista di righe,
     * ciascuna serializzata come stringa JSON. Salvare la stringa invece della
     * Map<String, JsonElement> evita di dipendere dai tipi interni di Gson e
     * rende il round-trip esplicito: serializzo con gson.toJson, deserializzo
     * con gson.fromJson(rowJson, clazz) al restore.
     */
    val tables: Map<String, List<String>>
) {
    companion object {
        /** Marker per riconoscere i blob di backup nella UI "gestisci storage". */
        const val BLOB_MIME = "application/vnd.flectos.backup"

        /** Versione del formato. 1 = prima stesura, allineata al web. */
        const val FORMAT_VERSION = 1

        /** Limite hard sulla taglia: ~32 MB. Il DB locale è tipicamente <5 MB. */
        const val MAX_BYTES = 32L * 1024L * 1024L
    }
}
