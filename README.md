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
Messages are stored on-device with SQLCipher — your data stays private even
if the device is compromised.

**Biometric unlock**  
Lock the app with fingerprint or face recognition.

**Decentralized by design**  
Built on [Nostr](https://nostr.com). No single point of failure, no central
authority that can shut you out.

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

---

**Obtainium (consigliato)**  
Installa e mantieni Flectos aggiornato direttamente da GitHub — senza
bisogno di uno store.

1. Installa [Obtainium](https://github.com/ImranR98/Obtainium/releases).
2. Apri Obtainium → **Add App**.
3. Incolla l'URL: `https://github.com/mimmosowlo/flectos-android`
4. Tocca **Add** — Obtainium scarica l'ultima release e installa l'app.

Gli aggiornamenti futuri appariranno automaticamente dentro Obtainium.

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

## Security / Sicurezza

Found a vulnerability? Please report it privately before opening a public
issue.

Hai trovato una vulnerabilità? Segnalala in privato prima di aprire una
issue pubblica.

---

## License / Licenza

[MIT](LICENSE) — free to use, fork, and build upon.
