#!/usr/bin/env bash
set -euo pipefail

# Pubblica la cartella `repo/` generata da `fdroidserver` sul bucket R2 EU
# dedicato alle release Android (`ANDROID_RELEASES_BUCKET`), esposta da Pages
# su `https://flectos.com/fdroid/repo/*` e `/api/fdroid/info`.
#
# Non legge mai `keystore.p12` né `config.yml`: l'impronta SHA-256 viene
# estratta direttamente dal certificato pubblico dentro `repo/entry.jar`.

FDROID_DIR="${FDROID_DIR:-$HOME/flectos-fdroid}"
DRY_RUN=0

while [ $# -gt 0 ]; do
  case "$1" in
    --dir)
      if [ $# -lt 2 ]; then
        echo "Errore: --dir richiede un percorso." >&2
        exit 1
      fi
      FDROID_DIR="$2"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    -h|--help)
      echo "Uso: $0 [--dir <cartella-fdroid>] [--dry-run]"
      echo "Variabili richieste (senza --dry-run): R2_ACCOUNT_ID, R2_BUCKET_NAME, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY (opzionale: R2_ENDPOINT)."
      exit 0
      ;;
    *)
      echo "Argomento sconosciuto: $1" >&2
      exit 1
      ;;
  esac
done

REPO_DIR="$FDROID_DIR/repo"
if [ ! -d "$REPO_DIR" ]; then
  echo "Errore: cartella repo non trovata: $REPO_DIR" >&2
  exit 1
fi
if [ ! -f "$REPO_DIR/entry.jar" ] || [ ! -f "$REPO_DIR/index-v2.json" ]; then
  echo "Errore: mancano entry.jar o index-v2.json in $REPO_DIR (esegui prima 'fdroid update')." >&2
  exit 1
fi

command -v keytool >/dev/null 2>&1 || { echo "Errore: keytool non trovato." >&2; exit 1; }
command -v jarsigner >/dev/null 2>&1 || { echo "Errore: jarsigner non trovato." >&2; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "Errore: python3 non trovato." >&2; exit 1; }
if [ "$DRY_RUN" -eq 0 ]; then
  command -v aws >/dev/null 2>&1 || { echo "Errore: aws CLI non trovata." >&2; exit 1; }
  for var in R2_ACCOUNT_ID R2_BUCKET_NAME AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY; do
    if [ -z "${!var:-}" ]; then
      echo "Errore: variabile d'ambiente mancante: $var" >&2
      exit 1
    fi
  done
  ENDPOINT="${R2_ENDPOINT:-https://${R2_ACCOUNT_ID}.eu.r2.cloudflarestorage.com}"
  case "$ENDPOINT" in
    https://*) ;;
    *) echo "Errore: R2_ENDPOINT deve iniziare con https://" >&2; exit 1 ;;
  esac
  export AWS_DEFAULT_REGION="auto"
  export AWS_REQUEST_CHECKSUM_CALCULATION="when_required"
  export AWS_RESPONSE_CHECKSUM_VALIDATION="when_required"
fi

jarsigner -verify "$REPO_DIR/entry.jar" >/dev/null || { echo "Errore: verifica firma jarsigner su entry.jar fallita." >&2; exit 1; }
CERT_INFO="$(keytool -printcert -jarfile "$REPO_DIR/entry.jar")"
TMP_META="$(mktemp)"
TMP_PLAN="$(mktemp)"
trap 'rm -f "$TMP_META" "$TMP_PLAN"' EXIT

FINGERPRINT="$(CERT_INFO="$CERT_INFO" python3 - "$REPO_DIR" "$TMP_META" "$TMP_PLAN" <<'PY'
import datetime, hashlib, json, os, pathlib, re, sys, zipfile

repo_dir = pathlib.Path(sys.argv[1])
meta_out = pathlib.Path(sys.argv[2])
plan_out = pathlib.Path(sys.argv[3])
cert_info = os.environ["CERT_INFO"]

m = re.search(r"SHA256:\s*([0-9A-Fa-f:]+)", cert_info)
if not m:
    sys.stderr.write("Errore: impronta SHA256 non trovata in entry.jar.\n")
    sys.exit(1)
fingerprint = re.sub(r"[:\s]", "", m.group(1)).upper()
if not re.fullmatch(r"[0-9A-F]{64}", fingerprint):
    sys.stderr.write("Errore: impronta SHA256 malformata.\n")
    sys.exit(1)

root_index = {
    "entry.jar",
    "entry.json",
    "index-v2.json",
    "index-v2.json.asc",
    "index-v1.jar",
    "index-v1.json",
    "index.jar",
    "index.xml",
}
diff_re = re.compile(r"^diff/[0-9]{10,16}\.json$")
apk_re = re.compile(r"^[a-zA-Z0-9][a-zA-Z0-9._-]{0,120}\.apk(?:\.(?:asc|idsig))?$")
icons_re = re.compile(
    r"^icons(?:-(?:120|160|240|320|480|640))?/[a-zA-Z0-9][a-zA-Z0-9._-]{0,120}\.(?:png|jpe?g|webp)$"
)
graphic_re = re.compile(
    r"^com\.flectos\.app/[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8})?(?:/(?:phoneScreenshots|sevenInchScreenshots|tenInchScreenshots|tvScreenshots|wearScreenshots|featureGraphic|promoGraphic|tvBanner))?/[a-zA-Z0-9][a-zA-Z0-9._=-]{0,120}\.(?:png|jpe?g|webp)$"
)

def allowed(rel: str) -> bool:
    if not rel or len(rel) > 200 or ".." in rel or "\\" in rel or "%" in rel:
        return False
    if any(seg == "" or seg.startswith(".") for seg in rel.split("/")):
        return False
    return (
        rel in root_index
        or bool(diff_re.match(rel))
        or bool(apk_re.match(rel))
        or bool(icons_re.match(rel))
        or bool(graphic_re.match(rel))
    )

def content_type(rel: str) -> str:
    lower = rel.lower()
    if lower.endswith(".asc"):
        return "application/pgp-signature"
    if lower.endswith(".idsig"):
        return "application/octet-stream"
    if lower.endswith(".apk"):
        return "application/vnd.android.package-archive"
    if lower.endswith(".jar"):
        return "application/java-archive"
    if lower.endswith(".json"):
        return "application/json; charset=utf-8"
    if lower.endswith(".xml"):
        return "application/xml; charset=utf-8"
    if lower.endswith(".png"):
        return "image/png"
    if lower.endswith(".jpg") or lower.endswith(".jpeg"):
        return "image/jpeg"
    if lower.endswith(".webp"):
        return "image/webp"
    return "application/octet-stream"

def cache_control(rel: str) -> str:
    if rel in root_index:
        return "public, max-age=300, must-revalidate"
    if apk_re.match(rel) or diff_re.match(rel):
        return "public, max-age=31536000, immutable"
    return "public, max-age=86400"

index_bytes = (repo_dir / "index-v2.json").read_bytes()
actual_index_sha = hashlib.sha256(index_bytes).hexdigest().lower()
with zipfile.ZipFile(repo_dir / "entry.jar", "r") as zf:
    entry_data = json.loads(zf.read("entry.json").decode("utf-8"))
expected_index_sha = (entry_data.get("index") or {}).get("sha256", "").lower()
if not expected_index_sha or expected_index_sha != actual_index_sha:
    sys.stderr.write("Errore: sha256 di index-v2.json non corrisponde a entry.jar/entry.json.\n")
    sys.exit(1)

asc_path = repo_dir / "index-v2.json.asc"
if asc_path.exists():
    asc_text = asc_path.read_text(encoding="utf-8", errors="replace")
    if "-----BEGIN PGP SIGNATURE-----" not in asc_text:
        sys.stderr.write("Errore: index-v2.json.asc non contiene una firma PGP valida.\n")
        sys.exit(1)

index_data = json.loads(index_bytes.decode("utf-8"))
latest_name = None
latest_code = None
pkg = index_data.get("packages", {}).get("com.flectos.app", {})
for v in pkg.get("versions", {}).values():
    man = v.get("manifest", {})
    code = man.get("versionCode")
    name = man.get("versionName")
    if isinstance(code, int) and code > 0 and isinstance(name, str):
        if latest_code is None or code > latest_code:
            latest_code = code
            latest_name = name

meta = {
    "fingerprint": fingerprint,
    "updatedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
}
if latest_name is not None and latest_code is not None:
    meta["latestVersionName"] = latest_name
    meta["latestVersionCode"] = latest_code

meta_out.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

immutable = []
mutable_index = []
skipped = []

for path in sorted(repo_dir.rglob("*")):
    if not path.is_file():
        continue
    rel = path.relative_to(repo_dir).as_posix()
    if allowed(rel):
        entry = {
            "path": str(path),
            "key": f"fdroid/repo/{rel}",
            "contentType": content_type(rel),
            "cacheControl": cache_control(rel),
        }
        if rel in root_index:
            mutable_index.append(entry)
        else:
            immutable.append(entry)
    else:
        skipped.append(rel)

index_priority = {
    "index-v2.json": 0,
    "index-v2.json.asc": 1,
    "index-v1.json": 2,
    "index-v1.jar": 3,
    "index.xml": 4,
    "index.jar": 5,
    "entry.json": 6,
    "entry.jar": 7,
}
mutable_index.sort(key=lambda e: index_priority.get(e["key"].removeprefix("fdroid/repo/"), 99))

plan = immutable + mutable_index + [
    {
        "path": str(meta_out),
        "key": "fdroid/meta.json",
        "contentType": "application/json; charset=utf-8",
        "cacheControl": "public, max-age=300",
    }
]
plan_out.write_text(json.dumps({"plan": plan, "skipped": skipped}, indent=2) + "\n", encoding="utf-8")
print(fingerprint)
PY
)"

echo "Fingerprint SHA-256: $FINGERPRINT"
echo "meta.json generato:"
cat "$TMP_META"
echo "URL F-Droid: fdroidrepos://flectos.com/fdroid/repo?fingerprint=$FINGERPRINT"

python3 - "$TMP_PLAN" "$DRY_RUN" <<'PY'
import json, sys

data = json.loads(open(sys.argv[1], encoding="utf-8").read())
dry = sys.argv[2] == "1"
if data["skipped"]:
    print("File saltati (fuori allowlist):", ", ".join(data["skipped"]))
print(f"File da caricare in ordine ({len(data['plan'])}):")
for e in data["plan"]:
    prefix = "[DRY-RUN] " if dry else ""
    print(f"  {prefix}{e['key']}  ({e['contentType']} | {e['cacheControl']})")
PY

if [ "$DRY_RUN" -eq 1 ]; then
  exit 0
fi

python3 - "$TMP_PLAN" "$R2_BUCKET_NAME" "$ENDPOINT" <<'PY'
import json, subprocess, sys

data = json.loads(open(sys.argv[1], encoding="utf-8").read())
bucket = sys.argv[2]
endpoint = sys.argv[3]

for e in data["plan"]:
    print(f"Upload {e['key']}...")
    subprocess.run(
        [
            "aws", "s3api", "put-object",
            "--bucket", bucket,
            "--key", e["key"],
            "--body", e["path"],
            "--content-type", e["contentType"],
            "--cache-control", e["cacheControl"],
            "--endpoint-url", endpoint,
        ],
        check=True,
    )
PY

echo "Pubblicazione completata. Verifica: https://flectos.com/api/fdroid/info"
