package com.flectos.data.backup

import com.flectos.domain.crypto.DriveCrypto
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cifratura/decifratura dello snapshot di backup. Usa lo schema di
 * `DriveCrypto.encryptBytes/decryptBytes` (AES-GCM-256, IV-prefix) per
 * interoperabilità byte-per-byte col web (`lib/backup/snapshot.ts`).
 *
 * La DB-key arriva dal chiamante (vedi `BackupRepository.dbKey()`): stessa
 * derivazione HKDF del Drive, stesso escrow per login remoti. Questo significa
 * che il backup è cross-device per chi usa login a chiave (la DB-key è
 * deterministica dalla nsec), e same-device per chi usa signer esterni
 * (la DB-key è generata e conservata locale). Limite documentato anche sul web.
 *
 * Il `validate` qui è solo strutturale (formato JSON, schema base presente).
 * La validazione dei singoli campi è demandata a Room all'atto del restore:
 * se una colonna è cambiata tipo tra backup e DB, Room solleva al primo insert.
 */
@Singleton
class BackupCrypto @Inject constructor(
    private val driveCrypto: DriveCrypto
) {
    /** Cifra lo snapshot serializzato (JSON). Restituisce il blob pronto per Blossom. */
    fun encrypt(json: String, dbKey: ByteArray): ByteArray {
        require(json.toByteArray(Charsets.UTF_8).size <= BackupSnapshot.MAX_BYTES) {
            "Snapshot troppo grande (>${BackupSnapshot.MAX_BYTES} byte)"
        }
        return driveCrypto.encryptBytes(json.toByteArray(Charsets.UTF_8), dbKey)
    }

    /** Decifra un blob di backup. Restituisce i byte JSON in chiaro. */
    fun decrypt(blob: ByteArray, dbKey: ByteArray): ByteArray =
        driveCrypto.decryptBytes(blob, dbKey)
}
