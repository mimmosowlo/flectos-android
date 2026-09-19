#!/usr/bin/env python3
"""Verifica che l'APK contenga DAVVERO i dizionari, e quello giusto in default.

Perche' un controllo sull'APK e non solo sui sorgenti: i test di `RisorseTest`
leggono le risorse fuse da Gradle, ma l'ultimo passaggio — quello che decide cosa
finisce nel file che l'utente installa — e' l'impacchettamento. Li' si possono
rompere cose che nei sorgenti sono giuste: una cartella `values-it` scritta male,
un qualificatore di lingua sbagliato, o `unqualifiedResLocale` che fa diventare
italiano il dizionario di default (cioe' inglese rotto per tutti quelli che non
hanno mai scelto niente). Questo script apre l'APK e confronta ogni
configurazione di lingua con il suo file di sorgente, chiave per chiave.

Non basta "la chiave c'e'": si confronta anche il VALORE, perche' una chiave
presente con il testo sbagliato e' peggio di una chiave assente — nessun test la
vede, e a schermo esce la lingua sbagliata.

Le lingue non sono scritte qui dentro: il default lo dichiara
`res/resources.properties` (`unqualifiedResLocale`) e le altre le dichiarano le
cartelle `values-<qualificatore>`. Sono le stesse due fonti che confronta
`DizionariTest`, e per lo stesso motivo: aggiungere una lingua non deve
richiedere di toccare il verificatore.

Uso:
    python3 scripts/verifica-apk-lingue.py
    python3 scripts/verifica-apk-lingue.py --apk app/build/outputs/apk/debug/app-debug.apk
    python3 scripts/verifica-apk-lingue.py --aapt2 /percorso/aapt2
    python3 scripts/verifica-apk-lingue.py --autotest   # tre difetti fabbricati apposta

Esce 0 se tutto torna, 1 elencando cosa non torna.

Nota sulle stringhe multi-riga: `aapt2 dump` stampa un valore che contiene un
`\\n` su piu' righe vere, rientrandole. Il confronto qui ricostruisce il valore
togliendo quel rientro; se un giorno un valore avesse righe che iniziano davvero
con spazi, il confronto lo segnala invece di assolverlo in silenzio.
"""
from __future__ import annotations

import argparse
import glob
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

RADICE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(RADICE, "app", "src", "main", "res")
APK = os.path.join(RADICE, "app", "build", "outputs", "apk", "debug", "app-debug.apk")

# Nel dump di aapt2 la configurazione senza qualificatore e' scritta `()`.
LINGUA_DEFAULT = ""


# ── Le lingue, e i dizionari di sorgente ────────────────────────────────────


def lingue_attese(dizionari: str) -> tuple[str, list[str]]:
    """Il default da `resources.properties`, le altre dalle cartelle `values-*`."""
    prop = os.path.join(dizionari, "resources.properties")
    default = None
    if os.path.exists(prop):
        with open(prop, encoding="utf-8") as f:
            for riga in f:
                riga = riga.strip()
                if riga.startswith("#") or "=" not in riga:
                    continue
                chiave, valore = riga.split("=", 1)
                if chiave.strip() == "unqualifiedResLocale":
                    default = valore.strip()
    if not default:
        sys.exit(
            f"`unqualifiedResLocale` non e' dichiarato in {prop}: senza quello non si sa\n"
            "quale dizionario sia il default, e il controllo che conta non si puo' fare."
        )
    altre = sorted(
        m.group(1)
        for voce in os.listdir(dizionari)
        if (m := re.fullmatch(r"values-([a-z]{2})", voce))
    )
    return default, altre


def leggi_dizionario(cartella: str):
    """Legge `strings.xml` e restituisce (stringhe, plurals)."""
    radice = ET.parse(os.path.join(cartella, "strings.xml")).getroot()
    stringhe: dict[str, str] = {}
    plurals: dict[str, dict[str, str]] = {}
    for el in radice:
        nome = el.get("name")
        if el.tag == "string":
            stringhe[nome] = el.text or ""
        elif el.tag == "plurals":
            plurals[nome] = {i.get("quantity"): (i.text or "") for i in el}
    return stringhe, plurals


def da_xml(valore: str) -> str:
    """Decodifica gli escape che il sistema di risorse interpreta.

    ElementTree consegna il testo cosi' com'e' scritto nel file: `\\n` resta
    backslash-piu'-n. Android invece lo interpreta come a capo. Senza questa
    decodifica ogni stringa multi-riga risulterebbe divergente per finta.
    """
    fuori = []
    i = 0
    while i < len(valore):
        c = valore[i]
        if c != "\\" or i + 1 >= len(valore):
            fuori.append(c)
            i += 1
            continue
        p = valore[i + 1]
        fuori.append({"n": "\n", "t": "\t", "'": "'", '"': '"', "\\": "\\", "@": "@", "?": "?"}.get(p, "\\" + p))
        i += 2
    return "".join(fuori)


def controlla_decodifica() -> list[str]:
    """Verifica la tabella degli escape di `da_xml`.

    Oggi i dizionari usano un escape solo (`\\n`): senza questo controllo le
    altre voci della tabella sarebbero codice mai eseguito, e un refuso li'
    dentro non lo scoprirebbe nessuno. Una voce sbagliata farebbe divergere per
    finta una stringa il giorno in cui qualcuno la usa.
    """
    attese = {
        r"a\nb": "a\nb",
        r"a\tb": "a\tb",
        r"a\'b": "a'b",
        r'a\"b': 'a"b',
        r"a\\b": "a\\b",
        r"a\@b": "a@b",
        r"a\?b": "a?b",
        "a\u2019b": "a\u2019b",
    }
    return [f"da_xml({v!r}) ha dato {da_xml(v)!r} invece di {a!r}" for v, a in attese.items() if da_xml(v) != a]


# ── Il dump dell'APK ────────────────────────────────────────────────────────


def trova_aapt2(esplicito: str | None) -> str:
    if esplicito:
        return esplicito
    for base in filter(None, (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"))):
        candidati = sorted(glob.glob(os.path.join(base, "build-tools", "*", "aapt2")))
        if candidati:
            return candidati[-1]
    return "aapt2"


def dump_risorse(aapt2: str, apk: str) -> str:
    esito = subprocess.run(
        [aapt2, "dump", "resources", apk],
        capture_output=True,
        text=True,
        timeout=900,
    )
    if esito.returncode != 0:
        sys.exit(f"aapt2 dump resources e' fallito:\n{esito.stderr}")
    return esito.stdout


def percorso_risorsa(dump: str, nome: str) -> str | None:
    """Il percorso DENTRO l'APK di una risorsa-file, letto dalla tabella.

    `aapt2 dump resources` stampa due righe per una risorsa-file:

        resource 0x7f130000 xml/_generated_res_locale_config
          () (file) res/Ed.xml type=XML

    Il nome logico (prima riga) non cambia mai; il percorso (seconda) sì, perche'
    in release AGP accorcia i nomi dei file. Chi vuole leggere quel file deve
    quindi passare da qui, non da un percorso scritto a mano.
    """
    righe = dump.splitlines()
    for i, riga in enumerate(righe):
        if riga.strip().endswith(f" {nome}") and riga.strip().startswith("resource 0x"):
            for successiva in righe[i + 1 : i + 4]:
                trovato = re.search(r"\(file\) (\S+)", successiva)
                if trovato:
                    return trovato.group(1)
            return None
    return None


def leggi_apk(dump: str):
    """Estrae dal dump le stringhe e i plurals, per configurazione di lingua."""
    stringhe: dict[str, dict[str, str]] = {}
    plurals: dict[str, dict[str, dict[str, str]]] = {}
    tipo = chiave = config = None
    accumulo: list[str] | None = None

    def chiudi_accumulo():
        nonlocal accumulo
        if accumulo is not None and config is not None:
            stringhe[chiave][config] = "\n".join(accumulo)
        accumulo = None

    for riga in dump.splitlines():
        if accumulo is not None:
            # Continuazione di un valore multi-riga: aapt2 rientra di 6 spazi.
            testo = riga[6:] if riga.startswith("      ") else riga
            if testo.endswith('"'):
                accumulo.append(testo[:-1])
                chiudi_accumulo()
            else:
                accumulo.append(testo)
            continue

        m = re.match(r"^  type (\w+) ", riga)
        if m:
            tipo = m.group(1)
            chiave = None
            continue
        m = re.match(r"^    resource 0x[0-9a-f]+ \w+/(\S+)", riga)
        if m:
            chiave = m.group(1)
            if tipo == "string":
                stringhe[chiave] = {}
            elif tipo == "plurals":
                plurals[chiave] = {}
            continue
        if chiave is None:
            continue

        if tipo == "string":
            m = re.match(r'^      \((\w*)\) "(.*)$', riga)
            if not m:
                continue
            config, testo = m.group(1), m.group(2)
            if testo.endswith('"'):
                stringhe[chiave][config] = testo[:-1]
            else:
                accumulo = [testo]
        elif tipo == "plurals":
            m = re.match(r"^      \((\w*)\) \(plurals\)", riga)
            if m:
                config = m.group(1)
                plurals[chiave][config] = {}
                continue
            m = re.match(r'^        (\w+)="(.*)"$', riga)
            if m and config is not None:
                plurals[chiave][config][m.group(1)] = m.group(2)
    chiudi_accumulo()
    return stringhe, plurals


# ── Il confronto ────────────────────────────────────────────────────────────


def confronta(dizionari: str, apk: str, aapt2: str) -> tuple[list[str], dict]:
    """Confronta ogni configurazione dell'APK col suo dizionario. Restituisce (guai, numeri)."""
    default, altre = lingue_attese(dizionari)
    lingue = [default] + altre

    # Le chiavi di questo dizionario: `LINGUA_DEFAULT` per il default (cosi' come
    # le scrive il dump), il qualificatore per tutte le altre.
    sorgenti: dict[str, tuple[dict, dict]] = {}
    for lingua in lingue:
        cartella = "values" if lingua == default else f"values-{lingua}"
        chiave_config = LINGUA_DEFAULT if lingua == default else lingua
        sorgenti[chiave_config] = leggi_dizionario(os.path.join(dizionari, cartella))

    dump = dump_risorse(aapt2, apk)
    apk_s, apk_p = leggi_apk(dump)

    chiavi_default = sorgenti[LINGUA_DEFAULT][0]
    guai: list[str] = []

    # 1. Nessuna chiave persa nell'impacchettamento, e ogni lingua c'e' per intero.
    for k in chiavi_default:
        if k not in apk_s:
            guai.append(f"chiave assente dall'APK: {k}")
            continue
        for config in sorgenti:
            if config not in apk_s[k]:
                guai.append(f"chiave senza la variante `{config or 'default'}` nell'APK: {k}")

    # 2. Nessun valore divergente: il default e' la lingua dichiarata, non un'altra.
    for config, (stringhe, _) in sorgenti.items():
        for k, v in stringhe.items():
            if k not in apk_s or config not in apk_s[k]:
                continue
            if apk_s[k][config] != da_xml(v):
                guai.append(
                    f"valore divergente per {k} (`{config or 'default'}`):\n"
                    f"      sorgente: {da_xml(v)!r}\n"
                    f"      apk:      {apk_s[k][config]!r}"
                )

    # 3. Nessuna lingua di troppo: una chiave dell'app non deve avere configurazioni
    #    che nessun dizionario dichiara (una cartella copiata e poi dimenticata).
    for k in chiavi_default:
        for config in sorted(apk_s.get(k, {})):
            if config not in sorgenti:
                guai.append(f"configurazione inattesa per {k}: `{config}` (nessun `values-{config}`)")

    # 4. I plurals, tutte le quantita' in tutte le lingue.
    for config, (_, plurals) in sorgenti.items():
        for k, quantita in plurals.items():
            for q, v in quantita.items():
                letto = apk_p.get(k, {}).get(config, {}).get(q)
                if letto != da_xml(v):
                    guai.append(
                        f"plurale divergente per {k}/{q} (`{config or 'default'}`):\n"
                        f"      sorgente: {da_xml(v)!r}\n"
                        f"      apk:      {letto!r}"
                    )

    # 5. Il file di configurazione delle lingue generato da AGP, dentro l'APK.
    #
    # Il percorso si CHIEDE alla tabella delle risorse invece di scriverlo qui.
    # In release `optimizeReleaseResources` accorcia i nomi dei file — lo stesso
    # XML si chiama `res/xml/_generated_res_locale_config.xml` in debug e
    # `res/Ed.xml` in release — e cercarlo per nome dava «assente» su un APK in
    # cui c'era: un falso allarme proprio sull'artefatto che si pubblica.
    percorso = percorso_risorsa(dump, "xml/_generated_res_locale_config")
    if percorso is None:
        guai.append("la tabella risorse dell'APK non contiene xml/_generated_res_locale_config")
        esito = None
    else:
        esito = subprocess.run(
            [aapt2, "dump", "xmltree", apk, "--file", percorso],
            capture_output=True,
            text=True,
        )
        if esito.returncode != 0:
            guai.append(f"l'APK dichiara la configurazione lingue in {percorso}, ma non si legge")
            esito = None
    if esito is not None:
        dichiarate = re.findall(r'android:name\(0x[0-9a-f]+\)="([\w-]+)"', esito.stdout)
        trovato = re.search(r'android:defaultLocale\(0x[0-9a-f]+\)="([\w-]+)"', esito.stdout)
        if trovato is None or trovato.group(1) != default:
            guai.append(
                f"il defaultLocale della configurazione lingue e' {trovato and trovato.group(1)!r}, "
                f"ma `resources.properties` dichiara {default!r}"
            )
        for lingua in lingue:
            if lingua not in dichiarate:
                guai.append(f"la configurazione lingue nell'APK non dichiara `{lingua}`")

    # 6. Il manifest deve puntare a quella configurazione e all'opt-in di appcompat.
    esito = subprocess.run(
        [aapt2, "dump", "xmltree", apk, "--file", "AndroidManifest.xml"],
        capture_output=True,
        text=True,
    )
    manifest = esito.stdout
    if "android:localeConfig(0x" not in manifest:
        guai.append("il manifest nell'APK non dichiara android:localeConfig")
    if "AppLocalesMetadataHolderService" not in manifest:
        guai.append("il manifest nell'APK non dichiara AppLocalesMetadataHolderService")
    if "autoStoreLocales" not in manifest:
        guai.append("il manifest nell'APK non attiva autoStoreLocales")

    numeri = {
        "default": default,
        "lingue": lingue,
        "sorgenti": {c: (len(s), len(p)) for c, (s, p) in sorgenti.items()},
        "presenti": sum(1 for k in chiavi_default if k in apk_s),
        "per_lingua": {
            c: sum(1 for k in chiavi_default if c in apk_s.get(k, {})) for c in sorgenti
        },
        "chiavi": len(chiavi_default),
        "stringhe_apk": len(apk_s),
        "multi_riga": sum(
            1
            for k in chiavi_default
            for config, testo in apk_s.get(k, {}).items()
            if config in sorgenti and "\n" in testo
        ),
    }
    return guai, numeri


# ── Il controllo negativo ───────────────────────────────────────────────────


def muta(percorso: str, prima: str, dopo: str) -> None:
    """Sostituisce e pretende che la sostituzione sia avvenuta.

    Se un domani la chiave cambia nome, questo controllo negativo deve
    accorgersene e lamentarsi: una mutazione che non muta niente trasformerebbe
    la prova in una tautologia verde.
    """
    with open(percorso, encoding="utf-8") as f:
        testo = f.read()
    if prima not in testo:
        sys.exit(f"autotest: la stringa da mutare non esiste piu':\n  {prima}")
    with open(percorso, "w", encoding="utf-8") as f:
        f.write(testo.replace(prima, dopo, 1))


def autotest(aapt2: str | None) -> int:
    """Fabbrica tre difetti e pretende che il confronto li veda.

    I tre sono i modi di sbagliare che contano: una traduzione alterata, il
    dizionario di default ribaltato in italiano (il caso `unqualifiedResLocale`),
    e una chiave che nell'APK non esiste. Se questo controllo passa, il verde sul
    dizionario vero vuol dire qualcosa.
    """
    attesi = [
        "chiave assente dall'APK: chiave_inventata_nel_test",
        "valore divergente per auth_amber (`it`)",
        "valore divergente per auth_backup_confirm (`default`)",
    ]
    with tempfile.TemporaryDirectory(prefix="flectos-autotest-") as tmp:
        for voce in os.listdir(RES):
            if voce == "values" or voce.startswith("values-"):
                shutil.copytree(os.path.join(RES, voce), os.path.join(tmp, voce))
        shutil.copy(os.path.join(RES, "resources.properties"), tmp)
        muta(
            os.path.join(tmp, "values-it", "strings.xml"),
            '<string name="auth_amber">Accedi con Amber</string>',
            '<string name="auth_amber">Accedi con Amber (rotto)</string>',
        )
        muta(
            os.path.join(tmp, "values", "strings.xml"),
            '<string name="auth_backup_confirm">I have saved my private key somewhere safe</string>',
            '<string name="auth_backup_confirm">Ho salvato la mia chiave privata</string>',
        )
        muta(
            os.path.join(tmp, "values", "strings.xml"),
            "</resources>",
            '<string name="chiave_inventata_nel_test">Non esiste nell APK</string>\n</resources>',
        )

        comando = [sys.executable, os.path.abspath(__file__), "--dizionari", tmp]
        if aapt2:
            comando += ["--aapt2", aapt2]
        esito = subprocess.run(comando, capture_output=True, text=True)

        guai: list[str] = []
        if esito.returncode != 1:
            guai.append(f"con tre difetti fabbricati lo script e' uscito {esito.returncode}, non 1")
        if "3 problemi:" not in esito.stdout:
            guai.append("con tre difetti fabbricati lo script non ne ha contati tre")
        for atteso in attesi:
            if atteso not in esito.stdout:
                guai.append(f"il difetto non e' stato nominato: {atteso}")
        if "Tutto torna" in esito.stdout:
            guai.append("lo script ha detto che tutto torna su un dizionario manomesso")

        if guai:
            print("AUTOTEST FALLITO:")
            for g in guai:
                print(f"  - {g}")
            print("--- stdout dello script ---")
            print(esito.stdout)
            return 1
        print("autotest: i tre difetti fabbricati sono stati visti e nominati. Il verde sul dizionario vero vale.")
        return 0


# ── Ingresso ────────────────────────────────────────────────────────────────


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--apk", default=APK)
    p.add_argument("--aapt2", default=None, help="percorso di aapt2 (default: da ANDROID_HOME)")
    p.add_argument(
        "--dizionari",
        default=RES,
        help="cartella che contiene values/, values-<lingua>/ e resources.properties",
    )
    p.add_argument(
        "--autotest",
        action="store_true",
        help="controllo negativo: manomette una copia dei dizionari e pretende che il confronto la veda",
    )
    a = p.parse_args()

    if not os.path.exists(a.apk):
        sys.exit(f"APK non trovato: {a.apk}\nCostruiscilo con ./gradlew :app:assembleDebug")

    if a.autotest:
        return autotest(a.aapt2)

    aapt2 = trova_aapt2(a.aapt2)
    guai, n = confronta(a.dizionari, a.apk, aapt2)
    guai.extend(controlla_decodifica())

    print("dizionari di sorgente:")
    for config, (quante, quanti_p) in n["sorgenti"].items():
        nome = f"default ({n['default']})" if config == LINGUA_DEFAULT else config
        print(f"  {nome:<16} {quante} stringhe, {quanti_p} plurals")
    print(f"nell'APK, per `{a.apk}`:")
    print(f"  chiavi dell'app presenti:      {n['presenti']}/{n['chiavi']}")
    for config, quante in n["per_lingua"].items():
        nome = f"default ({n['default']})" if config == LINGUA_DEFAULT else config
        print(f"  chiavi con variante {nome:<14} {quante}/{n['chiavi']}")
    print(f"  stringhe totali nell'APK:      {n['stringhe_apk']} (le altre sono delle librerie)")
    print(f"  valori multi-riga ricostruiti: {n['multi_riga']} (se il contatore cala, il confronto li' sta saltando)")
    print(f"  tabella degli escape di da_xml: {'ok' if not controlla_decodifica() else 'rotta'}")

    if guai:
        print(f"\n{len(guai)} problemi:")
        for g in guai[:40]:
            print(f"  - {g}")
        if len(guai) > 40:
            print(f"  ... e altri {len(guai) - 40}")
        return 1

    print(
        f"\nTutto torna: l'APK porta tutti i dizionari ({', '.join(n['lingue'])}), "
        f"il default e' {n['default']} e ogni lingua e' completa."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
