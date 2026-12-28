package com.flectos.data.repository

import com.flectos.data.remote.BlossomUploadException
import com.flectos.data.remote.BlossomUploader
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.RelayStatus
import com.flectos.domain.crypto.DriveCrypto
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.MediaCrypto
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.drive.ATTACHMENTS_FOLDER
import com.flectos.domain.drive.BlossomRetryPolicy
import com.flectos.domain.drive.ChatBlobRef
import com.flectos.domain.drive.DriveChunk
import com.flectos.domain.drive.DriveEntry
import com.flectos.domain.drive.DriveManifest
import com.flectos.domain.drive.DrivePointer
import com.flectos.domain.drive.DriveUploadException
import com.flectos.domain.drive.DriveUploadResume
import com.flectos.domain.drive.ManifestRef
import com.flectos.domain.drive.ShareDescriptor
import com.flectos.domain.drive.ShareRef
import com.flectos.domain.drive.UploadResume
import com.flectos.domain.drive.parseDrivePointer
import com.flectos.domain.drive.serializeDrivePointer
import com.flectos.domain.drive.addAttachmentEntries
import com.flectos.domain.drive.addEntry
import com.flectos.domain.drive.addShare
import com.flectos.domain.drive.emptyManifest
import com.flectos.domain.drive.expiredAttachments
import com.flectos.domain.drive.moveEntries
import com.flectos.domain.drive.moveEntry
import com.flectos.domain.drive.removeEntries
import com.flectos.domain.drive.removeEntry
import com.flectos.domain.drive.renameEntry
import com.flectos.data.local.MessageDao
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import androidx.annotation.StringRes
import com.flectos.R
import dagger.hilt.android.qualifiers.ApplicationContext

private const val DRIVE_BLOSSOM_SERVER = "https://flectos.com/blossom"
private const val CHUNK_SIZE = 32 * 1024 * 1024 // 32 MiB (< cap per-blob 100 MiB del server)
private const val POINTER_KIND = 30078
private const val POINTER_D = "flectos/drive"
private const val ESCROW_D = "flectos/dbkey" // escrow della DB-key per signer remoti
private val HEX64 = Regex("^[0-9a-f]{64}$")

// DrivePointer + ManifestRef spostati in `domain.drive.DrivePointer` (modulo puro,
// spec 1:1 col web `lib/drive/pointer.ts`, parità interop cross-platform).

/**
 * Esito del caricamento del manifest, parità web `PointerFetch`.
 *
 * Distinguere i quattro stati `Absent` / `Unreadable` / `Offline` da `Ok` /
 * `Error` è CRITICO per l'anti-clobber (L4):
 *  - `Absent` = Drive mai esistito (nessun evento puntatore sui relay).
 *    → si può partire da vuoto.
 *  - `Unreadable` = puntatore presente ma non decifrabile/parsabile.
 *    → NON trattare come vuoto: un upload successivo sovrascriverebbe il
 *    puntatore reale (perdita dati).
 *  - `Offline` = relay non raggiungibili / nessun relay configurato.
 *    → riprova; non è un errore logico.
 *  - `Error` = vero errore (DB-key mancante, manifest corrotto post-decrypt).
 */
sealed interface ManifestLoad {
    data class Ok(val manifest: DriveManifest, val sha: String?, val prev: ManifestRef?) : ManifestLoad
    data object Absent : ManifestLoad
    data object Unreadable : ManifestLoad
    data object Offline : ManifestLoad
    /**
     * Il motivo, come RISORSA: lo mostrano la schermata Drive e la pulizia
     * dello storage, e il livello dati non ha un `Context` per risolverlo.
     * Vedi `JoinResult.Error`, dove la stessa scelta e' stata presa prima.
     */
    data class Error(@StringRes val messageRes: Int) : ManifestLoad
}

/** Esito della sola fetch del puntatore (prima del download/decrypt del blob). */
sealed interface PointerFetch {
    data class Ok(val pointer: DrivePointer) : PointerFetch
    data object Absent : PointerFetch
    data object Unreadable : PointerFetch
    data object Offline : PointerFetch
}

/**
 * Drive cifrato (Fase Drive), INTEROPERABILE col web. Il manifest è un blob Blossom
 * cifrato con la DB-key; un pointer NIP-78 (kind:30078 d=flectos/drive) indica il
 * manifest corrente. I file sono spezzati in chunk da 32 MiB, ciascuno cifrato con
 * una chiave per-file e caricato come blob Blossom (indirizzato per SHA-256).
 *
 * DB-key: login a chiave → HKDF deterministica; signer esterni (Amber/NIP-46) →
 * escrow sui relay (kind:30078 d=flectos/dbkey), come il web.
 */
@Singleton
class DriveRepository @Inject constructor(
    // Serve a UNA cosa: comporre il nome di un allegato indicizzato. Vedi
    // `attachmentName` per il perche' quella frase non puo' stare qui.
    @ApplicationContext private val context: android.content.Context,
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val blossomUploader: BlossomUploader,
    private val mediaCrypto: MediaCrypto,
    private val driveCrypto: DriveCrypto,
    private val gson: Gson,
    private val messageDao: MessageDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Upload interrotti e riprendibili, per impronta del file.
     *
     * In memoria e per la sessione dell'app: la chiave del file è ciò che rende
     * riusabili i chunk già caricati, e persisterla vorrebbe dire tenere una
     * chiave di decifratura su disco e gestirne la pulizia. Chi chiude l'app
     * riparte da capo, ed è una scelta dichiarata.
     *
     * CONSEGUENZA DA CONOSCERE: se l'utente abbandona un upload riprendibile, i
     * chunk già caricati restano su Blossom senza che nessuno li riferisca, e
     * consumano quota. Non è un buco silenzioso — sono visibili e cancellabili da
     * Impostazioni → Libera spazio — e un guasto DEFINITIVO li elimina subito. Il
     * caso che resta è «rete caduta e app chiusa», che è esattamente quello in cui
     * l'utente vuole riprovare quando torna.
     */
    private val resumeByFile = java.util.concurrent.ConcurrentHashMap<String, UploadResume>()

    // DB-key risolta (per non ri-prompt il signer): valida per la pubkey corrente.
    @Volatile private var cachedKey: ByteArray? = null
    @Volatile private var cachedFor: String? = null

    /**
     * DB-key LEGACY (pre-convergenza), mantenuta per il backup (`BackupRepository`):
     *  - login a chiave (nsec): HKDF deterministica (identica al web).
     *  - signer esterno (Amber/NIP-46): dall'escrow (locale → relay → seed sicuro),
     *    come il web. Cachata in memoria e persistita (hex) hardware-backed.
     *
     * Il DRIVE usa invece [driveDbKey] (chiave canonica escrow-first, identica
     * per tutti i metodi di login — vedi blocco "Convergenza" più sotto). Il
     * seed di resolveRemoteDbKey è drive-aware (seedEscrow): non genera mai un
     * escrow random se esiste già un Drive con chiave non conoscibile.
     */
    suspend fun dbKey(): ByteArray? {
        val pub = keyManager.getPublicKeyHex() ?: return null
        cachedKey?.let { if (cachedFor == pub) return it }
        val key = keyManager.getPrivateKeyHex()?.let { driveCrypto.deriveDbKey(it) }
            ?: resolveRemoteDbKey(pub)
        if (key != null) { cachedKey = key; cachedFor = pub }
        return key
    }

    private suspend fun resolveRemoteDbKey(pub: String): ByteArray? {
        // 1) copia locale (nessun round-trip col signer).
        keyManager.getDriveDbKeyHex(pub)?.let { if (HEX64.matches(it)) return hexToBytes(it) }
        // 2) escrow sui relay: decifrabile solo dal nostro signer. Se il web l'ha già
        //    creato, otteniamo la STESSA chiave → stesso Drive.
        when (val fr = fetchLatestContent(ESCROW_D)) {
            is FetchResult.Ok -> {
                val hex = runCatching { nip17.nip44DecryptSelfAny(fr.content) }.getOrNull()?.trim()?.lowercase()
                if (hex != null && HEX64.matches(hex)) {
                    keyManager.setDriveDbKeyHex(pub, hex)
                    return hexToBytes(hex)
                }
            }
            FetchResult.EoseReached -> {
                // Il relay ha confermato (EOSE) senza escrow: nessuna copia
                // esiste → si puo' generare una chiave nuova (path 3 sotto).
            }
            FetchResult.Timeout -> {
                // NON confermato: EOSE non arrivato (relay lenti/offline).
                // Generare QUI una chiave nuova e pubblicare un escrow
                // sovrascriverebbe un escrow reale non ancora fetchato — 30078
                // e' replaceable, la versione nuova (created_at maggiore) vince e
                // OMBREGGIA la chiave vera: il Drive esistente diventerebbe
                // inaccessibile per sempre. Abortiamo: dbKey() torna null,
                // loadManifest da' Error, l'utente riprova quando e' online.
                return null
            }
        }
        // 3) nessuna copia CONFERMATA (Ok con hex non valido, o EoseReached senza
        //    escrow): seeding SICURO (drive-aware). Non più generazione cieca
        //    random: se un Drive esiste già (es. scritto in HKDF da un login
        //    locale) generare un escrow random ne ombreggerebbe la chiave,
        //    rendendolo illeggibile. seedEscrow(pub, null) = path remoto: random
        //    solo se il Drive non esiste, altrimenti abort (ritorna null).
        return seedEscrow(pub, null)
    }

    // ── Convergenza della DB-key del Drive (parità web `driveDbKey.ts`) ────────
    // La DB-key del Drive è UNA per identità, usata da OGNI metodo di login in
    // lettura e scrittura: la chiave in ESCROW (kind:30078 d=flectos/dbkey).
    // Prima della convergenza: login locali → HKDF, login remoti → escrow random;
    // i due Drive erano illeggibili l'uno per l'altro e la scrittura sovrascriveva
    // il puntatore (replaceable) → il Drive "spariva" cambiando metodo di login.
    // Regola (IDENTICA al web, deve restare allineata):
    //  1. escrow presente → adotta quella chiave (ogni login la decifra NIP-44 self);
    //  2. escrow ASSENTE (EOSE provato):
    //     - login locale → seed col valore HKDF (preserva il Drive HKDF esistente
    //       senza re-encrypt: l'escrow ora contiene la chiave giusta);
    //     - login remoto → seed random SOLO se nessun Drive esiste (se esiste, la
    //       sua chiave è inconoscibile per il remoto: generare la ombreggerebbe);
    //  3. escrow IRRAGGIUNGIBILE (Timeout): MAI pubblicare (stesso invariante di
    //     resolveRemoteDbKey: un escrow nuovo ombreggia quello reale non visto),
    //     fallback in sola lettura alla copia locale/HKDF, SENZA cacharlo;
    //  4. conflitto (escrow presente ma manifest corrente non decifrabile con
    //     essa): il puntatore corrente è autorevole; prova le candidate sul blob
    //     corrente, adotta la vincente e ripubblica l'escrow col suo valore.

    // Cache separata da cachedKey/cachedFor (che resta per dbKey()/backup): in
    // caso di conflitto la chiave convergita può differire da quella legacy.
    @Volatile private var driveKeyCache: ByteArray? = null
    @Volatile private var driveKeyFor: String? = null

    /** DB-key CANONICA del Drive (escrow-first, tutti i metodi di login).
     *  Parità web `driveDbKey.ts:resolveDriveDbKey`. */
    suspend fun driveDbKey(): ByteArray? {
        val pub = keyManager.getPublicKeyHex() ?: return null
        driveKeyCache?.let { if (driveKeyFor == pub) return it }
        // NB: il caching lo fanno le SOLE branche canoniche di resolveConvergedDbKey
        // (escrow-Ok / seed / convergenza), NON qui: il fallback in sola lettura su
        // Timeout (relay irraggiungibili) NON va cachato, altrimenti un primo
        // accesso offline fisserebbe la HKDF per tutta la sessione e le scritture
        // ombreggerebbero un eventuale Drive-escrow. Appena la rete torna, la
        // prossima operazione rifa' la convergenza vera.
        return resolveConvergedDbKey(pub)
    }

    private fun cacheDriveKey(pub: String, key: ByteArray) {
        driveKeyCache = key
        driveKeyFor = pub
    }

    private suspend fun resolveConvergedDbKey(pub: String): ByteArray? {
        val priv = keyManager.getPrivateKeyHex() // null per Amber/NIP-46
        return when (val esc = fetchLatestContent(ESCROW_D)) {
            is FetchResult.Ok -> {
                val hex = runCatching { nip17.nip44DecryptSelfAny(esc.content) }
                    .getOrNull()?.trim()?.lowercase()
                if (hex != null && HEX64.matches(hex)) {
                    keyManager.setDriveDbKeyHex(pub, hex)
                    val bytes = hexToBytes(hex)
                    cacheDriveKey(pub, bytes)
                    bytes
                } else {
                    // Escrow presente ma illeggibile o non allineato al manifest
                    // corrente: il puntatore è autorevole (regola 4).
                    convergeFromCurrentPointer(pub)
                }
            }
            FetchResult.EoseReached -> seedEscrow(pub, priv)
            FetchResult.Timeout -> {
                // Irraggiungibile: MAI pubblicare. Fallback in sola lettura:
                // copia locale, poi HKDF per i login locali. NON cachato in
                // driveKeyCache: appena la rete torna la prossima operazione
                // deve rifare la convergenza vera.
                keyManager.getDriveDbKeyHex(pub)?.takeIf { HEX64.matches(it) }?.let { hexToBytes(it) }
                    ?: priv?.let { driveCrypto.deriveDbKey(it) }
            }
        }
    }

    /** Seed dell'escrow su assenza PROVATA (EOSE dai relay). Ritorna la chiave
     *  adottata, o null se non è sicuro generare (regola 2, caso remoto). */
    private suspend fun seedEscrow(pub: String, priv: String?): ByteArray? {
        val hex: String
        if (priv != null) {
            // Login locale: HKDF. Preserva l'eventuale Drive HKDF esistente senza
            // re-encrypt; se il Drive non esiste è comunque la scelta giusta
            // (deterministica, auto-recuperabile anche perdendo l'escrow).
            val hkdf = driveCrypto.deriveDbKey(priv)
            hex = hkdf.joinToString("") { "%02x".format(it) }
        } else {
            // Login remoto: random SOLO se il Drive non esiste affatto. Se il
            // puntatore esiste (Ok/Unreadable) o lo stato è incerto (Offline),
            // la chiave corrente è inconoscibile per questo login → generare la
            // ombreggerebbe. Abort, come resolveRemoteDbKey su Timeout.
            when (fetchPointer()) {
                PointerFetch.Absent -> Unit
                else -> return null
            }
            hex = randomHex32()
        }
        val ct = runCatching { nip17.nip44EncryptSelfAny(hex) }.getOrNull() ?: return null
        publishEscrow(ct)
        keyManager.setDriveDbKeyHex(pub, hex)
        val bytes = hexToBytes(hex)
        cacheDriveKey(pub, bytes)
        return bytes
    }

    /** Regola 4 (conflitto): il puntatore corrente è autorevole. Scarica il blob
     *  corrente, prova le chiavi candidate, adotta la vincente e ripubblica
     *  l'escrow col suo valore (idempotente, best-effort). */
    private suspend fun convergeFromCurrentPointer(pub: String): ByteArray? {
        val ptr = when (val pf = fetchPointer()) {
            is PointerFetch.Ok -> pf.pointer
            else -> return null
        }
        val blob = runCatching {
            blossomUploader.download("${ptr.server.trimEnd('/')}/${ptr.sha256}")
        }.getOrNull() ?: return null
        for (key in candidateDbKeys(pub)) {
            val deciphers = runCatching {
                val plain = driveCrypto.decryptBytes(blob, key)
                gson.fromJson(String(plain, Charsets.UTF_8), DriveManifest::class.java) != null
            }.getOrDefault(false)
            if (!deciphers) continue
            val hex = key.joinToString("") { "%02x".format(it) }
            runCatching { publishEscrow(nip17.nip44EncryptSelfAny(hex)) }
            keyManager.setDriveDbKeyHex(pub, hex)
            cacheDriveKey(pub, key)
            return key
        }
        return null
    }

    /**
     * DB-key candidate per il recovery (parità web `recovery.ts:candidateDbKeys`).
     * READ-ONLY: NON tocca lo store cifrato, NON pubblica escrow. Serve solo a
     * `recoverManifest` per tentare la decifratura del blob manifest con
     * chiavi passate (blob at-rest locale + escrow sui relay).
     *
     * Perché serve: un cambio di metodo di login (es. passkey → bunker NIP-46,
     * o viceversa) può aver prodotto una DB-key diversa da quella corrente.
     * Se la DB-key corrente non decifra il manifest ma una precedente sì,
     * il recovery è l'unico modo di non perdere lo stato (altrimenti il
     * Drive è inaccessibile finché l'utente non ricorda di aver avuto
     * un altro metodo di login).
     *
     * NOTA: il blob at-rest locale è cifrato con la Keystore AES-GCM
     * dell'identità corrente (chiave legata al device, non alla privkey
     * Nostr). Dopo un logout + re-login della stessa identità è ancora
     * disponibile; dopo un cambio device no (e va recuperato dall'escrow).
     */
    private suspend fun candidateDbKeys(pubkey: String): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        // 1) blob at-rest locale (più veloce, niente round-trip).
        keyManager.getDriveDbKeyHex(pubkey)?.let { hex ->
            if (HEX64.matches(hex)) {
                runCatching { out.add(hexToBytes(hex)) }
            }
        }
        // 1b) HKDF (solo login locali, privkey disponibile): un Drive scritto
        //     PRIMA della convergenza da un login locale è cifrato con questa
        //     chiave. Serve alla regola 4 (conflitto escrow↔HKDF) e al recovery.
        keyManager.getPrivateKeyHex()?.let { priv ->
            runCatching { out.add(driveCrypto.deriveDbKey(priv)) }
        }
        // 2) escrow sui relay: serve la privkey corrente per decifrare
        //    (NIP-44 self-encrypt). Se la sessione corrente non ce l'ha
        //    (es. passkey senza PRF), la NIP-44 fallisce e lo skippiamo.
        // Nota: EOSE-aware (commit f215b81 + questo task) — accettiamo
        // anche EoseReached come "ho chiesto, niente è arrivato" (recovery
        // userà la prima candidata, blob at-rest locale).
        runCatching {
            when (val fr = fetchLatestContent(ESCROW_D)) {
                is FetchResult.Ok -> {
                    val hex = runCatching { nip17.nip44DecryptSelfAny(fr.content) }
                        .getOrNull()?.trim()?.lowercase()
                    if (hex != null && HEX64.matches(hex)) {
                        runCatching { out.add(hexToBytes(hex)) }
                    }
                }
                FetchResult.EoseReached, FetchResult.Timeout -> {
                    // Nessun escrow o relay lenti: il blob at-rest locale
                    // (path 1) è l'unica candidata. Skip.
                }
            }
        }
        return out
    }

    /**
     * Tenta di decifrare il manifest corrente con DB-key passate (blob at-rest
     * locale + escrow sui relay). Parità web `recovery.ts:recoverManifest`.
     *
     * Caso d'uso: cambio di metodo di login che ha cambiato la DB-key corrente,
     * e il puntatore Drive (kind:30078 d=flectos/drive) si decifra ma il
     * blob del manifest no → `loadManifest` ritorna `ManifestLoad.Unreadable`.
     * In quel caso il chiamante può invocare `recoverManifest(pubkey)` e, se
     * trova una chiave candidata funzionante, ottenere il manifest.
     *
     * Ritorna il manifest decifrato, o null se nessuna candidata funziona.
     * Side-effect (convergenza, regola 4): la chiave vincente viene adottata —
     * cachata in locale, resa chiave attiva del Drive e RIPUBBLICATA come escrow,
     * così ogni metodo di login converge sulla stessa chiave. La ripubblicazione
     * è idempotente se l'escrow coincide già con la vincente.
     */
    suspend fun recoverManifest(pubkey: String): DriveManifest? {
        val ptr = when (val pf = fetchPointer()) {
            is PointerFetch.Ok -> pf.pointer
            else -> return null  // Absent/Unreadable/Offline: niente da recuperare
        }
        val blob = runCatching {
            blossomUploader.download("${ptr.server.trimEnd('/')}/${ptr.sha256}")
        }.getOrNull() ?: return null
        for (key in candidateDbKeys(pubkey)) {
            val plain = runCatching { driveCrypto.decryptBytes(blob, key) }.getOrNull() ?: continue
            val m = runCatching {
                gson.fromJson(String(plain, Charsets.UTF_8), DriveManifest::class.java)
            }.getOrNull() ?: continue
            // Trovata: adotta la chiave e convergi l'escrow sul suo valore.
            val hex = key.joinToString("") { "%02x".format(it) }
            keyManager.setDriveDbKeyHex(pubkey, hex)
            runCatching { publishEscrow(nip17.nip44EncryptSelfAny(hex)) }
            driveKeyCache = key
            driveKeyFor = pubkey
            return m
        }
        return null
    }

    suspend fun loadManifest(): ManifestLoad = withContext(Dispatchers.IO) {
        // DB-key CANONICA (escrow-first, tutti i login) — non la dbKey() legacy
        // che diverge tra metodi di login (vedi resolveConvergedDbKey).
        val key = driveDbKey() ?: return@withContext ManifestLoad.Error(R.string.drive_error_no_key)
        val pub = keyManager.getPublicKeyHex() ?: return@withContext ManifestLoad.Error(R.string.drive_error_no_pubkey)
        // La fetch del puntatore distingue 4 stati (anti-clobber L4): se il
        // puntatore è presente ma non decifrabile, NON partiamo da vuoto.
        when (val pf = fetchPointer()) {
            is PointerFetch.Absent -> ManifestLoad.Ok(emptyManifest(), null, null)
            is PointerFetch.Offline -> ManifestLoad.Offline
            // Puntatore presente ma non decifrabile: NON possiamo sapere lo
            // sha del manifest → niente recovery possibile. L'utente vede
            // errore esplicito (NON Drive vuoto, anti-clobber).
            is PointerFetch.Unreadable -> ManifestLoad.Unreadable
            is PointerFetch.Ok -> {
                val ptr = pf.pointer
                val blob = runCatching { blossomUploader.download("${ptr.server.trimEnd('/')}/${ptr.sha256}") }.getOrNull()
                    ?: return@withContext ManifestLoad.Error(R.string.drive_error_download)
                val plain = runCatching { driveCrypto.decryptBytes(blob, key) }.getOrNull()
                    ?: run {
                        // Decrypt fallito con la DB-key corrente. Probabile cambio
                        // di metodo di login: prova le DB-key passate (blob at-rest
                        // locale + escrow sui relay). Se trovata, cacha e ritorna.
                        val recovered = recoverManifest(pub)
                            ?: return@withContext ManifestLoad.Error(R.string.drive_error_decrypt)
                        // Recupero OK: recuperiamo sha/prev dal puntatore (già Ok).
                        return@withContext ManifestLoad.Ok(recovered, ptr.sha256, ptr.prev)
                    }
                val m = runCatching { gson.fromJson(String(plain, Charsets.UTF_8), DriveManifest::class.java) }.getOrNull()
                    ?: return@withContext ManifestLoad.Error(R.string.drive_error_corrupt)
                ManifestLoad.Ok(m, ptr.sha256, ptr.prev)
            }
        }
    }

    /**
     * Verify-before-commit (audit §4, parità web `driveService.ts`).
     *
     * Pubblica il nuovo blob, poi un nuovo puntatore che include il `prev` =
     * puntatore precedente. Dopo la publish, rifetcha il puntatore e verifica
     * che il sha256 ritornato corrisponda al nuovo sha256. Se un altro client
     * ha sovrascritto il puntatore nel frattempo (clobber cross-device), il
     * nostro puntatore NON è quello corrente → rollback: ripubblichiamo il
     * vecchio puntatore per ripristinare lo stato coerente.
     *
     * Trade-off: due round-trip extra in caso di successo, una publish extra
     * in caso di clobber. Il costo è accettabile rispetto al rischio di
     * sovrascrivere inconsapevolmente lo stato di un altro device.
     */
    suspend fun saveManifest(m: DriveManifest) = withContext(Dispatchers.IO) {
        // Scrive SEMPRE con la chiave canonica (escrow): è l'unica che ogni metodo
        // di login può risolvere → il manifest resta leggibile cross-login/device.
        val key = driveDbKey() ?: throw IllegalStateException("Il Drive richiede il login a chiave.")
        val json = gson.toJson(m)
        val blob = driveCrypto.encryptBytes(json.toByteArray(Charsets.UTF_8), key)
        val sha = mediaCrypto.sha256Hex(blob)
        // 1) Pubblica il nuovo blob.
        blossomUploader.upload(blob, DRIVE_BLOSSOM_SERVER)
        // 2) Recupera il puntatore corrente (per il campo prev).
        val prevRef: ManifestRef? = when (val pf = fetchPointer()) {
            is PointerFetch.Ok -> ManifestRef(pf.pointer.sha256, pf.pointer.server)
            else -> null  // Absent/Unreadable/Offline: niente prev, il nuovo diventa baseline.
        }
        // 3) Pubblica il nuovo puntatore con prev = corrente.
        publishPointer(DrivePointer(sha, DRIVE_BLOSSOM_SERVER, prevRef))
        // 4) Verify-before-commit: aspetta la propagazione e rifetcha. Deve
        //    CONFERMARE che il puntatore corrente sia IL NOSTRO sha — non basta
        //    "nessun altro sha" (anti-clobber), perche' publishPointer e'
        //    fire-and-forget e sotto un signer esterno (Amber/NIP-46) la firma +
        //    publish possono NON atterrare senza lanciare: in quel caso il
        //    manifest in memoria mostra il file ma il puntatore reale non punta a
        //    lui, e alla riapertura il file "sparisce". Meglio un errore visibile
        //    (l'utente riprova) di una perdita silenziosa.
        delay(500)
        when (val verify = fetchPointer()) {
            is PointerFetch.Ok -> {
                if (verify.pointer.sha256 != sha) {
                    // Clobber: un ALTRO client ha scritto un puntatore diverso.
                    // Ripristiniamo il suo (vincente) e segnaliamo. Il blob
                    // appena caricato resta orfano (lo purga "Libera spazio").
                    publishPointer(verify.pointer)
                    throw IllegalStateException("Puntatore clobberato durante saveManifest: rollback eseguito.")
                }
                // verify.pointer.sha256 == sha → publish confermato, salvataggio OK.
            }
            else -> {
                // Absent/Unreadable/Offline: il NOSTRO publish non risulta il
                // puntatore corrente. Non e' atterrato (relay non connesso, OK non
                // ricevuto, evento droppato) o non e' ancora propagato. Non
                // dichiariamo un successo che perderebbe il file in silenzio.
                throw IllegalStateException("Salvataggio del Drive non confermato: il puntatore non e' propagato ai relay. Riprova quando la connessione e' stabile.")
            }
        }
    }

    /**
     * Carica un file spezzandolo in chunk (memoria ~ un chunk alla volta): ogni chunk
     * è cifrato con la chiave per-file e caricato su Blossom. Poi salva il manifest.
     *
     * ── Attesa, ritentativi e ripresa ────────────────────────────────────────
     *
     * Un file da 1,55 GB sono ~50 chunk: un guasto di rete al trentesimo non deve
     * buttare via i primi ventinove. Quindi:
     *
     *  - un guasto transitorio (rete caduta, 5xx, 429) si ritenta sullo STESSO
     *    chunk, aspettando quanto chiede il server (`Retry-After`) — vedi
     *    [BlossomRetryPolicy];
     *  - se l'attesa è troppo lunga, o i tentativi finiscono, l'errore esce
     *    marcato [DriveUploadException.riprendibile] e lo stato resta in memoria:
     *    il prossimo tentativo riusa la STESSA chiave e salta i chunk già
     *    caricati. Rigenerare la chiave renderebbe i chunk vecchi illeggibili,
     *    che è il difetto che la ripresa esiste per non avere;
     *  - un guasto definitivo (402 quota, 413 troppo grande, stream troncato) non
     *    si ritenta e i chunk caricati in questo tentativo si ELIMINANO. È
     *    un'eccezione voluta alla regola «gli orfani si liberano con Libera
     *    spazio»: qui il file non è mai esistito, e lasciare 1 GB di blob
     *    silenziosamente a consumare quota è il tipo di difetto che l'utente
     *    scopre solo quando lo spazio finisce.
     *
     * [lastModified] entra nell'impronta della ripresa: due file con lo stesso
     * nome e la stessa dimensione devono potersi distinguere.
     */
    suspend fun uploadFile(
        input: InputStream,
        fileSize: Long,
        name: String,
        mime: String,
        folder: String,
        current: DriveManifest,
        lastModified: Long = 0L,
        onProgress: (done: Int, total: Int, attesaSec: Long?) -> Unit,
    ): DriveManifest = withContext(Dispatchers.IO) {
        val ins: InputStream
        val testaSha: String
        var ripresa: UploadResume? = null
        val impronta: String
        val total: Int
        try {
            driveDbKey() ?: throw IllegalStateException("Il Drive richiede il login a chiave.")
            if (fileSize < 0L) {
                throw DriveUploadException("Invalid file size.", riprendibile = false)
            }
            if (fileSize > 10L * 1024 * 1024 * 1024) {
                throw DriveUploadException("File exceeds 10 GiB limit.", riprendibile = false)
            }
            impronta = DriveUploadResume.impronta(name, fileSize, lastModified)
            total = maxOf(1, ((fileSize + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt())
            // mark/reset serve a leggere la testa del file SENZA consumarla: senza,
            // verificare l'impronta sposterebbe lo stream e il primo chunk perderebbe
            // i primi 64 KiB. Non tutti gli stream di ContentResolver supportano mark:
            // il BufferedInputStream lo aggiunge.
            ins = if (input.markSupported()) input else java.io.BufferedInputStream(input, DriveUploadResume.TESTA_BYTE * 2)
            testaSha = testaDi(ins, fileSize)
            ripresa = resumeSalvato(impronta, total, testaSha)
        } catch (e: Throwable) {
            runCatching { input.close() }
            throw e
        }
        if (ripresa == null) resumeByFile.remove(impronta)

        val fileKey = ripresa?.fileKey ?: driveCrypto.generateFileKey()
        val chunks = ArrayList<DriveChunk>(total)
        // Sha caricati in QUESTO tentativo: se il guasto è definitivo vanno
        // eliminati, e i chunk ripresi da un tentativo precedente no (quelli li
        // tiene in vita lo stato di ripresa, o sono già nel manifest).
        val nuovi = mutableListOf<String>()

        try {
            ins.use { stream ->
                if (ripresa != null) {
                    chunks.addAll(ripresa.chunks)
                    saltaEsattamente(stream, DriveUploadResume.byteDaSaltare(CHUNK_SIZE, chunks.size))
                }
                var idx = chunks.size
                onProgress(idx, total, null)
                while (idx < total) {
                    val atteso = DriveUploadResume.dimensioneChunk(idx, fileSize, CHUNK_SIZE)
                    val buf = ByteArray(atteso)
                    val n = readFully(stream, buf)
                    // Un file troncato o sostituito a metà: prima si usciva dal
                    // ciclo e si salvava un manifest che dichiarava la dimensione
                    // piena con meno chunk, cioè un file che al download risulta
                    // corrotto. Meglio un errore chiaro adesso.
                    if (n != atteso) {
                        throw DriveUploadException(
                            "File cambiato o troncato durante il caricamento ($n byte invece di $atteso)",
                            riprendibile = false,
                        )
                    }
                    val enc = driveCrypto.encryptBytes(buf, fileKey)
                    val sha = mediaCrypto.sha256Hex(enc)
                    caricaChunkConAttesa(enc) { attesaSec -> onProgress(idx, total, attesaSec) }
                    nuovi.add(sha)
                    chunks.add(DriveChunk(sha, enc.size.toLong()))
                    idx++
                    onProgress(idx, total, null)
                }
            }
        } catch (e: Throwable) {
            val transitorio = e is BlossomUploadException && (e.status == null || e.status == 429 || e.status >= 500)
            if (transitorio) {
                // La chiave e i chunk restano: il prossimo tentativo riprende da qui.
                resumeByFile[impronta] = UploadResume(fileKey, total, chunks.toList(), testaSha)
                throw DriveUploadException(e.message ?: "rete non raggiungibile", riprendibile = true)
            }
            resumeByFile.remove(impronta)
            // Best-effort: chi legge sta già gestendo un guasto più grave, e una
            // cancellazione mancata non deve nasconderlo.
            nuovi.forEach { sha -> runCatching { blossomUploader.delete(sha, DRIVE_BLOSSOM_SERVER) } }
            if (e is DriveUploadException) throw e
            throw DriveUploadException(e.message ?: "caricamento non riuscito", riprendibile = false)
        }

        val entry = DriveEntry(
            id = UUID.randomUUID().toString(),
            name = name,
            folder = folder,
            size = fileSize,
            mime = mime,
            createdAt = System.currentTimeMillis() / 1000,
            key = driveCrypto.keyToB64(fileKey),
            chunks = chunks,
        )
        val updated = current.addEntry(entry)
        saveManifest(updated)
        // Solo ORA lo stato di ripresa non serve più: i chunk sono nel manifest.
        resumeByFile.remove(impronta)
        updated
    }

    /** Lo stato di ripresa salvato, se è utilizzabile per questo upload. */
    private fun resumeSalvato(impronta: String, total: Int, testaSha: String): UploadResume? {
        val salvato = resumeByFile[impronta] ?: return null
        return if (DriveUploadResume.riprendibile(salvato, total, testaSha)) salvato else null
    }

    /**
     * Sha dei primi 64 KiB, letti e "rimessi" nello stream (mark/reset).
     *
     * Se lo stream non torna indietro si restituisce stringa vuota: l'upload
     * prosegue (meglio che perdere 64 KiB di file), ma la RIPRESA si disabilita —
     * `DriveUploadResume.riprendibile` rifiuta una testa non verificata. Fidarsi
     * della sola geometria in quel caso significherebbe poter incrociare due file
     * con lo stesso nome, dimensione e data.
     */
    private fun testaDi(ins: InputStream, fileSize: Long): String {
        val quanti = minOf(DriveUploadResume.TESTA_BYTE.toLong(), fileSize).toInt()
        if (quanti <= 0) return mediaCrypto.sha256Hex(ByteArray(0))
        if (!ins.markSupported()) return ""
        ins.mark(quanti)
        val buf = ByteArray(quanti)
        val n = readFully(ins, buf)
        ins.reset()
        return mediaCrypto.sha256Hex(if (n == quanti) buf else buf.copyOf(n))
    }

    /** Salta [quanti] byte, o lancia: uno stream corto qui significa file cambiato. */
    private fun saltaEsattamente(ins: InputStream, quanti: Long) {
        var rimasti = quanti
        while (rimasti > 0) {
            val saltati = ins.skip(rimasti)
            if (saltati <= 0) {
                // `skip` può restituire 0 anche senza EOF: si prova a leggere un
                // byte, e solo il -1 dice che il file è finito prima del previsto.
                if (ins.read() < 0) {
                    throw DriveUploadException("File più corto del previsto: ripresa non possibile", riprendibile = false)
                }
                rimasti--
                continue
            }
            rimasti -= saltati
        }
    }

    /**
     * Carica un chunk, aspettando quando il guasto è transitorio.
     *
     * L'attesa è quella decisa da [BlossomRetryPolicy], e viene riportata alla UI
     * mentre è in corso: una barra ferma senza spiegazione è la cosa che fa
     * sembrare rotta un'app che sta solo aspettando.
     */
    private suspend fun caricaChunkConAttesa(enc: ByteArray, onAttesa: (Long) -> Unit) {
        var tentativo = 1
        while (true) {
            try {
                blossomUploader.upload(enc, DRIVE_BLOSSOM_SERVER)
                return
            } catch (e: Throwable) {
                val attesaMs = BlossomRetryPolicy.attesaMs(e, tentativo) ?: throw e
                onAttesa((attesaMs + 999) / 1000)
                delay(attesaMs)
                tentativo++
            }
        }
    }

    /** Scarica un file streammando i chunk decifrati su `out` (niente file intero in RAM). */
    suspend fun downloadFile(
        entry: DriveEntry,
        out: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        // Allegato chat: singolo blob cifrato con mediaCrypto (chiave+nonce dal rumor),
        // NON i chunk del Drive. Blob in chiaro (gruppi legacy) = key/nonce assenti.
        val chat = entry.chat
        if (chat != null) {
            val url = chat.url ?: "${chat.server}/${chat.sha256}"
            val enc = blossomUploader.download(url)
            val bytes = if (chat.key != null && chat.nonce != null)
                mediaCrypto.decrypt(enc, chat.key, chat.nonce, chat.sha256.ifBlank { null })
            else enc
            out.write(bytes)
            onProgress(1, 1)
            out.flush()
            return@withContext
        }
        val fileKey = driveCrypto.keyFromB64(entry.key)
        entry.chunks.forEachIndexed { i, ch ->
            val enc = blossomUploader.download("$DRIVE_BLOSSOM_SERVER/${ch.sha256}")
            out.write(driveCrypto.decryptBytes(enc, fileKey))
            onProgress(i + 1, entry.chunks.size)
        }
        out.flush()
    }

    // --- Allegati chat → Drive /allegati (parità web attachments.ts) --------------

    /**
     * Indicizza i media chat non ancora visti come entry in /allegati. Ritorna lo stesso
     * manifest se non c'è nulla di nuovo (il chiamante evita il salvataggio).
     */
    suspend fun indexChatAttachments(m: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val seen = (m.attachmentSeen ?: emptyList()).toSet()
        val entries = messageDao.getMediaMessages()
            .filter { it.id !in seen }
            .mapNotNull { entryFromMessage(it) }
        if (entries.isEmpty()) m else m.addAttachmentEntries(entries)
    }

    /**
     * Retention: rimuove dal manifest gli allegati scaduti (il msgId resta in
     * attachmentSeen, così non "resuscitano"). I blob restano orfani su Blossom e si
     * recuperano con "Libera spazio". Ritorna lo stesso manifest se niente da purgare.
     */
    fun purgeExpiredAttachments(m: DriveManifest, retentionDays: Int): DriveManifest {
        val now = System.currentTimeMillis() / 1000
        val expired = m.expiredAttachments(retentionDays, now)
        if (expired.isEmpty()) return m
        var next = m
        for (e in expired) next = next.removeEntry(e.id)
        return next
    }

    /** Entry Drive per un messaggio con allegato, o null se manca l'URL. */
    private fun entryFromMessage(msg: com.flectos.data.local.entities.MessageEntity): DriveEntry? {
        val url = msg.mediaUrl ?: return null
        val mime = msg.mediaMime ?: mimeByType(msg.mediaType)
        val encrypted = msg.mediaHash != null && msg.mediaKey != null && msg.mediaNonce != null
        val size = msg.mediaSize ?: 0L
        val chat = if (encrypted)
            ChatBlobRef(serverFromUrl(url), msg.mediaHash, msg.mediaKey, msg.mediaNonce, size, url)
        else
            ChatBlobRef(serverFromUrl(url), "", null, null, size, url)
        val name = msg.mediaName?.takeIf { it.isNotBlank() }
            ?.let { com.flectos.util.SafeMime.sanitizeFileName(it, mime) }
            ?: attachmentName(msg, mime)
        return DriveEntry(
            id = java.util.UUID.randomUUID().toString(),
            name = name,
            folder = ATTACHMENTS_FOLDER,
            size = size,
            mime = mime,
            createdAt = msg.createdAt,
            key = "",
            chunks = emptyList(),
            origin = "chat",
            chat = chat,
            msgId = msg.id,
        )
    }

    private fun serverFromUrl(url: String): String {
        val i = url.lastIndexOf('/')
        return if (i > 0) url.substring(0, i) else url
    }

    private fun mimeByType(type: String?): String = when (type) {
        "image" -> "image/jpeg"; "video" -> "video/mp4"; "audio" -> "audio/mpeg"
        else -> "application/octet-stream"
    }

    private fun attachmentName(msg: com.flectos.data.local.entities.MessageEntity, mime: String): String {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(msg.createdAt * 1000))
        // Il nome dell'allegato indicizzato nel Drive. Le etichette sono
        // risorse: il nome lo legge l'utente nella lista, e un allegato
        // indicizzato oggi con l'app in inglese si chiama «Image 2026-03-05.jpg».
        // Il nome non e' una chiave di niente (l'identita' dell'elemento e'
        // il suo id), quindi tradurlo non rompe i collegamenti.
        val label = context.getString(
            when (msg.mediaType) {
                "image" -> R.string.drive_attachment_image
                "video" -> R.string.drive_attachment_video
                "audio" -> R.string.drive_attachment_audio
                else -> R.string.drive_attachment_file
            }
        )
        val ext = mime.substringAfterLast('/', "bin").substringBefore(';').substringBefore('+').let {
            if (Regex("^[a-z0-9]{1,6}$", RegexOption.IGNORE_CASE).matches(it)) it.lowercase() else "bin"
        }
        return "$label $date.$ext"
    }

    /** Rimuove il file dal manifest (i blob orfani si liberano con "Libera spazio"). */
    suspend fun deleteFile(id: String, current: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val updated = current.removeEntry(id)
        saveManifest(updated)
        updated
    }

    suspend fun moveFile(id: String, folder: String, current: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val updated = current.moveEntry(id, folder)
        saveManifest(updated)
        updated
    }

    suspend fun deleteFiles(ids: Set<String>, current: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val updated = current.removeEntries(ids)
        saveManifest(updated)
        updated
    }

    suspend fun moveFiles(ids: Set<String>, folder: String, current: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val updated = current.moveEntries(ids, folder)
        saveManifest(updated)
        updated
    }

    suspend fun renameFile(id: String, name: String, current: DriveManifest): DriveManifest = withContext(Dispatchers.IO) {
        val updated = current.renameEntry(id, name)
        saveManifest(updated)
        updated
    }

    /**
     * Crea un link di condivisione pubblico per un file: un descriptor cifrato con
     * una share-key dedicata (che contiene la chiave del file) viene caricato su
     * Blossom. Il link porta la share-key nel fragment. Formato interop col web.
     * Ritorna (url, manifest aggiornato con la ShareRef).
     */
    suspend fun createShare(entry: DriveEntry, current: DriveManifest): Pair<String, DriveManifest> = withContext(Dispatchers.IO) {
        val shareKey = driveCrypto.generateFileKey()
        val desc = ShareDescriptor(
            v = 2, name = entry.name, mime = entry.mime, size = entry.size, chunks = entry.chunks, fileKey = entry.key,
        )
        val bytes = driveCrypto.encryptBytes(gson.toJson(desc).toByteArray(Charsets.UTF_8), shareKey)
        val sha = mediaCrypto.sha256Hex(bytes)
        blossomUploader.upload(bytes, DRIVE_BLOSSOM_SERVER)
        val ref = ShareRef(
            sha = sha, entryId = entry.id, name = entry.name, server = DRIVE_BLOSSOM_SERVER,
            createdAt = System.currentTimeMillis() / 1000,
        )
        val updated = current.addShare(ref)
        saveManifest(updated)
        val k = driveCrypto.keyToB64(shareKey).replace('+', '-').replace('/', '_').trimEnd('=')
        val srv = java.net.URLEncoder.encode(DRIVE_BLOSSOM_SERVER, "UTF-8")
        "https://flectos.com/#/s/$sha?k=$k&srv=$srv" to updated
    }

    // --- Pointer NIP-78 -------------------------------------------------------

    /**
     * Fetch del puntatore con 4 stati (parità web `fetchDrivePointerEx`):
     *  - `Ok`: decifrato + parsato.
     *  - `Absent`: almeno un relay connesso ma nessun evento in finestra.
     *  - `Unreadable`: evento presente ma content non decifrabile / non parsabile.
     *  - `Offline`: nessun relay era CONNECTED (bias sicuro offline → mai
     *    partire da vuoto, vedi commit f215b81 review).
     */
    private suspend fun fetchPointer(): PointerFetch {
        // 3 esiti da fetchLatestContent: Ok / EoseReached (mai esistito) / Timeout.
        // L'EOSE tracking (commit f215b81 + questo task) chiude il limite
        // residuo del reviewer: "relay connesso ma lento (>3.5s)" ora è Timeout,
        // non Absent. Bias Offline su Timeout: non possiamo affermare "mai
        // esistito" se il relay non ha confermato di aver finito.
        val fetchRes = try {
            fetchLatestContent(POINTER_D)
        } catch (_: Exception) {
            return PointerFetch.Offline
        }
        when (fetchRes) {
            is FetchResult.Ok -> {
                // NIP-04 legacy (decifratura fallita) → distinguibile da "mai esistito".
                val json = runCatching { nip17.nip44DecryptSelfAny(fetchRes.content) }.getOrNull()
                    ?: return PointerFetch.Unreadable
                return parsePointer(json)?.let { PointerFetch.Ok(it) } ?: PointerFetch.Unreadable
            }
            FetchResult.EoseReached -> {
                // EOSE arrivato ma 0 eventi: drive davvero mai esistito. Solo
                // se almeno un relay era connesso (bias anti-clobber f215b81:
                // un relay era raggiungibile, ha detto "finito", e non ha
                // trovato niente → Affermativo. Se invece NESSUN relay era
                // connesso, l'EOSE non può essere affidabile → Offline.
                val anyConnected = wsClient.relayStatuses.value.values.any { it == RelayStatus.CONNECTED }
                return if (anyConnected) PointerFetch.Absent else PointerFetch.Offline
            }
            FetchResult.Timeout -> {
                // EOSE non arrivato: relay lenti o down. Mai partire da vuoto
                // in dubbio (perdita dati). Bias Offline.
                return PointerFetch.Offline
            }
        }
    }

    /** Content dell'ultimo kind:30078 con quel d-tag (grezzo, non decifrato), o null. */
    private suspend fun fetchLatestContent(dTag: String): FetchResult {
        val myPub = keyManager.getPublicKeyHex() ?: return FetchResult.Timeout
        val subId = "drive-${dTag.hashCode()}-${myPub.take(8)}"
        // FIX dedup: leggiamo da `rawEvents` (pre-dedup), NON da `events`. Il
        // puntatore Drive e l'escrow dbkey sono kind:30078 ADDRESSABLE/replaceable:
        // l'evento corrente è SEMPRE lo stesso event.id finché non si riscrive, e va
        // RILETTO a ogni apertura. Se passasse dal dedup di sessione (seenIds), la
        // prima lettura lo registrerebbe e ogni lettura successiva sarebbe scartata
        // PRIMA di arrivare qui → 0 eventi → Absent → Drive vuoto. Il dedup resta
        // attivo solo per la ricezione gift-wrap (wsClient.events), che è il suo
        // scopo. Parità col web, che legge il puntatore con un pool fresco.
        // AtomicReference/AtomicInteger: scritti dai collector (coroutine su IO) e
        // letti dal loop di attesa sotto → serve thread-safety.
        val best = AtomicReference<NostrEvent?>(null)
        val eoseCount = AtomicInteger(0)
        val eventsJob = wsClient.rawEvents
            .filter { it.kind == POINTER_KIND && it.pubkey == myPub && it.tags.any { t -> t.getOrNull(0) == "d" && t.getOrNull(1) == dTag } }
            .onEach { e -> best.updateAndGet { cur -> if (cur == null || e.createdAt > cur.createdAt) e else cur } }
            .launchIn(scope)
        val eoseJob = wsClient.subEvents
            .filter { it is NostrWebSocketClient.SubEvent.Eose && it.subId == subId }
            .onEach { eoseCount.incrementAndGet() }
            .launchIn(scope)
        wsClient.subscribe(
            subId,
            mapOf("kinds" to listOf(POINTER_KIND), "authors" to listOf(myPub), "#d" to listOf(dTag), "limit" to 1),
        )
        // EOSE-QUORUM (anti falso-Absent): NON concludere "mai esistito" al PRIMO
        // EOSE. Un relay veloce SENZA il puntatore puo' fare EOSE prima che uno piu'
        // lento CON il puntatore lo serva → falso Absent → Drive vuoto per un attimo
        // all'apertura a freddo. Aspettiamo: il puntatore (Ok subito), OPPURE che
        // almeno `quorum` relay abbiano finito (EOSE), OPPURE il timeout. Con un
        // solo relay connesso il quorum e' 1 (nessuna race possibile). L'EOSE reale
        // (non un delay fisso) distingue "mai esistito" da "relay lento" (bias
        // Offline su Timeout, vedi f215b81).
        val quorum = minOf(
            EOSE_QUORUM,
            wsClient.relayStatuses.value.count { it.value == RelayStatus.CONNECTED }.coerceAtLeast(1)
        )
        withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            while (best.get() == null && eoseCount.get() < quorum) delay(40)
        }
        wsClient.unsubscribe(subId)
        eventsJob.cancel()
        eoseJob.cancel()
        val found = best.get()
        return when {
            found != null -> FetchResult.Ok(found.content)
            // Almeno un relay ha detto "finito" e ai piu' lenti abbiamo dato il
            // quorum/il timeout: consideriamolo "mai esistito".
            eoseCount.get() >= 1 -> FetchResult.EoseReached
            // Nessun EOSE affatto: relay lenti/giu' → Timeout (bias Offline).
            else -> FetchResult.Timeout
        }
    }

    /** Esito della sola fetch del puntatore (prima del download/decrypt del blob). */
    sealed interface PointerFetch {
        data class Ok(val pointer: DrivePointer) : PointerFetch
        data object Absent : PointerFetch
        data object Unreadable : PointerFetch
        data object Offline : PointerFetch
    }

    /** Esito della fetch di un content cifrato (NIP-01 kind:30078). 3 stati. */
    sealed interface FetchResult {
        /** Trovato almeno un evento con il content. */
        data class Ok(val content: String) : FetchResult
        /** EOSE arrivato dal relay ma nessun evento → "mai esistito". */
        data object EoseReached : FetchResult
        /** EOSE non arrivato nel timeout → relay lenti/down. Bias Offline. */
        data object Timeout : FetchResult
    }

    companion object {
        /** Timeout per la attesa EOSE (copre relay ragionevoli, anche quelli lenti). */
        private const val FETCH_TIMEOUT_MS = 3500L
        /** Quorum di relay che devono aver fatto EOSE prima di concludere "Absent"
         *  (anti falso-Absent da race sul primo EOSE). Clampato ai relay connessi. */
        private const val EOSE_QUORUM = 2
    }

    private suspend fun publishEscrow(ciphertext: String) {
        val ev = nip17.signEventAny(POINTER_KIND, ciphertext, listOf(listOf("d", ESCROW_D)))
        wsClient.publish(ev)
    }

    private fun randomHex32(): String {
        val b = ByteArray(32)
        java.security.SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val c = hex.trim()
        return ByteArray(c.length / 2) {
            ((Character.digit(c[it * 2], 16) shl 4) + Character.digit(c[it * 2 + 1], 16)).toByte()
        }
    }

    private suspend fun publishPointer(p: DrivePointer) {
        // Usa il modulo puro `serializeDrivePointer` per garantire parità interop
        // col web (linkedMapOf + Gson = ordine deterministico dei campi).
        val content = nip17.nip44EncryptSelfAny(serializeDrivePointer(p))
        val ev = nip17.signEventAny(POINTER_KIND, content, listOf(listOf("d", POINTER_D)))
        wsClient.publish(ev)
    }

    private fun parsePointer(json: String): DrivePointer? = parseDrivePointer(json)

    private fun readFully(ins: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = ins.read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off
    }
}
