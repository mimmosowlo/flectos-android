# F-Droid — Guida operativa per Flectos Android

Questa cartella contiene la ricetta `fdroiddata` ([com.flectos.app.yml](com.flectos.app.yml)) e la checklist per pubblicare la variante **`foss`** (zero Google Play Services, zero Firebase, UnifiedPush) sia su un repository F-Droid personale sia su F-Droid ufficiale.

---

## Parte 1 — Repository F-Droid personale (`https://flectos.com/fdroid/repo` su Cloudflare R2)

La repository personale è ospitata sullo stesso bucket Cloudflare R2 EU delle release beta (`ANDROID_RELEASES_BUCKET`), esposta dalle Pages Functions `functions/fdroid/repo/[[path]].ts` e `functions/api/fdroid/info.ts`. Appena `fdroid/meta.json` viene caricato su R2, la card F-Droid con QR code e link `fdroidrepos://` compare automaticamente su `https://flectos.com/#/beta` senza alcun redeploy del sito.

### 1. Installazione e inizializzazione (macchina locale o server fidato)
```bash
sudo apt install fdroidserver
mkdir -p ~/flectos-fdroid && cd ~/flectos-fdroid
fdroid init
```
`fdroid init` crea:
- `config.yml` (contiene le password della chiave del repository — **mai** su Git);
- `keystore.p12` (chiave di firma dell'indice F-Droid — **mai** su Git);
- `repo/` e `metadata/`.

**Template minimo per `~/flectos-fdroid/config.yml`:**
```yaml
repo_url: "https://flectos.com/fdroid/repo"
repo_name: "FLECTOS F-Droid"
repo_description: "Repository F-Droid personale ufficiale di FLECTOS (build FOSS senza Google Play Services)."
```

**Backup offline obbligatorio:** salva `keystore.p12` e le credenziali di `config.yml` in un archivio cifrato offline (almeno 2 copie separate). Se perdi questa chiave, gli utenti F-Droid non potranno più aggiornare l'app senza disinstallarla.

### 2. Importare APK firmato e metadati
1. Scarica `flectos-v0.1.5.w-foss.apk` dalla GitHub Release (dopo verifica `SHA256SUMS` e `cosign verify-blob`) e copialo in `~/flectos-fdroid/repo/`.
2. Copia `fastlane/metadata/android/` da questo repository dentro `~/flectos-fdroid/metadata/` (o importa `docs/fdroid/com.flectos.app.yml` in `~/flectos-fdroid/metadata/com.flectos.app.yml`).
3. Genera l'indice firmato:
   ```bash
   cd ~/flectos-fdroid
   fdroid update --create-metadata
   ```
   *(Se `fdroid update` segnala la mancanza di screenshot, aggiungi prima almeno 2 screenshot reali in `fastlane/metadata/android/{en-US,it-IT}/images/phoneScreenshots/`.)*

### 3. Pubblicazione atomica su Cloudflare R2
Usa lo script [scripts/publish-fdroid-r2.sh](../../scripts/publish-fdroid-r2.sh), che:
- carica **solo** i file ammessi dalla allowlist in `repo/` (**mai** `keystore.p12`, `config.yml`, `index.html` o `.svg`);
- estrae l'impronta SHA-256 direttamente da `repo/entry.jar` (senza aprire il keystore);
- rispetta l'ordine atomico: asset immutabili → indici mutabili (`entry.jar` per ultimo) → `fdroid/meta.json` finale.

Controllo locale senza toccare R2:
```bash
scripts/publish-fdroid-r2.sh --dir ~/flectos-fdroid --dry-run
```

Pubblicazione reale su R2 EU (usa le stesse credenziali R2 del workflow `release.yml`; opzionale `R2_ENDPOINT`):
```bash
export R2_ACCOUNT_ID="<account-id>"
export R2_BUCKET_NAME="<bucket-name>"
export AWS_ACCESS_KEY_ID="<access-key-id>"
export AWS_SECRET_ACCESS_KEY="<secret-access-key>"
scripts/publish-fdroid-r2.sh --dir ~/flectos-fdroid
```

Dopo il caricamento verifica `https://flectos.com/api/fdroid/info` e la comparsa del QR code su `https://flectos.com/#/beta`.
- Link diretto HTTPS: `https://flectos.com/fdroid/repo?fingerprint=<FINGERPRINT_SHA256_MAIUSCOLO>`
- Deep link F-Droid / QR code: `fdroidrepos://flectos.com/fdroid/repo?fingerprint=<FINGERPRINT_SHA256_MAIUSCOLO>`

---

## Parte 2 — Richiesta per il repository ufficiale F-Droid (`fdroiddata`)

### Prerequisiti già soddisfatti nel codice
- `LICENSE` MIT presente nella root del repository.
- Variante `foss` completamente priva di Google Play Services / Firebase (`UnifiedPush` al posto di FCM).
- `dependenciesInfo { includeInApk = false; includeInBundle = false }` attivo in `app/build.gradle.kts` (nessun `DEPENDENCY_INFO_BLOCK` cifrato).
- `app/build.gradle.kts` evita di applicare `com.google.gms.google-services` nei build puramente `foss` (`isFossOnlyBuild`).
- Metadati Fastlane (`title.txt`, `short_description.txt`, `full_description.txt`, `changelogs/`, `images/icon.png`) presenti in `fastlane/metadata/android/{en-US,it-IT}/`.
- Pin SHA-256 su `gradle-wrapper.jar` e sulle dipendenze in `gradle/verification-metadata.xml`.
- Manifest isolation verificato in CI (`REQUEST_INSTALL_PACKAGES` e `FlectosFirebaseService` assenti da `fossRelease`).

### Prerequisiti esterni ancora necessari prima della RFP / Merge Request
1. **Rendere pubblico il repository** `https://github.com/mimmosowlo/flectos-android` (e verificare la stessa licenza/visibilità del sito se citato).
2. **Screenshot reali** in `fastlane/metadata/android/en-US/images/phoneScreenshots/` e `it-IT/images/phoneScreenshots/` (PNG/JPEG, 2–8 immagini).
3. **Verificare la build pulita con `fdroidserver`** (`fdroid build -v -l com.flectos.app:10523`) per validare le righe `prebuild` in `com.flectos.app.yml` e la riproducibilità contro `flectos-v0.1.5.w-foss.apk`.
4. **Trasparenza sui binari nativi precompilati:** nella Merge Request su `fdroiddata` (o nella issue RFP) segnalare esplicitamente l'uso di `io.github.webrtc-sdk:android` e `net.zetetic:sqlcipher-android` (entrambi open source ma consumati come AAR precompilati da Maven Central con pin SHA-256 in `gradle/verification-metadata.xml`). I revisori F-Droid potrebbero confermare se accettarli o chiedere istruzioni di build da sorgente.
5. **Pagina Privacy e contatti ufficiali live** su `https://flectos.com/privacy` con email `@flectos.com` attive.
