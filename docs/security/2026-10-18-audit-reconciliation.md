# Flectos — confronto con gli audit aggregati

Avvio: 18 ottobre 2026. Aggiornato: 19 ottobre 2026. Stato locale del nuovo branch `sec/audit-corrections-2026-10-18` nei repository web e Android.

## Esito

**Non è corretto confermare che tutti gli 86 punti siano vulnerabilità eliminate e verificate in ambiente reale.** Le correzioni del codice e le relative prove locali vanno distinte dai rischi accettati, dalle premesse ridimensionate e dai controlli esterni ancora mancanti.

Sono stati confrontati i due aggregati `security-audit-aggregato-2026-09-21.md` e `security-audit-aggregato-2026-09-22.md`, il registro canonico `security-problemi-reali-consolidato-2026-09-22.md`, il piano, lo stato e il consuntivo di DeepSeek. Questi documenti originali restano nell’archivio `Flectos (progetto completo)/`, esterno ai due repository. Gli ID FL sono quelli del registro canonico: gli ID AGG dei due aggregati non sono intercambiabili.

Il consuntivo storico classifica **74 chiusi, 11 premesse corrette, 1 aperto, totale 86**. Lo script originale `node verifica-conteggi.mjs` conferma l’aritmetica. Verifica i conteggi documentali, non la correttezza del software. La riconciliazione corrente ha riletto i percorsi pertinenti nel codice e ha trovato ulteriori lacune anche tra le voci marcate «chiuse».

## Correzioni della revisione corrente

Le correzioni R01–R13, FL12 e FL85 sono descritte nel rapporto `2026-10-18-remediation.md`, conservato in `docs/security/` di entrambi i repository. I primi commit del nuovo branch sono web `ade5f53900362e698d12ce6cddeb9144172548a2` e Android `e6bec396c70ec3f493fe4a3343d55429c09003cc`.

Il confronto con il registro completo ha inoltre richiesto:

- **FL18 — gara sul nome nuovo:** inserimento condizionale; due richieste concorrenti non provocano più un errore UNIQUE trasformato in 500. Una sola vince, l’altra riceve 409.
- **FL02 — pagamenti e rinnovi:** un pagamento non accreditato viene registrato come orfano anche quando il nome è già attivo; il registro dei pagamenti distingue i webhook ripetuti. Limiti al conio e aggiornamenti condizionali proteggono anche i rinnovi, oltre alle prenotazioni. La UI NIP-05 gestisce il pagamento precedente riconciliato senza chiedere una seconda fattura. I pagamenti tardivi di fatture sostituite restano soggetti a gestione manuale, con registrazione esplicita.
- **FL06 — dati legacy in chiaro:** oltre a impedire nuove scritture in chiaro quando manca la chiave, il rimedio ora ricifra i campi sensibili già persistiti e i metadati già associati all’identità. La ricifratura rispetta cancellazioni concorrenti, cambio account e opt-out.
- **FL76 — README Android:** corrette entrambe le lingue, che affermavano ancora che la cache decifrata non fosse svuotata al blocco. Il codice esegue già lo svuotamento; non è una garanzia di cancellazione forense dei file.

## Punti chiusi nel registro come limiti accettati

Queste nove voci fanno parte dei 74 «chiusi», ma il comportamento sottostante permane. Le dichiarazioni approvate il 23 settembre sono registrate nel progetto; non sono nuove approvazioni richieste da questa revisione.

| FL | Limite che rimane | Evidenza attuale |
|---|---|---|
| 14 | Indici strutturali e pubkey del grafo sociale in chiaro at-rest | Web `src/lib/db/database.ts`, `privacy.limits.grafo` |
| 35 | Keystore Android non vincolato a un’autenticazione utente; il blocco non equivale al logout | Android `domain/crypto/KeystoreSecretCrypto.kt`; web `privacy.limits.atrest` |
| 55 | CSP ammette origin HTTPS arbitrari per i servizi configurabili | Web `public/_headers`, `privacy.limits.esterni` |
| 56 | La pubkey resta nello userHandle della passkey e nel portachiavi di piattaforma | Web `src/lib/auth/passkey.ts` |
| 57 | Segreti delle subscription push conservati in chiaro in D1 | Web migrazione push, `privacy.limits.push` |
| 58 | STUN Cloudflare resta tra i server ICE predefiniti | Web `src/lib/calls/iceServers.ts`, `privacy.limits.stun` |
| 71 | L’operatore inbox vede la pubkey nel percorso della richiesta | Web `privacy.limits.inbox` |
| 72 | Il nome del mittente può comparire nelle notifiche di sistema | Web `privacy.limits.notifiche`; Android README |
| 74 | I DM non acquisiscono forward secrecy o recupero dopo compromissione della chiave | Web `privacy.limits.fs` |

La mera pubblicazione di queste dichiarazioni non rimuove tali esposizioni. Eliminare grafo strutturale o introdurre forward secrecy richiederebbe un progetto ulteriore di schema/protocollo, non una correzione locale equivalente alle altre.

## Undici voci riclassificate: portata effettiva

| FL | Interpretazione sostenuta dalle prove disponibili |
|---|---|
| 11 | La misura storica del 24 settembre attribuisce il blocco degli indirizzi privati all’egress Cloudflare. La guardia applicativa non esegue IP pinning: la difesa dipende dalla piattaforma. Nessuna nuova misura live in questa revisione. |
| 15 | La verifica dei gift wrap avviene nei consumatori del trasporto inbox. |
| 17, 20 | L’AEAD mantiene il confine di autenticità descritto nel rimedio, ma il residuo di indisponibilità è accettato. Non si afferma la ricostruzione rigorosa di ogni ID o l’obbligatorietà di ogni hash media. |
| 19 | Nel ramo corrente rimane React Router 6.x; il progetto limita i percorsi di navigazione con un controllo dei call site. La classificazione storica non equivale ad aggiornamento della dipendenza né a un nuovo censimento degli advisory online. |
| 29 | Il controllo advisory CI resta deliberatamente non bloccante. È una scelta dichiarata. |
| 36 | Le opzioni privacy delle chiamate sono condizionate alla disponibilità di TURN, con avviso nella UI. |
| 62 | La cache Wrangler citata era ignorata e non conteneva credenziali tracciate. |
| 64 | La conservazione dei vecchi precache evita di rompere le PWA aperte; il consumo di disco resta. |
| 77 | I nomi delle colonne Room sono già dichiarati nelle entità del repository; la loro pubblicazione non rivela il materiale segreto. |
| 86 | La rotazione all’ingresso protegge la storia dei gruppi chiusi. I gruppi aperti condividono deliberatamente la chiave corrente; `since: 0` e il relativo costo di banda rimangono. |

## Verifiche e condizioni ancora aperte

- **FL73 è ancora aperto:** 11 test strumentati Android compilati, mai eseguiti qui. Non sono disponibili né un dispositivo ADB né KVM. I test JVM non provano AndroidKeyStore, SQLCipher su device o il comportamento del sistema operativo.
- **FL13 richiede verifica della configurazione GitHub:** il job usa `environment: release`, ma senza Required reviewers configurati nelle impostazioni non c’è un’approvazione obbligatoria. Il file stesso lo dichiara. La configurazione remota non è stata verificata.
- **FL67 ha il meccanismo di verifica nel repository, non una conferma della produzione:** manifest, script e workflow sono presenti. Occorrono un’esecuzione autenticata e il confronto dei binding effettivi. La pianificazione del workflow si attiva sul branch di default.
- **WebAuthn fisico, signer NIP-46 reali, chiamate/video/TURN, notifiche su telefono e provider di pagamento reale** restano prove di integrazione non svolte. Le firme, le condizioni di gara e il database sono coperti localmente; il trasporto del provider è simulato.
- **FL16:** aggiornamento del limite atomico nel codice, ma resta il comportamento fail-open dichiarato quando D1 fallisce. La concorrenza e gli header Functions di FL28 non sono stati verificati su Cloudflare pubblicato.
- **FL09 e FL10:** l’anti-rollback dell’escrow ha un floor di sessione; non protegge contro l’omissione del record più recente su un dispositivo senza memoria precedente. Il versionamento dei blob passkey non revoca le copie cifrate storiche e non introduce un TTL distruttivo.
- **FL12:** timestamp monotoni locali e rifiuto degli eventi vecchi non introducono un ordinamento distribuito tra amministratori simultanei. Il 20 ottobre l’utente ha confermato il rifiuto dei controlli di gruppo il cui timestamp viene modificato dal signer, con errore visibile. Il seguito è descritto in [timestamp dei signer](2026-10-20-group-signer-timestamps.md).
- **FL01:** quota, segnalazione e pulizia selettiva sono il comportamento confermato dall’utente. Il flooding può ancora saturare la quota e bloccare nuovi messaggi; il server non distingue il mittente reale dei wrap cifrati.
- **FL43 e osservazione web correlata:** su Android le sottoscrizioni personali DM vengono limitate; gruppi e chiamate conservano l’eccezione BRIDGE verso relay di scoperta. Sul web la discovery dei DM esterni rimane una scelta documentata. Non si promette assenza di metadati sui relay.
- **FL51 e FL54:** la cancellazione inbox è best effort con nota di retention se il relay non risponde. I token Blossom senza binding al server rimangono accettati secondo la scelta di compatibilità descritta nel consuntivo; restano la finestra di replay e l’assenza di dedup.
- **FL68, FL79, FL82:** monitoraggio pin, checksum/provenienza delle dipendenze e firma Sigstore sono meccanismi presenti. Non sono una nuova release firmata verificata né una certificazione di assenza di vulnerabilità native.
- **Metriche UX del piano:** strumentazione predisposta, senza una raccolta reale o un’accettazione misurata delle soglie.

## Rilascio

Tutto il lavoro riguarda branch locali. Nessun push, merge, deploy o modifica ai dati di produzione. Prima di pubblicare le Functions occorre applicare le migrazioni D1 **0018 e 0019** e coordinare worker e client per il nuovo PURGE selettivo. La migrazione Android Room **18→19** è inclusa nel codice.

## Prove finali

| Prova | Esito |
|---|---|
| Suite web finale sul codice congelato | **155 file, 1.796 test passati**, exit 0 |
| Build client + Functions + service worker | **Passa**, exit 0 |
| Browser Chromium, WebCrypto/worker/IndexedDB reali | **37/37**, nessun errore di pagina o collegamento esterno |
| Nuove regressioni payment/concorrenza, incluse nella suite completa | **30/30**, 5 file; firme NIP-98 e SQLite reali, provider HTTP simulato |
| Sweep e metadati legacy, incluse nella suite completa | **65/65**, 5 file mirati; anche verifica browser sui dati realmente persistiti |
| Android, verifiche del 18 ottobre sul codice funzionale invariato | **367 test per debug e release**, build e lint con verifica dipendenze rigorosa; 11 instrumented compilati ma non eseguiti |
| Controllo whitespace finale | **Passa** in entrambi i repository |

Le verifiche Android non sono state rieseguite dopo le sole correzioni editoriali e di whitespace. Il rapporto delle correzioni conserva i risultati del worker inbox reale locale e i limiti di ciascuna prova. I log `web-audit-reconciliation-*`, il JSON browser, lo script riproducibile e i rapporti mirati sono nell’archivio locale `review-codex-2026-10-17/prove/`; le copie dei due rapporti in `docs/security/` sono versionate in entrambi i repository. Il suffisso 2026-10-18 dei file identifica l’avvio della revisione; l’ultima esecuzione web è del 19 ottobre (Europe/Zurich).
