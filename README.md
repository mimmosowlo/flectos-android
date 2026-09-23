# Flectos Android

> Private, encrypted messaging — built on Nostr.  
> Messaggistica privata e cifrata — costruita su Nostr.

[![Status](https://img.shields.io/badge/status-beta-orange)](https://flectos.com)
[![Platform](https://img.shields.io/badge/platform-Android-green)](https://flectos.com)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

---

Flectos is an open-source Android messaging app that gives you full ownership
of your conversations. No central server to trust. No account to create. Just
your cryptographic keys, your messages, and the relays you choose.

Flectos è un'app Android open-source che ti restituisce il controllo completo
sulle tue conversazioni. Nessun server da cui dipendere, nessun account da
registrare. Solo le tue chiavi crittografiche, i tuoi messaggi e i relay che
scegli tu.

---

## Features / Funzionalità

**End-to-end encrypted DMs**  
Private messages are sealed with NIP-17 — only you and the recipient can
read them. Not even the relay operators can.

**Cryptographic identity**  
Your identity is a key pair. No email, no password, no company in between.
Bring your existing Nostr keys or generate new ones in seconds.

**Encrypted local storage**  
Messages are stored on-device in a SQLCipher database, and the key is held by
the Android Keystore. That protects the FILE at rest — a stolen or powered-off
device, a copy of the database — not the running app: whoever can run code as
Flectos, or use the app while it is unlocked, reads what the app reads.

**Biometric unlock**  
Lock the app with fingerprint or face recognition.

**Decentralized by design**  
Built on [Nostr](https://nostr.com). No server can read your messages, and no
authority can shut you out of your identity. The app ships with default relays
so it works out of the box — the Flectos inbox and push relays among them — and
you can point it at your own.

**Open source & auditable**  
Every line of code is public. Trust the math, not the company.

---

## Download / Scarica

**Obtainium (recommended)**  
Install and keep Flectos updated directly from GitHub — no app store needed.

1. Install [Obtainium](https://github.com/ImranR98/Obtainium/releases).
2. Open Obtainium → **Add App**.
3. Paste the URL: `https://github.com/mimmosowlo/flectos-android`
4. Tap **Add** — Obtainium will fetch the latest release and install it.

Future updates will appear automatically inside Obtainium.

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
2. Generate a new key pair — or import your existing Nostr keys (`nsec...`).
3. Pick your relays (the defaults work out of the box).
4. Start messaging.

**Italiano**

1. Installa l'app.
2. Genera una nuova coppia di chiavi — o importa le chiavi Nostr che hai già
   (`nsec...`).
3. Scegli i tuoi relay (i default funzionano subito).
4. Inizia a scrivere.

---

## Protocol / Protocollo

Flectos implements the following Nostr Improvement Proposals:

| NIP    | Purpose                               |
|--------|---------------------------------------|
| NIP-01 | Base protocol, profiles, event kinds  |
| NIP-17 | Sealed-sender private direct messages |
| NIP-05 | DNS-based identity verification       |

---

## Built with

- [Kotlin](https://kotlinlang.org) + [Jetpack Compose](https://developer.android.com/compose)
- [Hilt](https://dagger.dev/hilt/) (dependency injection)
- [Room](https://developer.android.com/training/data-storage/room) + [SQLCipher](https://www.zetetic.net/sqlcipher/) (encrypted local database)
- [Bouncy Castle](https://www.bouncycastle.org) (Schnorr / secp256k1 cryptography)
- [OkHttp](https://square.github.io/okhttp/) (WebSocket relay connections)
- [Coil](https://coil-kt.github.io/coil/) (image loading)
- [AndroidX Biometric](https://developer.android.com/jetpack/androidx/releases/biometric) (fingerprint / face unlock)

---

## Build from source / Compilare dal sorgente

Requirements: Android Studio Ladybug or later, JDK 17+.

```bash
git clone https://github.com/mimmosowlo/flectos-android.git
cd flectos-android
```

Open the project in Android Studio and run it on a device or emulator,
or build a release APK with:

```bash
./gradlew assembleRelease
```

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
  removed at logout and by "delete all local data", not when the app locks.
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
  Si rimuovono al logout e con "cancella tutti i dati locali", non quando l'app
  si blocca.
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
`150.7871.01` is M150, the Chromium 150 branch upstream. That number is the link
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
  (`io.github.webrtc-sdk:android:150.7871.01` in its `android/build.gradle`), so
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
la sua versione segue la **milestone Chromium**: `150.7871.01` è la M150, il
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
  (`io.github.webrtc-sdk:android:150.7871.01` nel suo `android/build.gradle`),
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
