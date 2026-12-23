# Schemi Room esportati — perché sono qui, e perché i nomi restano

Questa cartella contiene lo schema del database locale, un file per versione
(`16.json`, `17.json`, `18.json`, …), esportato da Room a ogni build. Non è un
artefatto dimenticato nel repository: **è committato di proposito**.

## A cosa serve

Room sa scrivere una migrazione solo se conosce la forma *precedente* del
database. Il file della versione N è ciò che permette di scrivere e **testare**
la migrazione N → N+1 (`MigrationTestHelper` la applica a un database vero e
confronta il risultato con lo schema atteso): senza, una migrazione si scrive a
intuito e si scopre rotta sul dispositivo di un utente, che è il posto peggiore.
`17.json` è servito esattamente a questo per la migrazione di FL-37 (chiave
composta dei tombstone), e `18.json` servirà per la prossima.

## Cosa rivela, e perché non è una fuga

Rivela i **nomi delle colonne**, non i valori: i valori stanno in un database
SQLCipher, cifrato at-rest. E i nomi non sono un segreto di questa cartella —
sono nelle classi di `app/src/main/kotlin/com/flectos/data/local/entities/`,
cioè nello stesso repository, e in Room il nome della colonna **è** il nome
della proprietà Kotlin (`@ColumnInfo` qui non rinomina mai: si usa solo per i
valori di default). Chi può leggere questo file può leggere `MessageEntity.kt`,
che dice le stesse cose con più contesto. Il file non viaggia nemmeno
nell'APK: è un artefatto di build.

## Perché i nomi restano così (FL-77, audit 2026-09-21)

Il registro segnalava «lo schema committato rivela i nomi delle colonne del
materiale di chiave» (`mediaKey`, `mediaNonce`, `group_keys.keyHex`,
`pending_group_invites.keyHex`). La decisione è **tenerli**, per due ragioni:

1. **Rinominare non nasconde niente.** I nomi sono nelle entità Kotlin dello
   stesso repository. Per far sparire la parola `mediaKey` dal repository
   bisognerebbe rinominare le *proprietà*, non solo le colonne — e allora il
   codice direbbe `k1`, `k2`, cioè oscurità: chi legge il codice capisce comunque
   cosa contiene quel campo dal suo uso.
2. **Rinominare rompe i backup, in silenzio.** `BackupRepository` ricostruisce le
   righe con `rowJsonToEntity(json, XEntity::class.java)`: Gson mappa per **nome
   di proprietà**, e il nome della proprietà è il nome della colonna. Un backup
   scritto prima della rinomina avrebbe la chiave `mediaKey`, che non
   corrisponderebbe più a nessuna proprietà: il campo tornerebbe **nullo**, senza
   errore. Perdita silenziosa di chiavi media e di gruppo al ripristino, in cambio
   di niente.

Il costo di una rinomina sarebbe quindi una migrazione Room più la rottura del
formato dei backup; il beneficio, zero. Se un giorno servisse davvero (per
esempio perché il repository diventa pubblico e si vuole ridurre ciò che
racconta), la strada non è rinominare le colonne ma **ripensare cosa il client
conserva in locale** — una decisione di prodotto, non una migrazione.

## Il guardiano

`app/src/test/kotlin/com/flectos/data/local/SchemaRoomTest.kt` confronta lo
schema committato con le entità, in entrambe le direzioni: una proprietà aggiunta
senza migrazione, o una colonna che non esiste più nel codice, sono rosse lì
prima di diventare un crash sul dispositivo.
