# Flectos — correzioni della revisione di sicurezza

Avvio: 18 ottobre 2026. Aggiornato: 19 ottobre 2026. Questo rapporto aggiorna la revisione del 17 ottobre. La revisione originale e le prove sono conservate nell’archivio locale `Flectos (progetto completo)/review-codex-2026-10-17/`, esterno ai due repository.

## Stato del lavoro e dei commit

DeepSeek aveva già committato le modifiche revisionate sul branch `sec/rimedio-2026-09`: HEAD web `918a94fdd866c57353b9c3c85c0bb38bad9ef0c2`, HEAD Android `e3a5490b0125bd0cbf8772e765f8bb4b21d80b2e`. La revisione iniziale confrontava 46 commit web e 28 Android con i rispettivi `main` locali.

Le correzioni descritte qui sono salvate sul nuovo branch locale `sec/audit-corrections-2026-10-18` in ciascun repository, creato dai medesimi HEAD di DeepSeek. I primi commit sono web `ade5f53900362e698d12ce6cddeb9144172548a2` e Android `e6bec396c70ec3f493fe4a3343d55429c09003cc`; le ultime correzioni e la riconciliazione sono nei commit successivi del medesimo branch. Nessun push, merge, deploy o intervento sui dati di produzione. Sono stati usati soltanto account, chiavi, pagamenti e database sintetici per le prove.

**Correzioni R01–R16 completate e verificate, inclusi FL12 e FL85. Questo non equivale all’eliminazione di tutte le esposizioni degli 86 punti originali: vedere il [confronto con il registro completo](2026-10-18-audit-reconciliation.md). Resta da eseguire la verifica su dispositivo di FL73: l’ambiente disponibile non ha un device collegato né KVM.**

## Decisioni confermate dall’utente

- Aggiungere una passkey da una sessione aperta richiede di reinserire la nsec. L’accesso con passkey già registrate continua a usare il blob esistente; i blob legacy vengono migrati durante lo sblocco.
- A inbox piena si preserva lo storico e si rifiutano i nuovi messaggi, con segnalazione. Per liberare spazio la classificazione degli sconosciuti avviene sul client, dopo decifratura, usando la rubrica locale.

## Problemi corretti

| Riferimento | Correzione e comportamento risultante |
|---|---|
| **R01 — confine del worker** | Rimossa la funzione che cifrava la nsec già presente nel worker con parametri scelti dal chiamante. La registrazione passkey usa il segreto esplicitamente fornito. Il riavvolgimento legacy riguarda soltanto la chiave appena decifrata da quel blob. La derivazione DB restituisce un `CryptoKey` non estraibile e controlla l’identità attesa; l’escrow accetta soltanto la pubkey ricavata internamente dalla chiave del worker. Le operazioni asincrone controllano la generazione della chiave: ZEROIZE non può essere annullato da una risposta tardiva. |
| **R02 — consenso ai gruppi** | Il consenso e la compatibilità del tipo di gruppo sono verificati negli ingressi di chiavi, roster e metadati, su web e Android. I ruoli del primo invito non autorizzano altri aggiornamenti prima della conferma. Bloccati invii, reazioni, inoltri e modifiche amministrative prima del consenso. |
| **R03 — cambio account e chiavi** | Coda e stato in memoria legati all’identità originaria. Adozione della chiave senza flush anticipato; attivazione di database e auth nello stesso passaggio sincrono. L’apertura del nuovo DB conserva il precedente fino al completamento; un’apertura scaduta o superata non cambia più il DB attivo. Il worker rifiuta una derivazione etichettata con un’altra pubkey. Le scritture di A restano sospese quando è attivo B. Anche i metadati Zustand vengono separati durante la reidratazione: un account senza dati non eredita alias, rubrica o baseline precedenti; le letture chat ormai superate non ripopolano la UI della nuova identità. |
| **R04 — quota e pulizia inbox** | Eliminata l’eviction basata sulla pubkey effimera dei wrap. La quota piena produce un rifiuto esplicito e un avviso al titolare. Il server richiede ID espliciti da cancellare; scansione autenticata con paginazione stabile per ID. Il client preserva proprie copie, contatti, gruppi e contenuti non classificabili. Rubrica illeggibile o cambio account interrompono la pulizia. Testi italiani e inglesi aggiornati. |
| **R05 — routing Android** | “Relay connesso” non equivale più a “relay già destinatario del publish”. Un relay di scoperta dichiarato dal destinatario viene raggiunto anche se il publish generico lo aveva escluso. Ogni wrap dei gruppi Tipo A usa il percorso dei relay del relativo destinatario, anche per media, reazioni e cancellazioni. |
| **R06 — disattivazione cifratura** | L’opt-out riuscito abbassa anche il flag della policy e completa le scritture pendenti. Riscritti in chiaro i metadati persistenti oltre ai dati DB. Durante la conversione vengono sospese nuove scritture cifrate e attese quelle già in corso; gli aggiornamenti arrivati nel frattempo vengono poi salvati nella modalità scelta. Risposte tardive del signer, timeout e cambi account non possono reinstallare una chiave nella sessione sbagliata. |
| **R07 — roster obsoleti** | I gruppi rinviati sono subito visibili tramite uno stato in memoria, evitando bootstrap ripetuti additivi. L’ultimo roster valido resta un candidato senza autorità fino al consenso; alla conferma sostituisce la lista precedente. I messaggi di possibili nuovi membri vengono tenuti nel buffer limitato e rivalutati dopo il consenso, senza attribuire autorità anticipata; la UI ricarica i membri adottati. Aggiornamento e conferma condividono una sezione critica. Android conserva il candidato in SQLCipher con migrazione Room 18→19. Il backup canonico conserva i campi comuni e il web normalizza i campi ricevuti prima della persistenza. |
| **R08 — fattura di un altro piano** | Una prenotazione viva per un tier diverso produce HTTP 422 `ENTITLEMENT_PENDING_TIER_CONFLICT`, con tier reale e scadenza. Le finestre di acquisto inbox, chiamate e allegati mostrano il conflitto e permettono di riprendere il piano pendente. Non viene mostrata la vecchia fattura come appartenente al piano appena selezionato. |
| **R09 — verifica dipendenze Android** | Aggiunti i 26 artefatti mancanti, confrontati con checksum dei repository ufficiali. Conservati gli hash preesistenti e la verifica rigorosa. Corretti anche gli usi delle risorse Compose segnalati quando lint è tornato eseguibile, senza disabilitare il controllo. |
| **R10 — metadati inbox** | BUDGET e scansione richiedono NIP-42 sulla stessa socket. I NOTICE del titolare vengono inviati solo alle connessioni autenticate. |
| **R11 — push persi dal throttle** | Un invio finale resta in una coda SQLite persistente e viene eseguito tramite alarm anche dopo hibernation. Errori di rete e 503 causano retry con backoff. Il gateway non marca come notificati gli ID falliti; l’aggiornamento della subscription conserva la deduplicazione. |
| **R12 — cancellazioni annullate dal flush** | Cancellazioni per messaggio, conversazione, gruppo e totale annullano le scritture pendenti pertinenti, anche durante una cifratura asincrona. Anche un restore differito resta legato al proprio account e viene annullato dalle cancellazioni. Ricerca, allegati e riepiloghi vedono gli stessi messaggi in memoria della chat. |
| **R13 — falsi incassi orfani** | Un registro del pagamento accreditato viene aggiornato atomicamente dal trigger SQL che attiva/rinnova il nome. Webhook e cron concorrenti distinguono l’incasso già accreditato da quello realmente non attribuibile, anche dopo rinnovi successivi. |
| **FL12 — replay dei roster legacy** | La soglia temporale si applica anche ai payload senza versione. Emissioni consecutive sullo stesso dispositivo usano timestamp monotoni persistenti, inclusa la notifica di rimozione, per non perdere una rimozione emessa nello stesso secondo dell’invito. Nei gruppi piccoli, dopo una mutazione locale riuscita si avanza subito la baseline, senza attendere l’eco del relay, chiudendo anche quella finestra di replay. |
| **FL85 — relay del polling push** | Snapshot dei relay inviato dal client con body NIP-98 firmato, indipendente dai nomi NIP-05. Aggiornato a login, reload/sblocco e cambio selezione. Il cron non usa relay di fallback per snapshot assenti. Filtrate le inbox residue di altre identità prima della registrazione. Validazione SSRF prima delle connessioni, niente redirect; export e cancellazione account comprendono lo snapshot. |

Ulteriori correzioni emerse riconciliando il registro completo il 19 ottobre:

| Riferimento | Correzione aggiuntiva |
|---|---|
| **R14 / FL18 — prenotazione NIP-05 concorrente** | Il primo inserimento del nome usa un conflitto condizionale: due prenotazioni simultanee producono 201/409, senza errore UNIQUE/500. |
| **R15 / FL02 — rinnovi e orfani** | Il ledger distingue i webhook duplicati dagli incassi non accreditati anche per nomi attivi. Rinnovi NIP-05 e generici usano limiti al conio, riconciliazione della fattura già pagata e aggiornamento condizionale contro rinnovi/settlement concorrenti. La UI distingue il pagamento precedente accreditato da una nuova invoice. I pagamenti tardivi delle invoice sostituite restano gestiti manualmente tramite il registro orfani. |
| **R16 / FL06 — ricifratura legacy** | Alla disponibilità della chiave, sweep dei campi sensibili già in chiaro nel DB dell’identità attiva. WebCrypto fuori transazione e confronto del record dentro transazione evitano di sovrascrivere aggiornamenti o risuscitare cancellazioni; guardie su chiave, account, opt-out e generazione DB. I metadati in chiaro già associati all’identità si ricifrano durante la lettura, senza attendere una modifica utente. I blob non associati ad alcuna identità restano esclusi perché l’owner è ambiguo. |

Corrette inoltre le aspettative dei test che dipendevano dalla lingua italiana implicita: i quattro file interessati ora impostano esplicitamente la lingua della fixture.

## Verifiche eseguite

| Verifica | Risultato |
|---|---|
| Suite web standard `npm test`, senza setup linguistico esterno | **155 file, 1.796 test passati; zero fallimenti** |
| `npm run build` | **Passa**: typecheck client e Functions, build Vite e service worker |
| Typecheck worker inbox e probe SSRF | **Entrambi passano** |
| Worker inbox reale locale, AUTH/REQ/EVENT/live/rate-limit | **9/9 controlli passati** |
| Nuovo test protocollo di pulizia contro workerd reale | **7/7 controlli passati**: autenticazione, rifiuto vecchio PURGE, scansione, cancellazione per ID e conservazione degli altri eventi |
| Limite condiviso, 160 eventi da 8 connessioni | **120 accettati, 40 rifiutati dal limite inbox, 0 dal limite per connessione** |
| Test specifici del vero cryptoWorker | **9 passati**, con WebCrypto reale; trasporto simulato e structuredClone |
| Browser reale / IndexedDB / worker | **37/37 controlli passati**, nessun errore di pagina o connessione esterna; inclusi metadati cifrati A→account nuovo→A e migrazione dei dati legacy con chiave del solo owner corretto |
| Unit test, lint e build Android con checksum rigorosi | **57 suite, 367 test passati per ciascuna variante debug/release**, zero failure/error/skip. Anche `test lint --no-daemon --build-cache` della CI passa. APK debug, release non firmata e test compilati; lint debug: 0 errori, 96 avvisi |
| Test strumentati Android | **11 compilati, non eseguiti**: ADB senza dispositivi; `emulator -accel-check` fallisce con exit 8 perché `/dev/kvm` è assente |

Le nuove regressioni permanenti coprono anche: consenso e aggiornamenti concorrenti dei gruppi, rimozione prima della conferma, readiness durante la reidratazione, account switch con coda A, cancellazione durante WebCrypto, opt-out con aggiornamenti simultanei, risposta tardiva del signer, migrazioni e codec del roster, quota/pulizia/push con SQLite reale, firme NIP-98 e race del settlement.

Log correnti e script riproducibili sono nella cartella `review-codex-2026-10-17/prove/` dell’archivio locale, inclusi il JSON della prova browser, i risultati JUnit debug/release e il confronto dei 26 nuovi checksum con la provenienza verificata. Il manifest `remediation-working-tree-manifest-2026-10-18.json` identifica con SHA-256 i file modificati verificati. I controesempi originali del 17 ottobre restano storici: alcuni assert descrivono intenzionalmente il difetto e non vanno interpretati come test della versione corretta.

## Prima di un eventuale rilascio

1. Applicare le migrazioni D1 **0018_nip05_settled_payments.sql** e **0019_push_relay_snapshots.sql** prima di pubblicare le Pages Functions aggiornate. Le migrazioni non sono state applicate in produzione.
2. Pubblicare insieme i client compatibili con la pulizia selettiva e il worker. Il vecchio comando PURGE senza ID viene rifiutato in modo sicuro. Le tabelle della coda push nel Durable Object si creano automaticamente.
3. La migrazione Room 18→19 è inclusa nell’app. Le subscription push precedenti ricevono lo snapshot dall’app aggiornata; finché non lo forniscono, il cron evita il polling verso relay non esplicitamente autorizzati.

## Limiti e comportamenti da conoscere

- Le scritture in attesa di una chiave e le copie di metadati conservate per passare fra identità restano **soltanto in memoria**. Sopravvivono al cambio account nella stessa sessione, ma vengono eliminate al logout o alla chiusura della pagina. L’avviso nell’app segnala il numero di scritture pendenti. Questo non equivale a un salvataggio duraturo senza chiave.
- La pulizia degli sconosciuti usa la rubrica **di questo dispositivo**. Il server non può riconoscere il mittente reale dal firmatario esterno del wrap; ciò che il client non riesce a classificare viene preservato. A inbox piena possono essere rifiutati anche nuovi messaggi dei contatti finché non viene liberato spazio: è la scelta confermata dall’utente.
- Il timestamp monotono evita collisioni locali consecutive; non introduce un nuovo protocollo di ordinamento distribuito per due amministratori/dispositivi che pubblicano simultaneamente. Questo limite dei roster replaceable resta distinto dal replay di eventi più vecchi, ora rifiutato.
- Il confine del worker elimina le capacità di esportazione individuate; non promette protezione totale da JavaScript arbitrario nella stessa origin. Il client conserva capacità di firma e decifratura necessarie all’app, incluso l’uso dell’escrow verso sé stesso.
- Non sono stati usati Cloudflare/D1 di produzione, provider di pagamento reale, autenticatore WebAuthn fisico o notifiche push su telefono. Le prove locali e i trasporti simulati non sostituiscono quelle verifiche operative.

Il confronto completo mantiene aperta la decisione di compatibilità sui signer esterni che cambiano il timestamp dei roster dei gruppi grandi; nessuna modifica dipendente da quella scelta è inclusa. FL13 richiede verifica dei Required reviewers su GitHub, FL67 dei binding effettivi di produzione.
