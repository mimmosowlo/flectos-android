# Flectos — timestamp dei signer nei gruppi grandi

Data: 20 ottobre 2026. Intervento successivo alla decisione dell’utente di rifiutare un aggiornamento di gruppo se il signer cambia il timestamp richiesto e di mostrare un errore visibile.

## Comportamento

- Per i controlli di gruppo **39100 e 39101** il timestamp restituito deve coincidere con quello richiesto. Il timestamp ordina gli aggiornamenti; modificarlo può rendere due cambiamenti indistinguibili o far rifiutare un roster valido come obsoleto.
- **Web:** lo snapshot di kind e timestamp viene acquisito prima di attendere il signer, così nemmeno una modifica in-place del template da parte dell’estensione elude il controllo. La firma dei controlli viene preparata prima di persistere le modifiche o distribuire le chiavi. Il rifiuto non avanza `applied`; la riserva `issued` resta distinta. Il comportamento è applicato ai signer browser e NIP-46; i controlli sulle firme locali restano coerenti.
- Creazione, aggiunta/rimozione membri, rotazione e modifica nome/foto propagano il rifiuto all’interfaccia. Gli errori sono mostrati anche per l’approvazione manuale di una richiesta di ingresso. Il messaggio segue la lingua corrente, italiano o inglese. Anche i rifiuti durante operazioni automatiche web (uscita di un membro, ingresso in un gruppo aperto) producono un avviso non bloccante, legato all’identità attiva.
- Lo stato del gruppo viene ricontrollato dopo l’attesa del signer e prima della scrittura; rimozione, cambio account, chiavi o roster cambiati impediscono di adottare un controllo preparato su uno stato superato. I contatori dei messaggi non vengono sovrascritti dal vecchio snapshot. La sezione serializzata delle modifiche non comprende l’attesa del signer.
- **Android:** il binding delle risposte Amber e NIP-46 rifiuta timestamp differenti sui medesimi kind. L’emissione attuale dei metadati 39100 riserva un timestamp monotono, firma prima della scrittura Room e usa un aggiornamento condizionale che conserva contatori e stato non correlato. Il rifiuto viene mostrato nel pannello del gruppo con un dialogo localizzato.
- La policy preesistente del timestamp per gli altri kind resta invariata. Non sono state introdotte nuove migrazioni del database.

## Compatibilità e limiti

Un signer che riscrive il timestamp dei controlli di gruppo non può completare quelle operazioni; l’interfaccia invita a usarne uno che rispetti la richiesta. Questo è il vincolo confermato dall’utente. Non è stato introdotto un nuovo ordinamento distribuito fra amministratori indipendenti.

La preparazione prima del commit evita le modifiche locali causate da questo specifico rifiuto. Non rende atomica la consegna distribuita: un problema di rete successivo può ancora lasciare una pubblicazione parziale. Restano i comportamenti precedenti di recupero/best effort per altri errori di firma/pubblicazione web. Su Android un errore successivo alla scrittura locale viene descritto senza promettere un rollback.

I test browser usano un’estensione simulata che firma eventi reali e poi altera deliberatamente il timestamp. Non sono un’esecuzione con un signer esterno fisico. I test JVM/Room non sostituiscono i test strumentati su dispositivo (FL73).

## Verifiche

- Web: **157 file, 1.821 test passati**; build client/Functions/service worker riuscita.
- Browser Chromium reale: **13 controlli passati**, inclusi errori visibili in tutte le azioni, cambio lingua, conservazione di dati/chiavi e assenza di pubblicazioni per gli aggiornamenti rifiutati. Nessun errore di pagina o collegamento esterno.
- Android: **60 suite, 376 test per ciascuna variante debug e release**, zero failure/error/skip; i 9 nuovi test specifici passano. APK debug compilato e lint debug con **0 errori e 96 avvisi**. Verifica dipendenze rigorosa mantenuta durante tutte queste prove.
- Verifica dipendenze Android mantenuta rigorosa. Aggiunti cinque checksum di metadati precedentemente mancanti: quattro POM Guava parent (33.0.0, 33.2.1, 33.3.1 e 33.4.8, varianti jre) verificati tramite SHA-1 ufficiale Maven Central e SHA-256 calcolato dai POM corrispondenti; il modulo JUnit BOM 5.10.2 è verificato tramite SHA-256 ufficiale. Tutti i 1.473 artefatti già registrati mantengono gli hash precedenti.

I log, la fixture browser e la provenienza dei checksum sono nell’archivio locale `Flectos (progetto completo)/review-codex-2026-10-17/prove/signer-timestamps-2026-10-20/`, esterno ai repository Git. Nessun push, deploy o intervento sui dati di produzione è stato eseguito da questa attività.
