# Flectos Android

> Encrypted messaging, voice & video calls, and encrypted Drive — built on Nostr.  
> Messaggistica cifrata, chiamate vocali e video e Drive cifrato — costruiti su Nostr.

[![Status](https://img.shields.io/badge/status-beta-orange)](https://flectos.com)
[![Platform](https://img.shields.io/badge/platform-Android-green)](https://flectos.com)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

---

Flectos is an open-source communication app (native Android and Web/PWA) that
gives you full ownership of your keys, conversations, calls, and files. No
central server to trust. No account to create. Just your cryptographic keys and
the relays you choose.

Flectos è un’app di comunicazione open-source (Android nativa e Web/PWA) che ti
restituisce il controllo completo su chiavi, conversazioni, chiamate e file.
Nessun server centrale da cui dipendere, nessun account da registrare. Solo le
tue chiavi crittografiche e i relay che scegli tu.

Web/PWA companion: [flectos.com](https://flectos.com)

---

## Features / Funzionalità

**English**

- **End-to-end encrypted messaging (DMs & groups)**  
  One-to-one chats and encrypted groups (small and large, with explicit consent
  for group invites) sealed with NIP-17 / NIP-59 / NIP-44. Includes replies,
  emoji reactions (`kind:7`), best-effort delete for everyone (`kind:5`),
  disappearing messages (NIP-40), pinned messages, forwarding, multi-select,
  drafts, voice notes, encrypted attachments (`kind:15`), location sharing,
  media gallery, Markdown rendering, global and in-chat search, Saved Messages
  (self-DM), Message Requests for unknown senders, pin/mute/archive/mark-unread,
  and safety number verification.
- **Voice & video calls**  
  One-to-one WebRTC calls (`libwebrtc`) with NIP-AC signaling (draft spec,
  `kind:21059`) and optional TURN relay routing (entitlement or custom TURN
  server). Features a dedicated **Calls** tab in the bottom navigation bar
  (`Chat · Calls · Contacts · Settings`) with unread badge, All / Missed filter,
  search, quick voice/video callback, and New call dialog; full integration in
  the Chat list (sorted by latest message or call, call preview, missed-call
  unread badge); cross-device history sync via self-encrypted NIP-78
  (`kind:30078`, `d="flectos/calls"`); and encrypted offline missed-call traces
  (`kind:25056` inside `kind:1059`).
- **Encrypted Drive & file sharing**  
  Client-side AES-GCM encrypted storage on Blossom / NIP-96 servers, with safe
  size-bounded previews, indexing of chat attachments, shareable links keeping
  the decryption key in the URL fragment, and Android Share Sheet integration.
- **Cryptographic identity, Passkeys & multi-account**  
  Generate new Nostr keys or import an existing `nsec`, sign in with
  **Passkeys** (Android Credential Manager WebAuthn PRF, interoperable with the
  Web app), or connect external signers via **Amber (NIP-55)** and **Nostr
  Connect (NIP-46)**. Supports multi-account with isolated local databases per
  identity, NIP-05 verification, QR code sharing/scanning (CameraX + ZXing), and
  opt-in encrypted sync of contacts, nicknames, and block lists (NIP-51).
- **Cross-device encrypted backup & push notifications**  
  Encrypted Backup v2 (messages, groups, keys, and call history) with guided
  restore. Background notifications via **UnifiedPush** (all flavors, zero
  Google dependencies on FOSS builds) or **FCM** (Play builds), plus an
  optional dedicated inbox relay. Supports **Android Auto** messaging
  notifications (voice readout, voice reply, and mark as read via
  `NotificationCompat.MessagingStyle`, respecting notification privacy
  settings).
- **Encrypted local storage**  
  Messages are stored on-device in a SQLCipher database, and the key is held by
  the Android Keystore. That protects the FILE at rest — a stolen or powered-off
  device, a copy of the database — not the running app: whoever can run code as
  Flectos, or use the app while it is unlocked, reads what the app reads.
- **Biometric unlock, themes & languages**  
  Lock the app with fingerprint or face recognition. Supports Light / Dark /
  System themes and English / Italian UI.
- **Decentralized by design & open source**  
  Built on [Nostr](https://nostr.com). Ships with default relays so it works out
  of the box — the Flectos inbox and push relays among them — and you can point
  it at your own. Every line of code is public and auditable.

**Italiano**

- **Messaggistica cifrata end-to-end (DM e gruppi)**  
  Chat 1:1 e gruppi cifrati (piccoli e grandi, con consenso esplicito agli
  inviti) sigillati con NIP-17 / NIP-59 / NIP-44. Include risposte, reazioni
  emoji (`kind:7`), elimina per tutti best-effort (`kind:5`), messaggi effimeri
  a scadenza (NIP-40), messaggi fissati, inoltro, selezione multipla, bozze,
  note vocali, allegati cifrati (`kind:15`), condivisione posizione, galleria
  media, Markdown, ricerca globale e in chat, Messaggi salvati (self-DM),
  Richieste di messaggio per sconosciuti, fissa/silenzia/archivia/non letti e
  verifica del safety number.
- **Chiamate vocali e video**  
  Chiamate 1:1 WebRTC (`libwebrtc`) con segnalazione NIP-AC (spec in draft,
  `kind:21059`) e routing TURN opzionale (entitlement o server TURN
  personalizzato). Include la tab dedicata **Chiamate** nella barra inferiore
  (`Chat · Chiamate · Rubrica · Impostazioni`) con badge non viste, filtro
  Tutte / Perse, ricerca, richiama rapido voce/video e dialogo Nuova chiamata;
  integrazione nella lista Chat (ordinamento per ultimo messaggio o chiamata,
  anteprima chiamata, badge chiamate perse); sincronizzazione storico
  cross-device via NIP-78 auto-cifrato (`kind:30078`, `d="flectos/calls"`); e
  traccia cifrata per le chiamate perse offline (`kind:25056` in `kind:1059`).
- **Drive cifrato e condivisione file**  
  Archiviazione cifrata lato client (AES-GCM) su server Blossom / NIP-96, con
  anteprime protette da limiti di dimensione, indicizzazione degli allegati di
  chat, link condivisibili con chiave nel frammento dell’URL e integrazione con
  lo Share Sheet di Android.
- **Identità crittografica, Passkey e multi-account**  
  Genera nuove chiavi Nostr o importa una `nsec`, accedi con **Passkey**
  (Android Credential Manager WebAuthn PRF, interoperabile col Web) oppure
  collega signer esterni **Amber (NIP-55)** e **Nostr Connect (NIP-46)**.
  Supporta il multi-account con database isolati per identità, verifica NIP-05,
  scansione e condivisione QR (CameraX + ZXing) e sincronizzazione opt-in
  cifrata di rubrica, soprannomi e blocchi (NIP-51).
- **Backup cifrato cross-device e notifiche push**  
  Backup v2 cifrato (messaggi, gruppi, chiavi e storico chiamate) con
  ripristino guidato. Notifiche in background via **UnifiedPush** (tutte le
  varianti, zero dipendenze Google nelle build FOSS) oppure **FCM** (build
  Play), più relay inbox opzionale. Supporta le notifiche messaggi su
  **Android Auto** (lettura vocale, risposta vocale e segna come letto via
  `NotificationCompat.MessagingStyle`, nel rispetto delle impostazioni di
  privacy).
- **Archiviazione locale cifrata**  
  I messaggi sono salvati sul dispositivo in un database SQLCipher con chiave
  custodita nel Keystore Android. Questo protegge il FILE a riposo — un
  dispositivo rubato o spento, una copia del database — non l’app in
  esecuzione: chi può eseguire codice come Flectos, o usare l’app sbloccata,
  legge ciò che legge l’app.
- **Sblocco biometrico, temi e lingue**  
  Blocca l’app con impronta digitale o riconoscimento facciale. Supporta temi
  Chiaro / Scuro / Sistema e interfaccia in italiano e inglese.
- **Decentralizzata e open source**  
  Costruita su [Nostr](https://nostr.com). Include relay predefiniti (tra cui
  l’inbox e il push relay Flectos) per funzionare subito, e puoi configurare i
  tuoi. Ogni riga di codice è pubblica e verificabile.

---

## Download / Scarica

Requires **Android 8.0+ (API 26)**, **`arm64-v8a`**. Four distribution flavors
share the same `applicationId` and signing key: `play` (FCM, no self-updater),
`foss` (UnifiedPush only, no Google code, no self-updater), `directPlay`
(FCM + verified self-updater), and `directFoss` (UnifiedPush + verified
self-updater).

Richiede **Android 8.0+ (API 26)**, **`arm64-v8a`**. Quattro varianti di
distribuzione condividono `applicationId` e firma: `play` (FCM, nessun
self-updater), `foss` (solo UnifiedPush, zero codice Google, nessun
self-updater), `directPlay` (FCM + self-updater verificato) e `directFoss`
(UnifiedPush + self-updater verificato).

**Obtainium (recommended)**  
Install and keep Flectos updated directly from GitHub — no app store needed.

1. Install [Obtainium](https://github.com/ImranR98/Obtainium/releases).
2. Open Obtainium → **Add App**.
3. Paste the URL: `https://github.com/mimmosowlo/flectos-android`
4. Tap **Add** — Obtainium will fetch the latest release and install it.

Future updates will appear automatically inside Obtainium.

**F-Droid / Droid-ify (FOSS repository)**  
Install and update the `foss` flavor (zero Google Play Services, same signing key as GitHub releases) from the official personal F-Droid repository:

- Repository URL: `https://flectos.com/fdroid/repo`
- SHA-256 Fingerprint: `A569 2CA2 6F82 F468 9CDF F74B 80DB 8D3D 47D9 B534 9306 A2B4 FBB3 06EE 3C0E FBE9`
- QR code & one-tap deep link: [flectos.com/#/beta](https://flectos.com/#/beta)

**Verify what you downloaded (optional)**  
Every release ships `SHA256SUMS` and `SHA256SUMS.sigstore.json`. The checksum
tells you the file is intact; the signature tells you the checksum was produced
by this repository's release workflow — and therefore that the APK is the one
built from this source, and not a file with the same name.

```bash
# in the folder with the APK, SHA256SUMS and SHA256SUMS.sigstore.json
cosign verify-blob \
  --bundle SHA256SUMS.sigstore.json \
  --certificate-identity-regexp \
    '^https://github\.com/mimmosowlo/flectos-android/\.github/workflows/release\.yml@refs/tags/v' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  SHA256SUMS
sha256sum -c SHA256SUMS
```

The identity is this repository's release workflow at the tag you downloaded:
the same two commands work for every release. `cosign` is [Sigstore](https://www.sigstore.dev/)'s
CLI, and no private key is involved — the workflow signs with its own GitHub
identity. Obtainium does not check the signature: if you want the guarantee,
download the assets and check them yourself.

---

**Obtainium (consigliato)**  
Installa e mantieni Flectos aggiornato direttamente da GitHub — senza
bisogno di uno store.

1. Installa [Obtainium](https://github.com/ImranR98/Obtainium/releases).
2. Apri Obtainium → **Add App**.
3. Incolla l'URL: `https://github.com/mimmosowlo/flectos-android`
4. Tocca **Add** — Obtainium scarica l'ultima release e installa l'app.

Gli aggiornamenti futuri appariranno automaticamente dentro Obtainium.

**F-Droid / Droid-ify (repository FOSS)**  
Installa e aggiorna la variante `foss` (zero Google Play Services, stessa chiave di firma delle release GitHub) dal repository F-Droid personale ufficiale:

- URL repository: `https://flectos.com/fdroid/repo`
- Impronta SHA-256: `A569 2CA2 6F82 F468 9CDF F74B 80DB 8D3D 47D9 B534 9306 A2B4 FBB3 06EE 3C0E FBE9`
- QR code e link diretto: [flectos.com/#/beta](https://flectos.com/#/beta)

**Verifica di ciò che hai scaricato (facoltativa)**  
Ogni release pubblica `SHA256SUMS` e `SHA256SUMS.sigstore.json`. Il checksum dice
che il file è integro; la firma dice che quel checksum è stato prodotto dal
workflow di release di questo repository — cioè che l'APK è quello compilato da
questo sorgente, e non un file con lo stesso nome.

```bash
# nella cartella con APK, SHA256SUMS e SHA256SUMS.sigstore.json
cosign verify-blob \
  --bundle SHA256SUMS.sigstore.json \
  --certificate-identity-regexp \
    '^https://github\.com/mimmosowlo/flectos-android/\.github/workflows/release\.yml@refs/tags/v' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  SHA256SUMS
sha256sum -c SHA256SUMS
```

L'identità è il workflow di release di questo repository, al tag che hai
scaricato: gli stessi due comandi valgono per ogni release. `cosign` è la CLI di
[Sigstore](https://www.sigstore.dev/) e non c'è nessuna chiave privata da
custodire — il workflow firma con la propria identità GitHub. Obtainium non
controlla la firma: se ti serve la garanzia, scarica gli asset e verificali.

---

## Getting started / Come iniziare

**English**

1. Install the app.
2. Generate a new key pair, import your existing `nsec`, sign in with a
   Passkey, or connect Amber (NIP-55) / a NIP-46 remote signer.
3. Pick your relays (the defaults work out of the box).
4. Start chatting, calling, and storing encrypted files in Drive.

**Italiano**

1. Installa l'app.
2. Genera una nuova coppia di chiavi, importa la tua `nsec`, accedi con una
   Passkey oppure collega Amber (NIP-55) / un signer remoto NIP-46.
3. Scegli i tuoi relay (i default funzionano subito).
4. Inizia a scrivere, chiamare e archiviare file cifrati nel Drive.

---

## Protocol / Protocollo

Flectos implements the following Nostr Improvement Proposals and companion specs:

| Spec / NIP | Purpose |
|------------|---------|
| NIP-01 | Base protocol, profiles, event kinds |
| NIP-05 | DNS-based identity verification |
| NIP-09 | Best-effort delete for everyone (`kind:5` rumor) |
| NIP-17 / NIP-59 / NIP-44 | Sealed-sender DMs (`kind:14`), encrypted attachments (`kind:15`), and offline missed-call traces (`kind:25056` inside `kind:1059`) |
| NIP-19 | `npub` / `nsec` / bech32 entity encoding |
| NIP-25 | Emoji reactions (`kind:7` rumor) |
| NIP-40 | Message expiration / disappearing messages (outer `expiration` tag) |
| NIP-42 | Relay authentication (`AUTH`) |
| NIP-46 | Remote signing (Nostr Connect) |
| NIP-51 | Opt-in encrypted sync for contacts, nicknames, and mute/block lists |
| NIP-55 | External Android signer integration (Amber) |
| NIP-65 / `kind:10050` | Relay discovery and DM inbox relay lists |
| NIP-78 | Self-encrypted app data (`kind:30078`, including `flectos/calls` history sync and backup pointer) |
| NIP-96 / NIP-98 & Blossom (BUD-01/02) | Authenticated encrypted file uploads and Drive storage |
| NIP-AC (draft) | P2P WebRTC voice and video call signaling (`kind:21059`) |

---

## Built with

- [Kotlin 2.4](https://kotlinlang.org) + [Jetpack Compose](https://developer.android.com/compose) (Material 3)
- [Hilt](https://dagger.dev/hilt/) (dependency injection)
- [Room](https://developer.android.com/training/data-storage/room) + [SQLCipher](https://www.zetetic.net/sqlcipher/) (encrypted local database)
- [Bouncy Castle](https://www.bouncycastle.org) (Schnorr / secp256k1 cryptography)
- [OkHttp](https://square.github.io/okhttp/) (WebSocket relay connections & HTTP)
- [Coil 3](https://coil-kt.github.io/coil/) (image loading)
- [`io.github.webrtc-sdk:android`](https://github.com/webrtc-sdk/webrtc) (prebuilt WebRTC for voice & video calls)
- [CameraX](https://developer.android.com/media/camera/camerax) + [ZXing](https://github.com/zxing/zxing) (QR scanning and generation)
- [AndroidX Biometric](https://developer.android.com/jetpack/androidx/releases/biometric) & [Credential Manager](https://developer.android.com/identity/sign-in/credential-manager) (biometric lock & Passkeys)
- [UnifiedPush](https://unifiedpush.org/) (+ Firebase Cloud Messaging on Play flavors only)

---

## Build from source / Compilare dal sorgente

Requirements: Android Studio Ladybug or later, JDK 17+.

```bash
git clone https://github.com/mimmosowlo/flectos-android.git
cd flectos-android
```

Build one of the four distribution flavors:

```bash
./gradlew assemblePlayRelease        # Google Play (FCM, no self-updater)
./gradlew assembleFossRelease        # F-Droid / FOSS (UnifiedPush only, no Google code)
./gradlew assembleDirectPlayRelease  # Direct beta (FCM + verified self-updater)
./gradlew assembleDirectFossRelease  # Direct beta (UnifiedPush + verified self-updater)
```

| Flavor | Push | Google dependencies | Self-updater |
|--------|------|---------------------|--------------|
| `play` | FCM + UnifiedPush | Yes | No |
| `foss` | UnifiedPush | No | No |
| `directPlay` | FCM + UnifiedPush | Yes | Yes |
| `directFoss` | UnifiedPush | No | Yes |

> **Android Auto note / Nota Android Auto:** All four flavors include only a passive XML manifest descriptor (`com.google.android.gms.car.application` pointing to `@xml/automotive_app_desc` with `<uses name="notification" />`) for messaging notifications, with zero Google Play Services SDKs or proprietary libraries in `foss` and `directFoss`. When installing from F-Droid or direct APKs (outside Google Play), enable *Unknown sources* in Android Auto developer settings.  
> Tutte e quattro le varianti includono solo un metadato XML passivo nel manifest (`com.google.android.gms.car.application` verso `@xml/automotive_app_desc` con `<uses name="notification" />`) per le notifiche dei messaggi, senza alcun SDK o libreria Google Play Services in `foss` e `directFoss`. Per installazioni fuori da Google Play (F-Droid o APK diretti), abilita *Origini sconosciute* nelle impostazioni sviluppatore di Android Auto.

---

## Contributing / Contribuire

All contributions are welcome — bug reports, feature suggestions,
translations, and code.

Ogni contributo è benvenuto: segnalazioni di bug, idee, traduzioni e codice.

1. Fork the repository.
2. Create a branch: `git checkout -b feature/my-feature`
3. Commit your changes and open a Pull Request.

---

## What this does NOT protect / Cosa NON protegge

Encryption is specific: it protects some things and not others. These are the
limits, stated the same way in both languages.

- **Metadata.** Relays see that a message was published, when, and how big it
  is, and the inbox relay learns which pubkey is being fetched (the pubkey is in
  the URL path). Flectos does not hide the social graph: the app ships with
  default discovery relays, and hiding your network address during calls needs a
  TURN entitlement.
- **A compromised or unlocked device.** The database key lives in the Android
  Keystore and is not bound to a user authentication prompt. Anyone who can run
  code as Flectos — malware with the app's privileges, a rooted device — reads
  what the app reads. At-rest encryption is not a defence against that.
- **Decrypted files in the cache.** Files you open or preview (chat media, Drive
  previews) are decrypted into the app's cache directory in the clear. They are
  removed when the app locks, at logout and by "delete all local data".
- **Notification previews.** The notification title carries the resolved name of
  the sender, so it is visible on the lock screen unless you disable
  notifications for Flectos in the system settings.

**Italiano**

La cifratura è specifica: protegge alcune cose e non altre. Questi sono i
limiti, negli stessi termini.

- **Metadati.** I relay vedono che un messaggio è stato pubblicato, quando e
  quanto è grande, e il relay inbox apprende quale pubkey viene richiesta (la
  pubkey sta nel percorso dell'URL). Flectos non nasconde il grafo sociale:
  l'app usa relay di discovery predefiniti, e nascondere l'indirizzo di rete
  durante le chiamate richiede un entitlement TURN.
- **Dispositivo compromesso o sbloccato.** La chiave del database sta nel
  Keystore di Android e non è legata a un prompt di autenticazione. Chi può
  eseguire codice come Flectos — malware con i privilegi dell'app, un device
  con root — legge ciò che legge l'app. La cifratura at-rest non è una difesa
  contro questo.
- **File decifrati in cache.** I file che apri o vedi in anteprima (media delle
  chat, anteprime del Drive) vengono decifrati in chiaro nella cache dell'app.
  Si rimuovono quando l’app si blocca, al logout e con "cancella tutti i dati
  locali".
- **Anteprime delle notifiche.** Il titolo della notifica porta il nome risolto
  del mittente: è visibile nella schermata di blocco, a meno che tu non
  disattivi le notifiche di Flectos dalle impostazioni di sistema.

---

## Security / Sicurezza

Found a vulnerability? Please report it privately before opening a public
issue.

Hai trovato una vulnerabilità? Segnalala in privato prima di aprire una
issue pubblica.

### libwebrtc: the prebuilt native dependency / la dipendenza nativa precompilata

`io.github.webrtc-sdk:android` is a **prebuilt AAR that carries a native
library** (`jni/<abi>/libjingle_peerconnection_so.so`, four ABIs). Nothing in
this repository compiles WebRTC from source, so the provenance that matters is
the provenance of the **binary**. It arrives from Maven Central, published by the
`webrtc-sdk/webrtc` fork, and its version tracks the **Chromium milestone**:
`150.7871.10` is M150, the Chromium 150 branch upstream. That number is the link
back: when a WebRTC CVE is fixed in Chromium, it is how you find out whether this
build already contains the fix.

**Advisory channels to follow:**

- [Security advisories of `webrtc-sdk/webrtc`](https://github.com/webrtc-sdk/webrtc/security/advisories)
  — the fork published as `io.github.webrtc-sdk`. It publishes no GitHub
  *Releases* and no tags; what exists is one branch per milestone, so the branch
  to watch for M150 is
  [`m150_release`](https://github.com/webrtc-sdk/webrtc/tree/m150_release).
- [Releases of `flutter-webrtc/flutter-webrtc`](https://github.com/flutter-webrtc/flutter-webrtc/releases)
  — the other fork that consumes exactly this artifact
  (`io.github.webrtc-sdk:android` in its `android/build.gradle`), so
  its release notes are where a bump of the prebuilt is announced first.
- [Chrome Releases](https://chromereleases.googleblog.com/) — Google's release
  feed for Chrome/Chromium. WebRTC fixes ship inside the milestone updates listed
  there, with the CVE ids.

**Bumping the version:**

1. Change `webrtc = "..."` in `gradle/libs.versions.toml`.
2. Regenerate the checksum pin:
   ```sh
   ./gradlew --write-verification-metadata sha256 test lint assembleDebug assembleRelease
   ```
   Gradle updates `gradle/verification-metadata.xml` in place — it keeps the pins
   it already has and adds the new artifact — so the diff shows only the lines of
   the new version. Read that diff before committing it.
3. Run the suite: `./gradlew test` (and `assembleRelease`, because R8 runs only
   there).
4. If the bump changes the API, update the call sites: they are under
   `app/src/main/kotlin/com/flectos/domain/calls/`, and `WebRtcFactory.kt` is the
   one that builds the peer connection.
5. Write the milestone and the reason in the comment above the version in the
   catalog, the way it is written today: the next bump starts by reading it.

The checksum check is **automatic**: Gradle reads
`gradle/verification-metadata.xml` on every build, so an artifact other than the
pinned one fails the build with a dependency-verification error. The Kotlin test
`LibwebrtcProvenienzaTest` fails even earlier, on `./gradlew test`, if the version
in the catalog and the component pinned in that file diverge.

**Italiano**

`io.github.webrtc-sdk:android` è un **AAR precompilato che porta una libreria
nativa** (`jni/<abi>/libjingle_peerconnection_so.so`, quattro ABI). Qui WebRTC
non si compila dai sorgenti, quindi la provenienza che conta è quella del
**binario**. Arriva da Maven Central, pubblicato dal fork `webrtc-sdk/webrtc`, e
la sua versione segue la **milestone Chromium**: `150.7871.10` è la M150, il
branch Chromium 150 a monte. È quel numero il legame con l'upstream: quando una
CVE di WebRTC viene corretta in Chromium, è così che si risale a sapere se questa
build la contiene già.

**Canali di advisory da seguire:**

- [Security advisories di `webrtc-sdk/webrtc`](https://github.com/webrtc-sdk/webrtc/security/advisories)
  — il fork pubblicato come `io.github.webrtc-sdk`. Non pubblica *Release* GitHub
  né tag; quello che esiste è un branch per milestone, quindi il branch da
  guardare per la M150 è
  [`m150_release`](https://github.com/webrtc-sdk/webrtc/tree/m150_release).
- [Release di `flutter-webrtc/flutter-webrtc`](https://github.com/flutter-webrtc/flutter-webrtc/releases)
  — l'altro fork che consuma esattamente questo artefatto
  (`io.github.webrtc-sdk:android` nel suo `android/build.gradle`),
  quindi le sue note di rilascio sono il posto dove un bump del precompilato si
  vede per primo.
- [Chrome Releases](https://chromereleases.googleblog.com/) — il feed delle
  release di Chrome/Chromium. Le correzioni WebRTC viaggiano dentro gli
  aggiornamenti di milestone elencati lì, con gli id CVE.

**Procedura di aggiornamento:**

1. Si cambia `webrtc = "..."` in `gradle/libs.versions.toml`.
2. Si rigenera il pin dei checksum:
   ```sh
   ./gradlew --write-verification-metadata sha256 test lint assembleDebug assembleRelease
   ```
   Gradle aggiorna `gradle/verification-metadata.xml` sul posto — conserva i pin
   che ci sono già e aggiunge il nuovo artefatto — quindi il diff mostra solo le
   righe della versione nuova. Va letto prima di committare.
3. Si esegue la suite: `./gradlew test` (e `assembleRelease`, perché R8 gira solo
   lì).
4. Se il bump cambia API, si aggiornano le chiamate: stanno sotto
   `app/src/main/kotlin/com/flectos/domain/calls/`, e `WebRtcFactory.kt` è quella
   che costruisce la peer connection.
5. Si annotano milestone e motivo nel commento sopra la versione, nel catalog,
   come è scritto oggi: il bump successivo comincia leggendo quel commento.

La verifica del checksum è **automatica**: Gradle legge
`gradle/verification-metadata.xml` a ogni build, quindi un artefatto diverso da
quello pinnato fa fallire la build con un errore di dependency verification. E il
test `LibwebrtcProvenienzaTest` fallisce ancora prima, con `./gradlew test`, se la
versione nel catalog e il componente pinnato in quel file divergono.

---

## License / Licenza

[MIT](LICENSE) — free to use, fork, and build upon.
