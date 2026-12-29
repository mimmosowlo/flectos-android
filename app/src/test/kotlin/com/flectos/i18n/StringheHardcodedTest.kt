package com.flectos.i18n

import java.io.File
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rete 2: il guardiano del testo italiano hardcoded nei sorgenti Kotlin.
 *
 * Le altre reti proteggono i dizionari. Questa protegge il CODICE, e risponde a
 * una domanda diversa: «e' rimasto testo italiano scritto dentro un
 * componente?».
 *
 * Serve perche' una traduzione non finisce mai davvero. Si traduce la schermata
 * principale, il tempo passa, qualcuno aggiunge una modale nuova e ci scrive
 * «Salva» dentro. Nessun test se ne accorge: i dizionari sono completi, le
 * chiavi combaciano, la build e' verde. L'unico modo di accorgersene e' un
 * utente che segnala una stringa italiana in mezzo all'interfaccia inglese.
 *
 * Quattro categorie, perche' «manca» e «non si fara' mai» sono cose diverse e
 * mescolarle rende impossibile capire se il lavoro e' finito:
 *
 *   - `DA_TRADURRE`  → il lavoro che manca, con il numero di stringhe per file;
 *   - `NON_TRADURRE` → prosa italiana che non si tradurra' mai, con la ragione;
 *   - `ECCEZIONI`    → stringhe strutturali dentro file per il resto sorvegliati;
 *   - (gli XML dei dizionari sono fuori perimetro: contengono la traduzione per
 *     costruzione, e non hanno estensione `.kt`).
 *
 * PERCHE' UNA MAPPA E NON UN INSIEME. Il guardiano del sito elencava i file
 * ancora da fare in un `Set`. Il buco: una volta che un file sta in lista, del
 * testo italiano NUOVO aggiunto li' dentro non lo segnala piu' nessuno — e
 * «aggiungere una modale a un file che sto gia' traducendo» e' esattamente il
 * modo in cui una traduzione si rompe. Qui il valore e' il NUMERO di stringhe:
 * se ne aggiungi una, il test diventa rosso.
 *
 * Il file si legge come TESTO, non si compila: la proprieta' da controllare e'
 * sintattica, e un lexer vero e' l'unico modo di non leggere i commenti (che in
 * questo progetto sono italiani per scelta e NON si traducono).
 */
class StringheHardcodedTest {

    // ── Il lavoro rimasto ───────────────────────────────────────────────────

    /**
     * I file che contengono ANCORA testo utente italiano, con quante stringhe.
     *
     * Si accorcia a ogni blocco fino a restare vuota, e ogni volta che si
     * traduce un file il numero si aggiorna NELLO STESSO blocco: un elenco che
     * mente sul lavoro che manca e' peggio di un elenco che non c'e'.
     *
     * I numeri vengono dal censimento (`scripts/censimento-stringhe.py`), che e'
     * un'implementazione indipendente dello stesso lexer: se le due misure
     * divergono, questo test lo dice, ed e' il controllo che tiene onesto il
     * rilevatore.
     */
    private val DA_TRADURRE: Map<String, Int> = mapOf(
    )

    /**
     * Prosa italiana che NON si tradurra' mai, con la ragione di ciascun file.
     *
     * Vuota, e non per pigrizia: per svuotare `DA_TRADURRE` non serve esonerare
     * un file intero, serve tradurlo o dichiarare le sue stringhe una per una.
     * Un file entra qui solo quando si e' DIMOSTRATO che la sua prosa non ha
     * nessun percorso fino a schermo, e la motivazione e' obbligatoria perche'
     * una voce senza ragione e' una voce che nessuno potra' mai rivalutare.
     */
    private val NON_TRADURRE: Map<String, String> = emptyMap()

    /**
     * Stringhe italiane che NON sono testo utente, dichiarate una per una.
     *
     * Un file intero esonerato e' un buco nel guardiano: `SettingsScreen.kt` e'
     * il file piu' grande dell'app, e tenerlo fuori per tre id interni
     * significherebbe che una frase italiana aggiunta domani li' dentro non la
     * segnala piu' nessuno. Un'eccezione puntuale lascia il file sotto
     * controllo per tutto il resto.
     */
    private val ECCEZIONI: Map<String, Set<String>> = mapOf(
        // Prefissi MIME, non prosa.
        //
        // Il rilevatore li segnala perche' «video» e' anche una parola italiana,
        // ma questi valori finiscono in un `startsWith` e nel tag `mediaType` di
        // un rumor kind:15: sono un contratto con gli altri client, non
        // un'etichetta. Tradurli renderebbe illeggibile ogni allegato video su
        // qualunque altro client Nostr. `video/*` e' il filtro MIME del
        // selettore di file: un tipo, non un'etichetta.
        "com/flectos/ui/chat/ChatScreen.kt" to setOf("video"),
        "com/flectos/ui/chat/PinnedMessagesBar.kt" to setOf("video"),
        "com/flectos/ui/chat/ChatMediaContent.kt" to setOf("video"),
        "com/flectos/ui/chat/ChatMediaGallerySheet.kt" to setOf("video"),
        "com/flectos/data/local/entities/CallRecordEntity.kt" to setOf("video"),
        // Id interni delle esposizioni di privacy: valori di una lista, non
        // etichette. Le etichette sono `labelRes` (risorse).
        "com/flectos/domain/settings/PrivacyPosture.kt" to setOf(
            "anteprima-elenco",
            "notifica-testo",
            "chiamate-chiunque",
            "chiamate-ip",
        ),
        // ── Drive: tipo MIME, id di archiviazione, invarianti ────────────────
        //
        // `/allegati` e' la cartella del Drive dove finiscono gli allegati chat:
        // un IDENTIFICATORE di archiviazione, confrontato e usato per costruire
        // percorsi. E' lo stesso caso che il guardiano del sito ha dovuto
        // dichiarare, con la stessa motivazione: tradurlo renderebbe
        // irraggiungibile la cartella esistente.
        "com/flectos/domain/drive/DriveManifest.kt" to setOf("/allegati"),
        "com/flectos/ui/drive/DriveViewModel.kt" to setOf("video/", "video"),
        "com/flectos/ui/drive/DrivePreview.kt" to setOf("video"),
        // I due `error(...)` di DriveRepository escono come DETTAGLIO dentro un
        // messaggio gia' tradotto (`drive_operation_failed`): sono la coda
        // tecnica di una frase, non una frase. E' lo stesso compromesso che il
        // sito ha dichiarato per `String(e)` in `nipAC.ts`: la correzione giusta
        // non e' tradurli, e' smettere di incollare l'eccezione dentro un testo
        // per l'utente — un cambio di comportamento, da decidere a parte.
        "com/flectos/data/repository/DriveRepository.kt" to setOf(
            "Il Drive richiede il login a chiave.",
            "Salvataggio del Drive non confermato: il puntatore non e' propagato ai relay. Riprova quando la connessione e' stabile.",
            // Stesso caso dei due sopra: sono la coda tecnica di un messaggio
            // gia' tradotto (`drive_upload_failed` / `drive_upload_failed_resumable`).
            // Il primo e il terzo dicono che lo stream non corrisponde piu' a
            // quello che il manifest dichiara, e servono a chi legge una
            // segnalazione: tradurli non aiuterebbe nessuno.
            "File cambiato o troncato durante il caricamento (",
            "caricamento non riuscito",
            "File più corto del previsto: ripresa non possibile",
            "video",
            "video/mp4",
        ),
        // `NipAC` ed `EphemeralWrap`: validazione di protocollo e controllo
        // d'integrita'. Il sito ha dichiarato le stesse stringhe, con la stessa
        // motivazione: risalgono solo come SUFFISSO tecnico dentro un messaggio
        // gia' tradotto, e la correzione giusta non e' tradurle, e' smettere di
        // incollare `String(e)` dentro un testo per l'utente.
        "com/flectos/domain/calls/NipAC.kt" to setOf(
            ": contenuto non è un SDP",
            ": nessuna m-line nell'SDP",
            "candidate: contenuto non è JSON",
            "candidate: JSON non è un oggetto",
            "candidate: sdpMid non valido",
            "candidate: sdpMLineIndex non valido",
            "pubkey mittente non valida",
            "call-id assente o non valido",
            "offer: call-type assente o non valido",
            "video",
        ),
        "com/flectos/domain/calls/EphemeralWrap.kt" to setOf(
            "Chiave effimera senza parte privata",
            "wrap: contenuto decifrato non è JSON",
            ", non è signaling",
            "wrap: evento interno con id o firma non validi",
            "Nessuna pubkey",
            "Nessuna chiave privata",
        ),
        // Nome della sorgente video in WebRTC: un identificatore di stream. E la
        // riga con cui la sorveglianza del microfono descrive la caduta della
        // registrazione: un dato diagnostico che finisce nel log, mai a schermo.
        "com/flectos/domain/calls/WebRtcFactory.kt" to setOf("flectos-video", "registrazione fermata dal sistema"),
        // Etichette del fuoco audio perso/riottenuto: righe di log per chi
        // indaga su un "l'audio si è abbassato a metà chiamata". L'utente non le
        // vede, e chi legge un log confronta testi, non lingue.
        "com/flectos/data/calls/CallAudioRouter.kt" to setOf("perso", "perso temporaneamente"),
        "com/flectos/data/calls/CallForegroundService.kt" to setOf("video"),
        // Dato diagnostico: la riga finisce nel testo del crash log salvato sul dispositivo, che l'utente copia in una segnalazione. Se cambiasse con la lingua, due report dello stesso guasto avrebbero testi diversi e non si potrebbero confrontare.
        "com/flectos/CrashLog.kt" to setOf(
            ": [messaggio omesso]",
        ),
        // Dettagli di `AmberSignerRequest` completati come eccezione e mostrati, quando lo sono, come coda tecnica dentro `auth_error_*`.
        "com/flectos/MainActivity.kt" to setOf(
            "Amber non ha restituito un risultato per",
            "Un'altra operazione Amber è già in corso",
            "Nessuna pubkey utente",
        ),
        // Errori di backup e ripristino: li mostra `SettingsViewModel` come DETTAGLIO dentro `settings_backup_*`, mai da soli.
        "com/flectos/data/backup/BackupRepository.kt" to setOf(
            "nickname",
            // FL-46: la coda tecnica che spiega il rifiuto. Come le altre di questo
            // file, sta DENTRO `settings_backup_*`, non al posto suo.
            "Blossom server non https, download rifiutato",
        ),
        // Invariante di programmazione: il DB non e' ancora aperto, e chi legge quella riga e' chi sviluppa.
        "com/flectos/data/local/DatabaseHolder.kt" to setOf(
            "Database non ancora inizializzato — attendere sblocco biometrico",
        ),
        // Validazione di URL di relay e server: il chiamante mostra una frase sua e registra questa.
        "com/flectos/data/local/RelayRepository.kt" to setOf(
            "URL relay non valido: richiesto wss://<hostname>",
            "Il server NIP-96 deve usare https://",
            "Il server Blossom deve usare https://",
        ),
        // Diario del client relay: righe di logcat e stati di protocollo (`FALLITA:`, `AUTH firma FALLITA:`) che non passano da nessuna schermata. Il pannello di diagnostica mostra i messaggi del RELAY, non questi.
        "com/flectos/data/remote/NostrWebSocketClient.kt" to setOf(
            "APERTA ma relay già rimosso → chiudo",
            "subscription rimandate all'AUTH (il relay le rifiuta senza)",
            "FALLITA:",
            "AUTH challenge ricevuto, firmo…",
            "AUTH firma FALLITA:",
            "AUTH non firmata (nessun handler o firma nulla)",
            "AUTH OK ma nessuna subscription da ri-emettere",
            "rete tornata → un tentativo (relay mai connesso, backoff invariato)",
            "retry annullato (già riconnesso nel frattempo)",
            "retry annullato (relay rimosso durante l'attesa)",
            "Publish effimero completato",
            "addRelay ignorato: connessione già presente",
            "Profile fetch completato",
            // FL-42: riga del diario, non passa da nessuna schermata.
            "frame ignorato:",
        ),
        // Nomi di campi JSON e la stringa di conferma del protocollo. Nessuno dei
        // quattro e' una frase: sono i nomi con cui il corpo della richiesta e
        // della risposta viaggiano verso `functions/api/account/*`. `ELIMINA IL
        // MIO ACCOUNT` in particolare il server la confronta con `===`, quindi
        // tradurla renderebbe la cancellazione impossibile dall'app italiana e
        // possibile da quella inglese. L'utente non la digita: la scrive il
        // client dopo una conferma esplicita a schermo.
        "com/flectos/data/repository/AccountDataRepository.kt" to setOf(
            "conferma",
            "cancellato",
            "note",
            "ELIMINA IL MIO ACCOUNT",
        ),
        // Errori del catalogo piani: `InboxPlanViewModel` e `BlossomPlanViewModel` mostrano `settings_plans_unavailable` e SCARTANO il dettaglio.
        "com/flectos/data/repository/EntitlementRepository.kt" to setOf(
            "Catalogo non disponibile (HTTP",
        ),
        // Righe di diario dell'idratazione inbox: si leggono in logcat.
        "com/flectos/data/repository/InboxRepository.kt" to setOf(
            "idratazione: 10050 senza inbox → stato invariato",
            "idratazione: inbox spenta dall'utente → ignoro",
            "idratazione: 10050 elenca l'inbox → ATTIVATA",
        ),
        // Invarianti (`Nessuna chiave pubblica`, `nessun DM-relay trovato`), il tipo media `video` e il valore di protocollo `pin` (`__flectosCtrl`): nessuna schermata le mostra.
        "com/flectos/data/repository/MessageRepository.kt" to setOf(
            "nessun DM-relay trovato",
            "Nessuna chiave pubblica",
            "video",
            "pin",
        ),
        // Invariante: nessuna identita' attiva.
        "com/flectos/data/repository/ProfileRepository.kt" to setOf(
            "Nessuna identità",
        ),
        // Dettaglio di `DbUnreadableException` (che `MainActivity` non mostra: mostra `lock_db_unreadable`) e una query SQL.
        "com/flectos/di/DatabaseModule.kt" to setOf(
            "' non apribile con la passphrase corrente",
            "(pubkey TEXT NOT NULL PRIMARY KEY, nickname TEXT NOT NULL)",
        ),
        // Errori di Amber: coda tecnica dentro `auth_error_*`.
        "com/flectos/domain/crypto/AmberCryptoProvider.kt" to setOf(
            "Amber ha rifiutato l'operazione:",
            "Amber non ha risposto in background per",
            "(permesso 'ricorda la mia scelta' non concesso?)",
            "Nessuna pubkey utente",
        ),
        // Validazione bech32: `LoginViewModel` mostra `auth_error_invalid_key` senza il dettaglio.
        "com/flectos/domain/crypto/Bech32.kt" to setOf(
            "HRP non valido",
            "' non valido",
            "Checksum non valido",
        ),
        // Invariante del Keystore.
        "com/flectos/domain/crypto/BiometricKeyManager.kt" to setOf(
            "Chiave biometrica non trovata nell'AndroidKeyStore",
        ),
        // Controllo d'integrita' del blob cifrato: un fallimento qui significa un file corrotto, e non c'e' niente da dire all'utente oltre a «non si apre».
        "com/flectos/domain/crypto/DriveCrypto.kt" to setOf(
            "blob cifrato troppo corto",
        ),
        // Come `DriveCrypto`: integrita' del blob.
        "com/flectos/domain/crypto/KeystoreSecretCrypto.kt" to setOf(
            "Blob cifrato troppo corto",
        ),
        // Validazione e persistenza delle chiavi. Il dettaglio NON si mostra: `LoginViewModel` usa la frase tradotta e scarta il messaggio (vedi il commento li').
        "com/flectos/domain/crypto/KeyManager.kt" to setOf(
            "Impossibile persistere la passphrase del DB",
            "pubkey non valida",
            "client secret non valido",
            "bunker pubkey non valida",
            "Formato chiave non riconosciuto",
            "Chiave privata non valida (32 byte hex)",
            "Chiave fuori dal range secp256k1 (deve essere in [1, n-1])",
            "Impossibile persistere le credenziali sullo store cifrato",
        ),
        // Integrita' del media: l'hash non corrisponde. `ChatScreen` mostra `chat_media_decrypt_failed`.
        "com/flectos/domain/crypto/MediaCrypto.kt" to setOf(
            "Integrità media non valida: il file non corrisponde all'hash del messaggio",
        ),
        // Crypto NIP-17 e autenticazione Blossom. Gli `error(...)` sono invarianti (chiave privata assente). Le stringhe `Upload media cifrato` / `Elimina blob` sono il CONTENUTO di un evento kind:24242 firmato e inviato a un server di terze parti: un dato di protocollo, non un'etichetta.
        "com/flectos/domain/crypto/Nip17.kt" to setOf(
            "Nessuna chiave privata e login non-Amber/NIP-46",
            "Nessuna pubkey",
            "Nessuna chiave privata",
            "Upload media cifrato",
            "Elimina blob",
            "Nonce zero — riprovare",
        ),
        // Invariante di formato: la pubkey deve essere 32 byte.
        "com/flectos/domain/crypto/Nip44.kt" to setOf(
            "pubkey deve essere 32 byte",
        ),
        // Errori di trasporto NIP-46: coda tecnica dentro `auth_error_bunker` / `auth_error_nostrconnect`.
        "com/flectos/domain/crypto/Nip46SignerManager.kt" to setOf(
            "URI non valido. Formato atteso: bunker://<pubkey>?relay=<wss://...>",
            "NIP-46: sessione non trovata — ri-accedi",
            "Relay NIP-46 disconnesso",
            "NIP-46: nessuna sessione attiva",
            "NIP-46: WebSocket non aperto per '",
            "Il signer ha restituito una pubkey non valida:",
            // FL-38: invariante di programmazione (si firma solo da loggati), non
            // una frase per l'utente. Chi la incontra sta indagando su una
            // sessione NIP-46 senza identita', e il testo utente e' la risorsa
            // `signer_error_response_mismatch`.
            "NIP-46: nessuna identita' attiva",
        ),
        // FL-38 (percorso Amber): stessa invariante del bunker, stesso ruolo di
        // coda tecnica. `AmberCryptoProvider` ha le sue, per i propri errori.
        "com/flectos/domain/crypto/AmberSignerManager.kt" to setOf(
            "Amber: nessuna identita' attiva",
        ),
        // Documentazione-in-dati dei kind firmabili: il protocollo usa i NUMERI (`KINDS`, `NIP46`), e le descrizioni le legge solo il test che verifica la copertura. E' lo stesso caso che il sito ha dichiarato per `remoteSigner.ts`.
        "com/flectos/domain/crypto/SignerPermissions.kt" to setOf(
            "profilo",
            "messaggio di gruppo Tipo B",
            "chiamata: offer",
            "chiamata: answer",
            "chiamata: ICE candidate",
            "chiamata: hangup",
            "chiamata: reject",
            "chiamata: rinegoziazione",
            "rubrica NIP-51",
            "NIP-78: puntatori Drive e backup, soprannomi, escrow DB-key",
            "metadati di gruppo",
            "elenco membri di gruppo",
        ),
        // Tipi MIME: un valore di protocollo, non un'etichetta.
        "com/flectos/util/SafeMime.kt" to setOf(
            "video",
            "video/",
            "video/mp4",
            "video/webm",
            "video/quicktime",
            "video/ogg",
            "video/x-matroska",
        ),
        // Valore strutturale di protocollo nell'envelope `__flectosCtrl` (mai testo utente).
        "com/flectos/domain/crypto/GroupCryptoService.kt" to setOf("pin"),
        "com/flectos/data/repository/GroupRepository.kt" to setOf(
            "L'immagine del gruppo deve usare https://",
            "Nessuna pubkey",
            "Gruppo non trovato",
            "Solo gli admin possono modificare il gruppo",
            "Solo gli admin possono aggiungere membri",
            "Solo gli admin possono rimuovere membri",
            "Nessuna group key",
            "Non fai piu' parte di questo gruppo",
            "pin",
        ),
    )

    /**
     * Il PUNTO CIECO del rilevatore, dichiarato.
     *
     * Il rilevatore e' conservativo per scelta — un guardiano che grida al lupo
     * viene disattivato dopo la terza volta — e il prezzo e' che non vede la
     * prosa italiana di poche parole senza accenti: «Nessuna pubkey utente»,
     * «Nip46 timeout per». Questi file la contengono.
     *
     * L'elenco si accorcia: le code tecniche che finivano DAVVERO a schermo
     * (upload, backup, chiamate) ora sono scritte in inglese, che e' la lingua
     * sorgente del progetto. Non erano prosa di un terzo da citare com'era:
     * erano Flectos che parlava italiano dentro una frase tradotta.
     *
     * Non e' lavoro rimasto: e' la stessa prosa diagnostica gia' dichiarata in
     * `ECCEZIONI`, in una forma che il rilevatore non intercetta. Sta qui perche'
     * un domani qualcuno possa MISURARLA: senza questo elenco, la prossima
     * generazione del rilevatore troverebbe di colpo venti stringhe «nuove», e
     * non si saprebbe se sono un difetto o una decisione gia' presa.
     *
     * Ogni voce dice PERCHE' la prosa non arriva a schermo.
     */
    private val NON_RILEVATE: Map<String, String> = mapOf(
        "com/flectos/data/remote/NostrWebSocketClient.kt" to
            "Righe del diario AUTH, visibili solo in logcat.",
        "com/flectos/domain/calls/EphemeralWrap.kt" to
            "Validazione del gift wrap effimero: scarti di protocollo.",
        "com/flectos/domain/calls/NipAC.kt" to
            "Validazione dei segnali di chiamata: scarti di protocollo.",
        "com/flectos/domain/crypto/Bech32.kt" to
            "Controllo di integrita' bech32.",
        "com/flectos/domain/crypto/KeyManager.kt" to
            "Controllo anti-impersonazione del signer NIP-55: chi legge quella riga indaga, non usa l'app.",
        "com/flectos/domain/crypto/Nip46SignerManager.kt" to
            "Stato del trasporto NIP-46, coda tecnica.",
        "com/flectos/domain/crypto/SignerPermissions.kt" to
            "Descrizione-in-dati di un kind firmabile: la legge il test, non l'utente.",
    )

    // ── La scansione ────────────────────────────────────────────────────────

    private val radice: File by lazy {
        listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
            .firstOrNull { it.isDirectory }
            ?: error(
                "Non trovo `src/main/kotlin`. Il working directory dei test " +
                    "unitari dovrebbe essere il modulo `app/`."
            )
    }

    private fun fileDaControllare(): List<String> =
        radice.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(radice).path.replace(File.separatorChar, '/') }
            .sorted()
            .toList()

    private fun violazioniDi(rel: String): List<Violazione> =
        Rilevatore.violazioni(File(radice, rel).readText())

    private fun violazioniNonEccepite(rel: String): List<Violazione> {
        val eccepite = ECCEZIONI[rel].orEmpty()
        return violazioniDi(rel).filter { it.testo !in eccepite }
    }

    // ── I test ──────────────────────────────────────────────────────────────

    @Test
    fun `ci sono file da controllare`() {
        assertTrue(
            "Il guardiano non sta guardando niente: e' peggio di non averlo.",
            fileDaControllare().size > 100
        )
    }

    @Test
    fun `nessun file fuori dalla lista contiene testo utente italiano`() {
        val violazioni = ArrayList<String>()
        for (rel in fileDaControllare()) {
            if (rel in DA_TRADURRE || rel in NON_TRADURRE) continue
            for (v in violazioniNonEccepite(rel)) {
                violazioni.add("$rel:${v.riga}: ${v.testo.take(90)}")
            }
        }
        assertEquals(
            "Testo italiano in un file che il guardiano considera tradotto.\n" +
                "Tre uscite, e ognuna chiede di spiegarsi: si traduce (la stringa " +
                "diventa `stringResource`/`getString`); si dichiara la stringa in " +
                "`ECCEZIONI` se e' un valore strutturale; si dichiara il file in " +
                "`NON_TRADURRE` se la sua prosa non arriva a schermo.",
            "",
            violazioni.joinToString("\n")
        )
    }

    /**
     * Il controllo che il guardiano del sito non aveva.
     *
     * Un file in `DA_TRADURRE` con un numero dichiarato di stringhe: se ne
     * aggiungi una, il test e' rosso. Senza, «questo file lo traduco dopo»
     * diventava il permesso di scriverci dentro tutto l'italiano che si vuole.
     *
     * Il test e' bidirezionale: se ne togli una senza aggiornare il numero,
     * e' rosso lo stesso. Non e' pignoleria, e' l'unico modo di sapere che il
     * lavoro sta scendendo davvero.
     */
    @Test
    fun `la lista del lavoro rimasto e' esatta, in entrambe le direzioni`() {
        val problemi = ArrayList<String>()
        for ((rel, attese) in DA_TRADURRE.toSortedMap()) {
            val file = File(radice, rel)
            if (!file.isFile) {
                problemi.add("$rel: il file non esiste piu'")
                continue
            }
            val trovate = violazioniNonEccepite(rel).size
            if (trovate > attese) {
                problemi.add("$rel: dichiarate $attese, trovate $trovate — testo nuovo hardcoded")
            } else if (trovate < attese) {
                problemi.add("$rel: dichiarate $attese, trovate $trovate — aggiorna il numero, il lavoro e' sceso")
            }
        }
        assertEquals(
            "Il numero di stringhe dichiarate per ogni file deve combaciare con " +
                "quelle trovate, in entrambe le direzioni: piu' stringhe = ne hai " +
                "aggiunta una a un file che stavi traducendo; meno = ne hai " +
                "tradotta una e il conteggio va aggiornato.",
            "",
            problemi.joinToString("\n")
        )
    }

    /**
     * Il traguardo, e la ragione per cui resta un test.
     *
     * `DA_TRADURRE` vuota e' il lavoro finito. Era anche l'unica categoria capace
     * di ZITTIRE il guardiano: bastava aggiungerci un file per smettere di
     * controllarlo, e nessun test se ne accorgeva — il primo lo saltava, il
     * secondo verificava solo che contenesse italiano.
     *
     * Il messaggio e' la procedura, perche' chi lo incontra sta cercando una via
     * d'uscita e deve sapere quali esistono:
     *
     *  - la stringa e' testo utente → si traduce, e il test passa da solo;
     *  - la stringa e' un valore strutturale (un id, un tipo MIME, un nome di
     *    campo) → va in `ECCEZIONI`, con la sua motivazione;
     *  - l'intero file non si tradurra' mai → va in `NON_TRADURRE`, con la sua
     *    motivazione (oggi e' vuota: nessun file ha meritato quell'esenzione).
     *
     * Riempire `DA_TRADURRE` non e' una di queste: e' l'unica che non chiede di
     * spiegarsi.
     */
    @Test
    fun `la lista del lavoro rimasto e' vuota, e resta vuota`() {
        val riempita = DA_TRADURRE.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}: ${it.value}" }
        assertEquals(
            "Se un file compare qui, il guardiano ha smesso di controllarlo. " +
                "Traduci la stringa, oppure dichiarala in ECCEZIONI (una stringa) o " +
                "NON_TRADURRE (un file intero): entrambe pretendono una motivazione.",
            "",
            riempita
        )
    }

    /**
     * Rete 4: ogni chiamata a una risorsa passa il numero GIUSTO di argomenti.
     *
     * E' il difetto che nessun test dei dizionari puo' vedere, perche' vive a
     * meta' fra due file: il dizionario dichiara `%1$s`, il codice non lo passa.
     * Il risultato non e' un crash — `Resources.getString(id)` restituisce il
     * testo GREZZO, quindi a schermo compare «Upload failed: %1$s» — ed e'
     * peggio di un crash, perche' nessuno se ne accorge finche' non guarda.
     *
     * Si controllano solo le chiamate con la chiave LETTERALE (`R.string.foo`):
     * sono 631, e per quelle il numero di argomenti si conta leggendo il testo.
     * Le 77 con l'id in una variabile (gli errori in stato) non si possono
     * risolvere staticamente, e per quelle il controllo e' un altro: il
     * segnaposto e' uno solo e la UI passa `dettaglio.orEmpty()`.
     */
    @Test
    fun `ogni chiamata a una risorsa passa il numero giusto di argomenti`() {
        val segnaposto = Regex("%([0-9]+)\\$[sd]")
        fun quanti(testo: String): Int =
            segnaposto.findAll(testo).map { it.groupValues[1].toInt() }.maxOrNull() ?: 0

        // I valori di `values/`: la lingua di riferimento delle chiavi.
        val valori = HashMap<String, Int>()
        val fileXml = File(radice, "../res/values/strings.xml").let {
            if (it.isFile) it else File(radice.parentFile, "res/values/strings.xml")
        }
        val sorgenteXml = fileXml.takeIf { it.isFile }?.readText() ?: error("manca values/strings.xml")
        for (m in Regex("<(?:string|plurals) name=\"([^\"]+)\">([\\s\\S]*?)</(?:string|plurals)>")
            .findAll(sorgenteXml)) {
            valori[m.groupValues[1]] = quanti(m.groupValues[2])
        }

        val chiamata = Regex(
            "\\b(stringResource|pluralStringResource|getString|getQuantityString)\\s*\\(\\s*R\\.(string|plurals)\\.(\\w+)"
        )
        val problemi = ArrayList<String>()
        for (rel in fileDaControllare()) {
            val src = File(radice, rel).readText()
            for (m in chiamata.findAll(src)) {
                val nome = m.groupValues[3]
                val attesi = valori[nome] ?: continue
                // Gli argomenti si contano dalla parentesi aperta a quella chiusa,
                // saltando i letterali: una virgola dentro una stringa non separa.
                //
                // La parentesi sta DOPO il nome della funzione e PRIMA della
                // chiave: cercarla da `m.range.last` in avanti trova quella di
                // una chiamata successiva, e il conteggio diventa quello di
                // un'altra riga. Trovato perche' il test segnalava tredici
                // chiamate corrette.
                val inizio = src.indexOf('(', m.range.first + m.groupValues[1].length)
                var i = inizio + 1
                var profondita = 1
                var virgole = 0
                while (i < src.length && profondita > 0) {
                    val c = src[i]
                    when {
                        c == '"' || c == '\'' || src.startsWith("\"\"\"", i) -> i = Lexer.saltaLetterale(src, i)
                        c == '(' -> { profondita++; i++ }
                        c == ')' -> { profondita--; i++ }
                        c == ',' && profondita == 1 -> { virgole++; i++ }
                        else -> i++
                    }
                }
                // La prima virgola separa la chiave; per i plurali la seconda
                // separa la QUANTITA', che non e' un argomento di formato.
                var passati = virgole
                if (m.groupValues[1] == "pluralStringResource" || m.groupValues[1] == "getQuantityString") {
                    passati -= 1
                }
                if (passati < attesi) {
                    problemi.add("$rel:${Rilevatore.riga(src, m.range.first)}: $nome attende $attesi argomenti, ne passa $passati")
                }
            }
        }
        assertEquals(
            "Una chiamata che non passa tutti i segnaposto lascia il `%1\$s` a " +
                "schermo: non e' un crash, quindi non lo vede nessuno.",
            "",
            problemi.sorted().joinToString("\n")
        )
    }

    @Test
    fun `il totale del lavoro rimasto e' zero`() {
        assertEquals(
            "Nessuna stringa da tradurre: il censimento " +
                "(`python3 scripts/censimento-stringhe.py`) misura i letterali nei " +
                "sorgenti, e tutto cio' che resta e' dichiarato in ECCEZIONI con la " +
                "sua ragione.",
            0,
            DA_TRADURRE.values.sum()
        )
    }

    /**
     * L'unica sovrapposizione vietata e' quella con `NON_TRADURRE`.
     *
     * `ECCEZIONI` e `DA_TRADURRE` possono invece convivere, e vietarlo era un
     * errore del guardiano del sito che qui si e' visto subito: un file puo'
     * avere due stringhe strutturali da esonerare E altro testo ancora da
     * tradurre, e sono due affermazioni su cose diverse. Renderle mutuamente
     * esclusive costringeva a scegliere quale delle due dire, cioe' a perdere
     * informazione. `NON_TRADURRE` invece esonera il file INTERO: insieme a
     * «qui resta lavoro da fare» e' una contraddizione vera.
     */
    /**
     * L'intestazione di una sezione delle Impostazioni e' sempre una RISORSA.
     *
     * E' la regola che `SettingsSectionHeader("Spazio", ...)` violava, ed e'
     * sfuggita al rilevatore per la ragione peggiore: una parola sola, senza
     * accenti e fuori dal vocabolario, sta sotto ogni soglia. Il rilevatore
     * generico non puo' prenderla senza diventare rumoroso; questa regola
     * invece e' esatta, perche' non guarda il TESTO ma la FORMA della
     * chiamata — e una forma si verifica senza euristiche.
     *
     * Vale solo per questa funzione, e va bene cosi': non serve una regola
     * universale, serve che i titoli visibili di una schermata che ne ha dodici
     * non possano tornare a essere letterali.
     */
    @Test
    fun `ogni intestazione di sezione passa da una risorsa`() {
        val chiamata = Regex("""SettingsSectionHeader\(\s*([^,\n]+)""")
        val violazioni = ArrayList<String>()
        for (rel in fileDaControllare()) {
            val testo = File(radice, rel).readText()
            for (trovato in chiamata.findAll(testo)) {
                val argomento = trovato.groupValues[1].trim()
                // La DICHIARAZIONE della funzione combacia con la stessa regex:
                // si riconosce dal parametro tipizzato, non e' una chiamata.
                if (argomento.startsWith("title:")) continue
                if (argomento.startsWith("stringResource(")) continue
                val riga = testo.take(trovato.range.first).count { it == '\n' } + 1
                violazioni.add("$rel:$riga: $argomento")
            }
        }
        assertEquals(
            "Un'intestazione di sezione scritta come letterale resta nella lingua " +
                "in cui e' stata digitata, e nessuna soglia del rilevatore la prende: " +
                "una parola sola senza accenti sta sotto tutte.",
            "",
            violazioni.joinToString("\n")
        )
    }

    @Test
    fun `NON_TRADURRE non si sovrappone alle altre categorie`() {
        val doppie = NON_TRADURRE.keys.filter { it in DA_TRADURRE || it in ECCEZIONI }
        assertEquals(
            "Un file esonerato per intero non puo' essere anche in lavorazione o " +
                "avere eccezioni puntuali: non si saprebbe quale delle due vale.",
            emptyList<String>(),
            doppie
        )
    }

    @Test
    fun `ogni eccezione dichiarata esiste ancora`() {
        val stantie = ArrayList<String>()
        for ((rel, testi) in ECCEZIONI) {
            val presenti = violazioniDi(rel).map { it.testo }.toSet()
            for (t in testi) if (t !in presenti) stantie.add("$rel: «$t»")
        }
        assertEquals(
            "Un'eccezione che non corrisponde piu' a niente esonera per sempre " +
                "una stringa che non esiste: chi la legge crede che quel testo " +
                "ci sia ancora.",
            "",
            stantie.joinToString("\n")
        )
    }

    @Test
    fun `ogni punto cieco dichiarato esiste ed e' motivato`() {
        val problemi = ArrayList<String>()
        for ((rel, motivo) in NON_RILEVATE) {
            if (!File(radice, rel).isFile) {
                problemi.add("$rel: il file non esiste piu'")
                continue
            }
            if (motivo.trim().length < 30) problemi.add("$rel: motivazione assente o troppo breve")
        }
        assertEquals(problemi.joinToString("\n"), "", problemi.joinToString("\n"))
    }

    /**
     * Il numero di file col punto cieco e' quello misurato, non uno di piu'.
     *
     * Come per `NON_TRADURRE`: aggiungere una voce e' una decisione, e una
     * decisione si prende aggiornando un numero.
     */
    @Test
    fun `i file con prosa non rilevata sono quelli misurati`() {
        assertEquals(7, NON_RILEVATE.size)
    }

    @Test
    fun `ogni voce di NON_TRADURRE e' motivata e serve ancora`() {
        val problemi = ArrayList<String>()
        for ((rel, motivo) in NON_TRADURRE) {
            if (!File(radice, rel).isFile) {
                problemi.add("$rel: il file non esiste piu'")
                continue
            }
            if (motivo.trim().length < 40) problemi.add("$rel: motivazione assente o troppo breve")
            if (violazioniNonEccepite(rel).isEmpty()) {
                problemi.add("$rel: non contiene piu' testo italiano, l'esenzione e' inutile")
            }
        }
        assertEquals(
            "Ogni esenzione deve esistere, spiegarsi, e servire ancora.",
            "",
            problemi.joinToString("\n")
        )
    }
}

// ── Il rilevatore ───────────────────────────────────────────────────────────

data class Violazione(val riga: Int, val testo: String)

/**
 * Il lexer di Kotlin, ridotto a cio' che serve: i letterali di stringa.
 *
 * Una regex sulle virgolette non basta, e ognuno dei motivi e' un difetto vero
 * trovato nel progetto del sito:
 *
 *  - i COMMENTI di questo progetto sono italiani. Se entrano nel conteggio, il
 *    guardiano chiede di tradurre 14.000 righe che nessun utente legge;
 *  - in Kotlin i commenti di blocco ANNIDANO: un commento puo' contenerne un
 *    altro, e chiudere al primo marcatore di fine fa leggere il resto del
 *    commento come codice (questo stesso commento, scritto due volte, e' la
 *    ragione per cui e' qui);
 *  - `'` in Kotlin apre un CHAR literal, non una stringa: un apostrofo dentro
 *    `'\''` non deve spostare l'accoppiamento delle virgolette;
 *  - le stringhe grezze `"""..."""` possono contenere `"` e andare a capo;
 *  - un template `"$nome"` e `"${a + b}"` contiene CODICE dentro una stringa:
 *    contarlo come prosa segnala i nomi delle variabili;
 *  - e le stringhe sotto i 3 caratteri spostano l'accoppiamento di uno — nel
 *    progetto del sito `': '` compare 1855 volte, quindi non era un caso di
 *    laboratorio, era la norma. Per questo qui si leggono TUTTI i letterali e
 *    si filtra la lunghezza DOPO, nel rilevatore.
 */
object Lexer {

    /** Un letterale di stringa: dove comincia, e cosa contiene. */
    data class Letterale(val inizio: Int, val contenuto: String)

    fun letterali(src: String): List<Letterale> {
        val out = ArrayList<Letterale>()
        var i = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            when {
                c == '/' && i + 1 < n && src[i + 1] == '/' -> {
                    val j = src.indexOf('\n', i)
                    i = if (j < 0) n else j
                }
                c == '/' && i + 1 < n && src[i + 1] == '*' -> i = saltaBlocco(src, i)
                src.startsWith("\"\"\"", i) -> {
                    val fine = src.indexOf("\"\"\"", i + 3)
                    if (fine < 0) {
                        out.add(Letterale(i, src.substring(i + 3)))
                        i = n
                    } else {
                        out.add(Letterale(i, src.substring(i + 3, fine)))
                        i = fine + 3
                    }
                }
                c == '"' -> {
                    val sb = StringBuilder()
                    var j = i + 1
                    while (j < n) {
                        val d = src[j]
                        if (d == '\\') {
                            sb.append(d)
                            if (j + 1 < n) sb.append(src[j + 1])
                            j += 2
                            continue
                        }
                        if (d == '"' || d == '\n') break
                        sb.append(d)
                        j++
                    }
                    out.add(Letterale(i, sb.toString()))
                    i = j + 1
                }
                c == '\'' -> i = saltaLetterale(src, i)
                c == '`' -> {
                    val j = src.indexOf('`', i + 1)
                    i = if (j < 0) n else j + 1
                }
                else -> i++
            }
        }
        return out
    }

    private fun saltaBlocco(src: String, inizio: Int): Int {
        var i = inizio + 2
        var prof = 1
        while (i < src.length && prof > 0) {
            if (src[i] == '/' && i + 1 < src.length && src[i + 1] == '*') {
                prof++; i += 2
            } else if (src[i] == '*' && i + 1 < src.length && src[i + 1] == '/') {
                prof--; i += 2
            } else {
                i++
            }
        }
        return i
    }

    /** Salta un letterale (stringa grezza, stringa o char) e torna l'indice dopo la chiusura. */
    fun saltaLetterale(src: String, inizio: Int): Int {
        if (src.startsWith("\"\"\"", inizio)) {
            val fine = src.indexOf("\"\"\"", inizio + 3)
            return if (fine < 0) src.length else fine + 3
        }
        val apice = src[inizio]
        var j = inizio + 1
        while (j < src.length) {
            val d = src[j]
            if (d == '\\') {
                j += 2
                continue
            }
            if (d == apice || d == '\n') break
            j++
        }
        return j + 1
    }

    /**
     * Sostituisce i commenti con spazi, CONSERVANDO lunghezza e a capo.
     *
     * Conservare la lunghezza non e' pignoleria: serve a usare gli stessi indici
     * del sorgente originale, cosi' un letterale trovato sul testo vero e un
     * intervallo calcolato sul testo mascherato restano confrontabili.
     *
     * I letterali si SALTANO invece di mascherarli: un `//` dentro una stringa
     * (un URL, un percorso) non apre un commento.
     */
    fun mascheraCommenti(src: String): String {
        val out = CharArray(src.length) { src[it] }
        var i = 0
        val n = src.length
        while (i < n) {
            when {
                src[i] == '/' && i + 1 < n && src[i + 1] == '/' -> {
                    while (i < n && src[i] != '\n') {
                        out[i] = ' '
                        i++
                    }
                }
                src[i] == '/' && i + 1 < n && src[i + 1] == '*' -> {
                    var prof = 1
                    out[i] = ' '; out[i + 1] = ' '
                    i += 2
                    while (i < n && prof > 0) {
                        if (src[i] == '/' && i + 1 < n && src[i + 1] == '*') {
                            prof++
                            out[i] = ' '; out[i + 1] = ' '
                            i += 2
                        } else if (src[i] == '*' && i + 1 < n && src[i + 1] == '/') {
                            prof--
                            out[i] = ' '; out[i + 1] = ' '
                            i += 2
                        } else {
                            if (src[i] != '\n') out[i] = ' '
                            i++
                        }
                    }
                }
                src[i] == '"' || src[i] == '\'' -> i = saltaLetterale(src, i)
                else -> i++
            }
        }
        return String(out)
    }

    /**
     * Gli intervalli occupati da una chiamata di log.
     *
     * I log restano in italiano di proposito: si cercano VERBATIM in un bug
     * report, e se cambiassero con la lingua la stessa riga avrebbe due testi
     * diversi a seconda di chi l'ha prodotta. Esonerarli per riga non basta —
     * un log su piu' righe non ha `Log.` sulla riga della stringa — quindi si
     * calcola l'intervallo della chiamata intera, parentesi comprese.
     */
    fun spanDiLog(src: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (m in APERTURA_LOG.findAll(src)) {
            var i = m.range.last + 1
            var prof = 1
            while (i < src.length && prof > 0) {
                val c = src[i]
                when {
                    c == '"' || c == '\'' -> i = saltaLetterale(src, i)
                    c == '/' && i + 1 < src.length && src[i + 1] == '/' -> {
                        val j = src.indexOf('\n', i)
                        i = if (j < 0) src.length else j
                    }
                    c == '/' && i + 1 < src.length && src[i + 1] == '*' -> i = saltaBlocco(src, i)
                    c == '(' -> { prof++; i++ }
                    c == ')' -> { prof--; i++ }
                    else -> i++
                }
            }
            out.add(m.range.first until minOf(i, src.length))
        }
        return out
    }

    private val APERTURA_LOG = Regex(
        "(?<![\\p{L}\\p{N}_])(Log\\.[dviwe]|println|printStackTrace|Timber\\.\\w+|System\\.out\\.print\\w*)\\s*\\("
    )

    private val GRAFFE = Regex("\\$\\{[^}]*\\}")
    private val VARIABILE = Regex("\\$[A-Za-z_][A-Za-z0-9_]*")

    /**
     * Le parti di testo di un template, senza `${...}` e senza `$variabile`.
     *
     * In `` `${Math.min(100, (n / quota) * 100)}%` `` la parola «quota» e' il
     * nome di una variabile, non prosa. Il testo VERO di un template sta nelle
     * parti fuori dalle graffe: `` "${name} e' ora il tuo NIP-05." `` contiene
     * una frase che va tradotta.
     */
    fun partiLetterali(contenuto: String): List<String> =
        VARIABILE.replace(GRAFFE.replace(contenuto, "\u0000"), "\u0000")
            .split('\u0000')
            .filter { it.isNotBlank() }
}

object Rilevatore {

    /**
     * Confini di parola che funzionano con gli accenti.
     *
     * Due correzioni, ognuna trovata misurando:
     *
     * 1. `\b` in Java e' definito su `\w`, che di default e' ASCII: dopo una
     *    lettera accentata `\b` NON trova un confine, perche' la lettera
     *    accentata non e' un carattere di parola per quella definizione. Il
     *    pattern non matcherebbe mai, e il guardiano sarebbe cieco proprio
     *    sulle parole italiane. Con `\p{L}` il confine e' quello che serve.
     * 2. Il trattino basso conta come parte della parola, come in `\w`. Senza,
     *    «video» riconosceva l'identificatore `video_calls_enabled` — una
     *    chiave di preferenza, non una frase. Trovato dal test «nessun file
     *    fuori dalla lista», che e' li' esattamente per questo.
     */
    private const val INIZIO = "(?<![\\p{L}\\p{N}_])"
    private const val FINE = "(?![\\p{L}\\p{N}_])"

    /** `CASE_INSENSITIVE` senza `UNICODE_CASE` non copre le lettere accentate. */
    private fun re(pattern: String, ignoraMaiuscole: Boolean = true): Regex =
        Pattern.compile(
            pattern,
            if (ignoraMaiuscole) Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE else 0
        ).toRegex()

    private val ACCENTI = Regex("[àèéìòùÀÈÉÌÒÙ]")

    /** Parole funzionali: da sole non bastano, in coppia sono una firma. */
    private val PAROLE_FUNZIONE = re(
        INIZIO + "(il|lo|la|le|gli|un|una|uno|del|della|dei|delle|dello|che|non|per|con|sono|tuo|tua|tuoi|tue|" +
            "questo|questa|questi|queste|puoi|deve|devi|essere|già|anche|solo|tutti|tutte|mai|senza|nella|nel|" +
            "al|alla|dal|dalla|come|quando|dove|più|meno|adesso|suo|sua|quel|quella|quello|tra|fra|oppure|sul|" +
            "sulla|agli|dai|dallo|sia|viene|vengono|quindi|però|dopo|prima|sempre|niente|nulla|qualcosa|chi|cosa|" +
            "cui|se|ha|hai|hanno|era|stato|stata|fare|fatto|qui|nei|nelle|loro|nostro|vostro)" + FINE
    )

    /**
     * Parole di dominio: da sole bastano, perche' in una stringa tecnica non
     * compaiono.
     *
     * Due vincoli imparati sbagliando, sul progetto del sito: FORME ESPLICITE,
     * mai un `\w*` finale (`notifica\w*` riconosceva l'inglese `notifications`,
     * 71 falsi positivi), e confine a ENTRAMBI i lati (senza, `salva`
     * riconosceva `salvation`, `crea` riconosceva `create`).
     *
     * `file` e' deliberatamente ASSENTE: e' identica in inglese.
     */
    private val PAROLE_DOMINIO = re(
        INIZIO + "(messaggi|messaggio|utente|utenti|cartella|cartelle|impostazioni|impostazione|chiave|chiavi|identità|" +
            "gruppo|gruppi|giorno|giorni|settimana|settimane|mese|mesi|anno|anni|minuto|minuti|secondo|secondi|errore|" +
            "errori|avviso|avvisi|attenzione|sicurezza|rubrica|rubriche|soprannome|soprannomi|allegato|allegati|allegata|" +
            "allegate|notifica|notifiche|chiamata|chiamate|dispositivo|dispositivi|profilo|profili|copia|copiato|copiata|" +
            "salva|salvato|salvata|chiudi|chiuso|annulla|elimina|eliminare|eliminato|conferma|confermare|caricamento|" +
            "caricato|anteprima|destinatario|destinatari|mittente|mittenti|consegna|consegnato|consegnata|sostegno|" +
            "donazione|donazioni|sessione|sessioni|accesso|verifica|verificare|registrazione|esposto|esposta|espone|" +
            "cifratura|cifrato|cifrata|cifrati|cifrate|blocca|bloccare|bloccato|sblocca|silenzia|silenziare|archivia|" +
            "archiviare|rimuovi|rimuovere|riprova|invia|inviare|inviato|inoltra|inoltrare|inoltro|reazione|reazioni|" +
            "scadenza|scadenze|scaduto|scaduta|consenso|quota|disponibile|impossibile|fallito|fallita|falliti|riuscito|" +
            "riuscita|valido|valida|richiesto|richiede|necessario|necessaria|configurato|configurata|configurazione|" +
            "attivato|attivata|disattivato|disattivata|nascondi|mostra|apri|crea|aggiungi|modifica|gestisci|seleziona|" +
            "condividi|scarica|carica|sostituisci|ripristina|annullare|chiudere|accettare|rifiutare|ignorare|suggerimento|" +
            "benvenuto|nessuno|nessuna|nessun|cerca|cercare|cercato|pubblico|pubblica|pubblici|pubbliche|indipendente|" +
            "indipendenti|nuovo|nuova|nuovi|nuove|pronto|pronta|connessione|connesso|disconnesso|ricevuto|ricevuta|letto|" +
            "letta|attesa|salvataggio|incolla|condiviso|visibile|nascosto|nascosta|attivo|attiva|sicuro|sicura|torna|" +
            "sposta|azioni|azione|elenco|elemento|elementi|titolo|soglia|esito|colonna|colonne|ordinare|ordina|" +
            "deseleziona|selezionati|selezionato|scatta|esporta|squillo|squilli|squillare|rispondi|rifiuta|riaggancia|" +
            "microfono|fotocamera|fotocamere|foto|video|vocale|sblocco|sbloccare|impronta|biometria|biometrica|pin|" +
            "promemoria|ricevuti|inviati|bozza|bozze|silenzioso|suoneria|vibrazione|badge|conversazione|conversazioni|" +
            "contatto|contatti|invito|inviti|membro|membri|amministratore|amministratori|proprietario|cancella|" +
            "cancellare|cancellato|riprovare|scaricare|caricare|scegli|scegliere|inserisci|digitare|scrivi|scrivere|" +
            "scritto|leggi|leggere|aprire|creare|aggiungere|modificare|gestire|selezionare|condividere|" +
            "sostituire|ripristinare|accettato|rifiutato|ignorato|inviata|attendere|attendi|completato|" +
            "completata|avviato|avviata|terminato|terminata|interrotto|interrotta|perso|persa|occupato|occupata|" +
            "nickname|nota|note|musica|suono|record|predefinito|predefinita)" + FINE
    )

    /** Un indirizzo email o un URL: un dato, non una frase. */
    private val EMAIL_O_URL = Regex("^\\S+@\\S+\\.\\S+$|^[a-zA-Z][a-zA-Z0-9+.-]*://")

    /** Un identificatore puntato: chiave di traduzione, dominio, percorso di modulo. */
    private val IDENTIFICATORE = Regex("^[A-Za-z][\\w-]*(\\.[\\w-]+)+$")

    /**
     * Riconosce una stringa che sembra testo utente italiano.
     *
     * Deliberatamente CONSERVATIVO: meglio lasciarsi sfuggire una stringa rara
     * che segnalare un falso positivo. Un guardiano che grida al lupo viene
     * disattivato dopo la terza volta, e allora non protegge piu' niente: le
     * stringhe che sfuggono le prende la rilettura a occhio del blocco.
     */
    fun sembraItaliano(testo: String): Boolean {
        val t = testo.trim()
        if (t.length < 3) return false
        if (!t.any { it.isLetter() }) return false
        if (EMAIL_O_URL.containsMatchIn(t)) return false
        if (IDENTIFICATORE.matches(t)) return false
        if (ACCENTI.containsMatchIn(t)) return true
        if (PAROLE_DOMINIO.containsMatchIn(t)) return true
        val funzioni = PAROLE_FUNZIONE.findAll(t).map { it.value.lowercase() }.toHashSet()
        return funzioni.size >= 2
    }

    fun riga(src: String, indice: Int): Int {
        var r = 1
        for (i in 0 until minOf(indice, src.length)) if (src[i] == '\n') r++
        return r
    }

    fun violazioni(src: String): List<Violazione> {
        // La ricerca dell'apertura di un log va fatta sui COMMENTI gia' mascherati:
        // un commento che contiene `Log.w(` sbilancia il conteggio delle
        // parentesi e l'intervallo si allunga fino a inghiottire codice vero,
        // rendendo il guardiano cieco su tutto cio' che segue. E' un falso
        // negativo silenzioso, cioe' il modo peggiore di rompersi.
        val span = Lexer.spanDiLog(Lexer.mascheraCommenti(src))
        val trovate = LinkedHashSet<Violazione>()
        for (l in Lexer.letterali(src)) {
            if (span.any { l.inizio in it }) continue
            for (parte in Lexer.partiLetterali(l.contenuto)) {
                if (!sembraItaliano(parte)) continue
                trovate.add(Violazione(riga(src, l.inizio), parte.trim()))
            }
        }
        return trovate.toList()
    }
}

// ── Il rilevatore messo alla prova ──────────────────────────────────────────
// Se il rilevatore smettesse di vedere il testo italiano, i test sopra
// resterebbero verdi per il motivo sbagliato. Questi casi sono cio' che lo
// impedisce: ognuno e' un modo in cui un lexer di questo tipo si e' rotto
// davvero, nel progetto del sito, mentre lo si scriveva.
class RilevatoreTest {

    @Test
    fun `riconosce il testo utente italiano`() {
        for (testo in listOf(
            "Salva",
            "Elimina",
            "Riprova",
            "Nessun contatto salvato.",
            "Impossibile leggere l'elenco dei blob.",
            "La scelta resta su questo dispositivo",
            "Con una postura di privacy stretta",
            "Cartella vuota",
            "Chiamata in arrivo",
            "Il messaggio compare sulla schermata di blocco.",
        )) {
            assertTrue("non riconosce: $testo", Rilevatore.sembraItaliano(testo))
        }
    }

    @Test
    fun `non riconosce l'inglese, il codice e i dati`() {
        for (testo in listOf(
            "Save",
            "Delete",
            "Loading...",
            "No contacts yet",
            "https://flectos.com/blossom",
            "wss://inbox.flectos.com",
            "kind:10050",
            "NIP-05",
            "com.flectos.app",
            "identity.field.nome",
            "nostr-notifications",
            "notificationclick",
            // Senza il confine finale, i verbi italiani riconoscerebbero parole
            // inglesi: `salva` → `salvation`, `crea` → `create`.
            "salvation",
            "create",
            "created",
            "april",
            "modification",
            "verification",
            "caricature",
            // Identificatori di codice, non prosa.
            "wipeInCorso",
            "showConversationPreview",
            "PERMESSO_NEGATO",
        )) {
            assertTrue("falso positivo: $testo", !Rilevatore.sembraItaliano(testo))
        }
    }

    @Test
    fun `ignora i commenti, anche annidati`() {
        assertEquals(emptyList<Violazione>(), Rilevatore.violazioni("// Salva il messaggio nella cartella"))
        assertEquals(emptyList<Violazione>(), Rilevatore.violazioni("/* il gruppo non esiste */"))
        assertEquals(
            "I commenti di blocco in Kotlin ANNIDANO: chiudere al primo `*/` " +
                "farebbe leggere il resto del commento come codice.",
            emptyList<Violazione>(),
            Rilevatore.violazioni("/* fuori /* dentro un gruppo */ ancora commento */")
        )
    }

    @Test
    fun `ignora i log, anche su piu' righe`() {
        assertEquals(emptyList<Violazione>(), Rilevatore.violazioni("""Log.w("Tag", "messaggio non valido")"""))
        assertEquals(
            emptyList<Violazione>(),
            Rilevatore.violazioni("Log.w(\n    \"Tag\",\n    \"chiamata rifiutata\"\n)")
        )
        assertEquals(emptyList<Violazione>(), Rilevatore.violazioni("""println("nessuna chiave privata")"""))
    }

    @Test
    fun `vede il testo in un letterale e lo localizza per riga`() {
        assertEquals(
            listOf(Violazione(2, "Il gruppo non esiste")),
            Rilevatore.violazioni("val x = 1\nval e = IllegalStateException(\"Il gruppo non esiste\")")
        )
    }

    @Test
    fun `un apostrofo dentro un char literal non apre una stringa`() {
        // Se `'` aprisse una stringa, la virgoletta di `"Annulla"` verrebbe letta
        // come chiusura di quella sbagliata e il file non si leggerebbe piu'.
        val src = "val a = '\\''\nval b = \"Annulla\"\nval c = 'x'"
        assertEquals(listOf(Violazione(2, "Annulla")), Rilevatore.violazioni(src))
    }

    @Test
    fun `legge il testo nelle stringhe grezze e nei template`() {
        assertEquals(
            "Una stringa grezza puo' contenere virgolette e andare a capo.",
            listOf(Violazione(1, "Nessun allegato")),
            Rilevatore.violazioni("val q = \"\"\"Nessun allegato\"\"\"")
        )
        assertEquals(
            "Il testo dentro un template va letto: e' prosa che l'utente vede.",
            listOf(Violazione(1, "e' ora il tuo NIP-05.")),
            Rilevatore.violazioni("val s = \"\u0024name e' ora il tuo NIP-05.\"")
        )
        assertEquals(
            "Dentro \${...} c'e' codice, non prosa: `quota` e' una variabile.",
            emptyList<Violazione>(),
            Rilevatore.violazioni("val s = \"\${Math.min(100, (n / quota) * 100)}%\"")
        )
    }

    @Test
    fun `legge anche le stringhe cortissime senza spostare l'accoppiamento`() {
        // Filtrare le stringhe corte PRIMA di accoppiare le virgolette sposta
        // l'accoppiamento di uno e fa sparire le stringhe successive: nel sito
        // `': '` compare 1855 volte, quindi non e' un caso di laboratorio.
        val src = "mapOf(\n  \"a\" to \"1 giorno\",\n  \"b\" to \"2 settimane\"\n)"
        assertEquals(
            listOf(Violazione(2, "1 giorno"), Violazione(3, "2 settimane")),
            Rilevatore.violazioni(src)
        )
    }
}

/**
 * Le etichette degli appunti vengono dal dizionario.
 *
 * Perche' una regola a parte, e perche' guarda la POSIZIONE e non la lingua: il
 * rilevatore qui sopra cerca testo **italiano**, e da quando l'inglese e' la
 * lingua di default un'etichetta inglese scritta dentro il codice non lo fa
 * scattare. Ma l'etichetta della clipboard la vede l'utente — da Android 13 il
 * sistema la mostra nell'anteprima degli appunti — quindi deve passare dal
 * dizionario come tutto il resto.
 *
 * Questa lacuna e' stata trovata cosi': `newPlainText("Diagnostica relay", ...)`
 * e `newPlainText("invito", ...)` erano in giro mentre l'app parlava inglese, e
 * il guardiano era verde. La seconda era pure dichiarata fra le `ECCEZIONI` con
 * una motivazione falsa: «non la vede nessuno». La si vede.
 */
class EtichetteAppuntiTest {

    /**
     * Etichette letterali ammesse, per file. Sono identificatori di protocollo e
     * nomi di specifica usati come etichetta tecnica, non prosa da tradurre.
     */
    private val ammesse: Map<String, Set<String>> = mapOf(
        "com/flectos/ui/nip05/Nip05Screen.kt" to setOf("invoice"),
        "com/flectos/ui/settings/PurchaseUi.kt" to setOf("bolt11"),
        "com/flectos/ui/auth/LoginScreen.kt" to setOf("nostrconnect", "nsec"),
        "com/flectos/ui/settings/SettingsCategoryScreens.kt" to setOf("npub", "inbox"),
        // Il nome del prodotto: non si traduce, come «Nostr» e «Blossom».
        "com/flectos/ui/chat/ChatScreen.kt" to setOf("flectos"),
        "com/flectos/ui/chat/GroupChatScreen.kt" to setOf("flectos"),
    )

    private val radice: File by lazy {
        listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
            .firstOrNull { it.isDirectory }
            ?: error("Non trovo `src/main/kotlin`.")
    }

    @Test
    fun `nessuna etichetta degli appunti scritta a mano`() {
        val trovate = mutableMapOf<String, MutableSet<String>>()
        radice.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val etichette = etichetteLetterali(file.readText())
            if (etichette.isNotEmpty()) {
                val rel = radice.toPath().relativize(file.toPath()).toString()
                trovate.getOrPut(rel) { mutableSetOf() } += etichette
            }
        }
        val nonDichiarate = trovate
            .mapValues { (file, etichette) -> etichette - ammesse[file].orEmpty() }
            .filterValues { it.isNotEmpty() }

        assertEquals(
            "Queste etichette degli appunti sono scritte a mano nel codice: " +
                "l'utente le vede nell'anteprima degli appunti, quindi vanno nel " +
                "dizionario. Se sono identificatori di protocollo, dichiarale in " +
                "`ammesse` con il motivo.",
            emptyMap<String, Set<String>>(),
            nonDichiarate,
        )

        // Anche al contrario: un'ammissione rimasta li' senza la sua stringa e'
        // una promessa vecchia, e nasconde l'etichetta che qualcuno rimettera'.
        val dichiarate = ammesse.flatMap { (file, voci) -> voci.map { file to it } }.toSet()
        val usate = trovate.flatMap { (file, voci) -> voci.map { file to it } }.toSet()
        assertEquals(
            "Ci sono etichette ammesse che nel codice non esistono piu': vanno tolte.",
            emptySet<Pair<String, String>>(),
            dichiarate - usate,
        )
    }

    @Test
    fun `la regola vede un letterale e non una risorsa`() {
        assertEquals(
            listOf("invito"),
            etichetteLetterali(
                """
                clipboard.setPrimaryClip(ClipData.newPlainText("invito", link))
                clipboard.setPrimaryClip(ClipData.newPlainText( "", x))
                """.trimIndent()
            ),
        )
        assertEquals(
            emptyList<String>(),
            etichetteLetterali("""ClipData.newPlainText(context.getString(R.string.k), x)"""),
        )
        // FL-52: anche la funzione condivisa dei segreti, altrimenti spostare
        // un'etichetta li' la farebbe sparire dal controllo.
        assertEquals(
            listOf("nostrconnect"),
            etichetteLetterali("""copiaSegretoNegliAppunti(context, "nostrconnect", ncUri, scope)"""),
        )
        assertEquals(
            listOf("nsec"),
            etichetteLetterali("""copiaSegretoNegliAppunti( context,  "nsec" , nsec, scope)"""),
        )
    }
}

/**
 * Il primo argomento di `ClipData.newPlainText(` quando e' un letterale.
 *
 * Non usa il lexer del rilevatore di proposito: quello serve a distinguere il
 * testo dai commenti, qui basta guardare cosa segue la parentesi. Un
 * `newPlainText(` dentro un commento verrebbe segnalato — e va bene, perche' il
 * messaggio dice esattamente dove guardare.
 */
internal fun etichetteLetterali(src: String): List<String> {
    // FL-52: due modi di scrivere un'etichetta, una sola regola. Il secondo e'
    // `copiaSegretoNegliAppunti(context, "etichetta", segreto, scope)`, la funzione
    // condivisa che ha unificato nsec e codice di pairing: senza questo ramo il
    // guardiano smetterebbe di vedere le etichette proprio mentre le si sposta li'
    // (la sua prima esecuzione dopo il refactor ha detto esattamente questo:
    // "etichette ammesse che nel codice non esistono piu'").
    val fuori = mutableListOf<String>()
    for (marcatore in listOf("newPlainText(", "copiaSegretoNegliAppunti(")) {
        var i = 0
        while (true) {
            val j = src.indexOf(marcatore, i)
            if (j < 0) break
            var k = j + marcatore.length
            if (marcatore == "copiaSegretoNegliAppunti(") {
                // Primo argomento: il Context. L'etichetta e' dopo la prima virgola.
                val virgola = src.indexOf(',', k)
                if (virgola < 0) { i = j + 1; continue }
                k = virgola + 1
            }
            while (k < src.length && src[k] == ' ') k++
            if (k < src.length && src[k] == '"') {
                val fine = src.indexOf('"', k + 1)
                val testo = if (fine > 0) src.substring(k + 1, fine) else ""
                // Una stringa vuota non e' testo: e' l'idioma che SVUOTA gli appunti
                // (`newPlainText("", "")`), e non c'e' niente da tradurre.
                if (testo.isNotEmpty()) fuori += testo
            }
            i = j + 1
        }
    }
    return fuori
}
