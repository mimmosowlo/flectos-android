# F-Droid — Guida operativa per Flectos Android

Questa cartella contiene la ricetta `fdroiddata` ([com.flectos.app.yml](com.flectos.app.yml)) e la checklist per pubblicare la variante **`foss`** (zero Google Play Services, zero Firebase, UnifiedPush) sia sul repository F-Droid personale live sia su F-Droid ufficiale.

---

## Parte 1 — Repository F-Droid personale (`https://flectos.com/fdroid/repo` su Cloudflare R2)

Il repository personale è **attivo** sullo stesso bucket Cloudflare R2 EU delle release beta (`ANDROID_RELEASES_BUCKET`), esposto dalle Pages Functions `functions/fdroid/repo/[[path]].ts` e `functions/api/fdroid/info.ts`.

### Parametri pubblici del repository live
- **URL:** `https://flectos.com/fdroid/repo`
- **API metadati:** `https://flectos.com/api/fdroid/info`
- **Pagina QR code e deep link:** `https://flectos.com/#/beta`
- **Nome:** `FLECTOS`
- **Impronta SHA-256 (pubblica):** `A5692CA26F82F4689CDFF74B80DB8D3D47D9B5349306A2B4FBB306EE3C0EFBE9`
  - Formattata: `A569 2CA2 6F82 F468 9CDF F74B 80DB 8D3D 47D9 B534 9306 A2B4 FBB3 06EE 3C0E FBE9`
- **Deep link F-Droid / Droid-ify:** `fdroidrepos://flectos.com/fdroid/repo?fingerprint=A5692CA26F82F4689CDFF74B80DB8D3D47D9B5349306A2B4FBB306EE3C0EFBE9`
- **Variante pubblicata:** solo `foss` (`com.flectos.app`, stessa chiave di firma delle release GitHub, aggiornamenti in-place senza disinstallazione).
- **Icona del repository:** `repo_icon: "icon.png"` (nome standard `/icons/icon.png` richiesto da client alternativi come **Droid-ify**, oltre che pienamente compatibile con il client F-Droid ufficiale).
- **Retention:** `archive_older: 0`, mantenendo solo gli **ultimi 3 APK** in `repo/` con rimozione sicura degli orfani (`--prune`) sotto `fdroid/repo/`.

### Nota Cloudflare Cache Rule per i file `.jar`
Per default Cloudflare applica `Browser Cache TTL` a 4 ore (`14400s`) e mette in cache edge i file `.jar`, rischiando di nascondere aggiornamenti recenti di `entry.jar` e `index-v1.jar`. È attiva una **Cache Rule** dedicata su `/fdroid/repo/*.jar` con:
- **Cache eligibility:** `Bypass cache`
- **Browser TTL:** `Respect origin`

In questo modo `entry.jar`, `index-v1.jar` e `index.jar` restituiscono `Cache-Control: public, max-age=300, must-revalidate` e `cf-cache-status: DYNAMIC`, mentre gli APK e `diff/*.json` restano immutabili.

### Postura di sicurezza operativa (zero segreti a riposo)
L'ambiente di firma e pubblicazione gira in container Docker isolato (Debian `trixie` con `fdroidserver 2.4.2`, `apksigner`, OpenJDK `keytool`/`jarsigner`, `cosign v3.1.3`, `python3-boto3`, `qrencode`):
- **Zero segreti a riposo** sull'host di build: `keystore.p12` (chiave separata da quella degli APK) è custodito esclusivamente in **2 backup offline cifrati** e caricato temporaneamente in RAM (`/dev/shm`) solo durante il comando di firma offline.
- **`config.yml` (`chmod 600`) senza password in chiaro:** usa la sintassi nativa di `fdroidserver 2.4.2`:
  ```yaml
  repo_url: "https://flectos.com/fdroid/repo"
  repo_name: "FLECTOS"
  repo_icon: "icon.png"
  repo_keyalias: "flectos-fdroid"
  keystore: "/shm/keystore.p12"
  keystorepass: "{env: FDROID_KEYSTORE_PASS}"
  keypass: "{env: FDROID_KEY_PASS}"
  archive_older: 0
  ```
- **Container one-shot con ruoli separati:**
  - *Download e verifica* (`cosign` / `SHA256SUMS` / `apksigner` / `androguard`): rete attiva, nessun mount di keystore o credenziali R2.
  - *Firma indice* (`fdroid update`): **`--network none`**, `--read-only`, `--cap-drop=ALL`, `--security-opt=no-new-privileges`, passphrase letta via `stty -echo`, rimozione immediata di `/dev/shm` tramite `trap EXIT HUP INT TERM`.
  - *Upload R2*: rete attiva, mount sola lettura della sola `repo/`, credenziali R2 inserite interattivamente (mai salvate su disco).

**Backup offline obbligatorio:** se perdi `keystore.p12` o la sua passphrase, gli utenti F-Droid / Droid-ify non potranno più aggiornare dal repository senza rimuoverlo e riaggiungerlo col nuovo fingerprint.

### Flusso ripetibile per ogni nuova release (4 passi)
Il wrapper operativo (`release-fdroid.sh`) gestisce l'intero ciclo mantenendo la separazione dei segreti:

1. **Preparazione e audit APK `foss`** (scarica da GitHub Releases, verifica `cosign verify-blob`, `SHA256SUMS`, certificato `apksigner` e manifest/assenza dipendenze Google, scrive changelog IT/EN, aggiorna `metadata/com.flectos.app.yml` e applica la retention degli ultimi 3 APK):
   ```bash
   release-fdroid.sh prepare          # oppure: release-fdroid.sh prepare v0.1.6.b
   ```
   *(Aggiungere `--dry-run` per controllare senza modificare la cartella `work/`.)*
2. **Caricamento temporaneo del keystore in RAM** dalla copia di backup cifrata locale verso `/dev/shm` (verificando lo SHA-256 del `.p12`).
3. **Firma offline e verifica** (`--network none`, verifica `jarsigner -verify entry.jar` e dry-run dell'allowlist, pulizia automatica di `/dev/shm`):
   ```bash
   release-fdroid.sh sign
   ```
4. **Pubblicazione atomica su Cloudflare R2 EU** (asset immutabili → indici mutabili → `entry.jar` → `fdroid/meta.json` → rimozione orfani sotto `fdroid/repo/`):
   ```bash
   release-fdroid.sh publish
   ```

Dopo l'upload verifica `https://flectos.com/api/fdroid/info`, `https://flectos.com/fdroid/repo/icons/icon.png` e l'aggiornamento su F-Droid / Droid-ify.

> **Nota su `scripts/publish-fdroid-r2.sh`:** lo script standalone in questo repository (basato su AWS CLI) resta disponibile come riferimento alternativo e usa la stessa allowlist di `flectos-web` (incluso il carattere `=` nei nomi icona base64 generati da `fdroidserver 2.4.2`). Per i rilasci ordinari si usa la pubblicazione basata su `python3-boto3` con flag `--prune` e verifica `--expected-fingerprint`.

---

## Parte 2 — Richiesta per il repository ufficiale F-Droid (`fdroiddata`)

### Prerequisiti già soddisfatti nel codice
- Repository pubblico: `https://github.com/mimmosowlo/flectos-android`.
- `LICENSE` MIT presente nella root del repository.
- Variante `foss` completamente priva di Google Play Services / Firebase (`UnifiedPush` al posto di FCM).
- `dependenciesInfo { includeInApk = false; includeInBundle = false }` attivo in `app/build.gradle.kts` (nessun `DEPENDENCY_INFO_BLOCK` cifrato).
- `app/build.gradle.kts` evita di applicare `com.google.gms.google-services` nei build puramente `foss` (`isFossOnlyBuild`).
- Metadati Fastlane (`title.txt`, `short_description.txt`, `full_description.txt`, `changelogs/`, `images/icon.png`) presenti in `fastlane/metadata/android/{en-US,it-IT}/`.
- Pin SHA-256 su `gradle-wrapper.jar` e sulle dipendenze in `gradle/verification-metadata.xml`.
- Manifest isolation verificato in CI (`REQUEST_INSTALL_PACKAGES` e `FlectosFirebaseService` assenti da `fossRelease`).
- Il metadato `com.google.android.gms.car.application` (`@xml/automotive_app_desc`) in `AndroidManifest.xml` è solo XML passivo per le notifiche messaggi Android Auto (`<uses name="notification" />`), con zero SDK Google o binari proprietari.

### Prerequisiti ancora necessari prima della RFP / Merge Request
1. **Screenshot reali** in `fastlane/metadata/android/en-US/images/phoneScreenshots/` e `it-IT/images/phoneScreenshots/` (PNG/JPEG, 2–8 immagini, ripuliti dai metadati EXIF).
2. **Verificare la build pulita con `fdroidserver`** (`fdroid build -v -l com.flectos.app:10602`) per validare le righe `prebuild` in `com.flectos.app.yml` e la riproducibilità contro `flectos-v0.1.6.b-foss.apk`.
3. **Trasparenza sui binari nativi precompilati:** nella Merge Request su `fdroiddata` (o nella issue RFP) segnalare esplicitamente l'uso di `io.github.webrtc-sdk:android` e `net.zetetic:sqlcipher-android` (entrambi open source ma consumati come AAR precompilati da Maven Central con pin SHA-256 in `gradle/verification-metadata.xml`). I revisori F-Droid potrebbero confermare se accettarli o chiedere istruzioni di build da sorgente.
4. **Nota `AntiFeatures`:** valutare in sede di revisione ufficiale se dichiarare `NonFreeNet` per i relay predefiniti e i servizi opzionali (`flectos.com` / TURN).
5. **Pagina Privacy e contatti ufficiali live** su `https://flectos.com/privacy` con email `@flectos.com` attive.
