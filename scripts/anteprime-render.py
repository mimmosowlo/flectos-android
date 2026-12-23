#!/usr/bin/env python3
"""Rende in PNG le anteprime dei componenti veri, senza dispositivo.

Perche' esiste, e perche' non basta il plugin da solo: `updateDebugScreenshotTest`
di AGP applica il plugin, compila le anteprime e genera la configurazione per il
motore di rendering, ma poi il motore non scopre **niente** e non produce nessuna
immagine. Il motivo e' misurato (vedi `PIANO-i18n-android.md` §5.7): il motore
cerca i metodi annotati `@PreviewTest`, e quell'annotazione la inietta un plugin
del compilatore Kotlin che con la compilazione Kotlin integrata di AGP 8.13 non
gira. Le anteprime restano con la sola `@Preview`, e per il motore non esistono.

Questo script chiude il giro a mano, senza toccare il codice dell'app:

  1. fa compilare le anteprime a Gradle (serve la configurazione del motore);
  2. impacchetta le classi delle anteprime in un jar e lo infila nella voce
     `screenshotTestJars`, che il plugin lascia vuota;
  3. lancia il motore JUnit con selettori di METODO per le funzioni annotate
     `@PreviewTest`, come farebbe il toolchain vero;
  4. lascia i PNG in `app/build/outputs/screenshotTest-results/preview/debug/rendered`
     e le copie di riferimento in `app/src/screenshotTestDebug/reference`.

Il worker di rendering deve girare su **Java 21**: `layoutlib` 16.x e' compilato
per la 65.0, e con Java 17 il motore muore con `UnsupportedClassVersionError`. Il
build invece resta su Java 17, che e' l'unico ad avere `javac` su questa macchina.

Uso:
    python3 scripts/anteprime-render.py
    python3 scripts/anteprime-render.py --java21 /percorso/bin/java
"""
from __future__ import annotations

import argparse
import glob
import hashlib
import os
import re
import shutil
import subprocess
import sys

RADICE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RADICE = os.path.abspath(RADICE)
GRADLE_HOME = os.environ.get("GRADLE_USER_HOME", os.path.expanduser("~/.gradle"))
LAVORO = os.path.join(RADICE, "app", "build", "anteprime")
CLASSI = os.path.join(
    RADICE,
    "app", "build", "intermediates", "built_in_kotlinc", "debugScreenshotTest",
    "compileDebugScreenshotTestKotlin", "classes",
)
CONFIG = os.path.join(RADICE, "app", "build", "tmp", "updateDebugScreenshotTest",
                      "preview_screenshot_config.properties")
RENDER = os.path.join(RADICE, "app", "build", "outputs", "screenshotTest-results",
                      "preview", "debug", "rendered")
PACCHETTO = "com.flectos.anteprime.ProvaRenderingKt"

LANCIATORE = r"""
import com.android.tools.screenshot.PreviewTest;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Seleziona i metodi annotati @PreviewTest, come fa il toolchain vero. */
public class Lancio {
    public static void main(String[] args) throws Exception {
        LauncherDiscoveryRequestBuilder b = LauncherDiscoveryRequestBuilder.request();
        int quanti = 0;
        for (String nome : args) {
            Class<?> c = Class.forName(nome);
            for (Method m : c.getDeclaredMethods()) {
                if (m.isAnnotationPresent(PreviewTest.class) && Modifier.isStatic(m.getModifiers())) {
                    b.selectors(DiscoverySelectors.selectMethod(c, m.getName(), m.getParameterTypes()));
                    quanti++;
                }
            }
        }
        System.out.println("anteprime annotate @PreviewTest: " + quanti);
        Launcher launcher = LauncherFactory.create();
        SummaryGeneratingListener somma = new SummaryGeneratingListener();
        launcher.execute(
                b.filters(EngineFilter.includeEngines("preview-screenshot-test-engine")).build(),
                somma);
        PrintWriter out = new PrintWriter(System.out, true);
        somma.getSummary().printTo(out);
        somma.getSummary().printFailuresTo(out);
    }
}
"""


def trova_java21(esplicito: str | None) -> str:
    """Java 21, che serve al worker di rendering."""
    if esplicito:
        return esplicito
    candidati = sorted(glob.glob("/usr/lib/jvm/java-2[1-9]*/bin/java"))
    if not candidati:
        sys.exit(
            "Serve un Java 21 per il rendering (layoutlib 16.x richiede la class file 65.0),\n"
            "e non ne ho trovato nessuno in /usr/lib/jvm. Passane uno con --java21."
        )
    return candidati[0]


def classpath_del_worker() -> str:
    """La classpath che Gradle ha usato per il worker: contiene motore e layoutlib.

    Il nome del file cambia a ogni esecuzione, quindi si cerca per contenuto
    invece che per nome. Se non c'e', vuol dire che `updateDebugScreenshotTest`
    non e' ancora girato.
    """
    for percorso in sorted(glob.glob(os.path.join(GRADLE_HOME, ".tmp", "gradle-worker-classpath*txt")),
                           key=os.path.getmtime, reverse=True):
        testo = open(percorso, encoding="utf-8", errors="replace").read()
        if "screenshot-validation-junit-engine" in testo:
            m = re.search(r'-cp\s+"(.*)"', testo, re.S)
            if m:
                return m.group(1)
    sys.exit("Non trovo la classpath del worker con il motore di rendering in "
             f"{GRADLE_HOME}/.tmp: fai girare prima `./gradlew :app:updateDebugScreenshotTest`.")


def esegui(comando: list[str], **kw) -> subprocess.CompletedProcess:
    print("+", " ".join(comando[:3]), "…")
    return subprocess.run(comando, text=True, **kw)


def coppie_identiche(immagini: list[str]) -> list[tuple[str, dict[str, str]]]:
    """Le anteprime che, cambiando solo la lingua, hanno prodotto gli stessi pixel.

    L'accoppiamento si fa sul NOME dell'anteprima senza il suffisso di lingua
    (`postura-quattro-en` con `postura-quattro-it`), **non** sul nome della
    funzione Kotlin: quello contiene gia' la lingua (`PosturaQuattroInglese`), e
    accoppiare per funzione non confronterebbe mai niente — la guardia sarebbe
    verde per costruzione. E' l'errore che ho fatto la prima volta.

    Il controllo negativo e' stato fatto a mano, fuori dallo script: copiando
    un PNG da `-en` a `-it` questa funzione lo nomina, e rifacendo il caso vero
    dei due dialoghi (immagini vuote identiche) nomina `consegna`. Se un domani
    si aggiunge un'anteprima di dialogo, e' questa che lo dice.
    """
    gruppi: dict[str, dict[str, str]] = {}
    for percorso in immagini:
        m = re.match(r"^[^_]+_(?P<nome>.+)_[0-9a-f]{8}_\d+\.png$", os.path.basename(percorso))
        if not m:
            continue
        nome = m.group("nome")
        lingua = nome.rsplit("-", 1)[-1]
        base = nome[: -len(lingua) - 1]
        impronta = hashlib.sha256(open(percorso, "rb").read()).hexdigest()
        gruppi.setdefault(base, {})[lingua] = impronta
    return [
        (base, lingue)
        for base, lingue in sorted(gruppi.items())
        if len(lingue) > 1 and len(set(lingue.values())) == 1
    ]


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--java21", default=None, help="binario di java 21 (default: primo in /usr/lib/jvm)")
    p.add_argument("--salta-gradle", action="store_true", help="non ricompilare le anteprime")
    a = p.parse_args()

    java21 = trova_java21(a.java21)

    if not a.salta_gradle:
        esito = esegui([os.path.join(RADICE, "gradlew"), ":app:updateDebugScreenshotTest"],
                       cwd=RADICE, capture_output=True)
        if esito.returncode != 0:
            sys.stderr.write(esito.stdout[-4000:] + esito.stderr[-2000:])
            return esito.returncode

    if not os.path.isdir(CLASSI):
        sys.exit(f"Non trovo le classi delle anteprime in {CLASSI}: "
                 "fai girare `./gradlew :app:updateDebugScreenshotTest`.")
    if not os.path.exists(CONFIG):
        sys.exit(f"Non trovo la configurazione del motore in {CONFIG}.")

    os.makedirs(LAVORO, exist_ok=True)
    classi_lancio = os.path.join(LAVORO, "classi-lancio")
    shutil.rmtree(classi_lancio, ignore_errors=True)
    os.makedirs(classi_lancio, exist_ok=True)

    # 1. le classi delle anteprime in un jar: e' la voce che il plugin lascia vuota.
    jar = os.path.join(LAVORO, "anteprime.jar")
    if os.path.exists(jar):
        os.remove(jar)
    esegui([shutil.which("jar") or "jar", "cf", jar, "-C", CLASSI, "."], check=True)

    # 2. la configurazione del motore, con quel jar al posto del vuoto.
    config = os.path.join(LAVORO, "config.properties")
    righe = []
    with open(CONFIG, encoding="utf-8") as f:
        for riga in f:
            if riga.startswith("PreviewScreenshotTestEngineInput.screenshotTestJars="):
                riga = f"PreviewScreenshotTestEngineInput.screenshotTestJars={jar}\n"
            righe.append(riga)
    with open(config, "w", encoding="utf-8") as f:
        f.writelines(righe)

    # 3. il lanciatore.
    sorgente = os.path.join(LAVORO, "Lancio.java")
    with open(sorgente, "w", encoding="utf-8") as f:
        f.write(LANCIATORE)
    cp = classpath_del_worker()
    javac = os.path.join(os.path.dirname(java21), "javac")
    if not os.path.exists(javac):
        javac = shutil.which("javac") or "javac"
    esegui([javac, "-nowarn", "-cp", f"{CLASSI}:{cp}", "-d", classi_lancio, sorgente], check=True)

    # 4. il motore, sul worker di Java 21.
    comando = [
        java21,
        f"-DPreviewScreenshotTestEngineInput.configFile={config}",
        "-Djava.awt.headless=true",
        "-Dlayoutlib.thread.profile.slow-rendering.enable=false",
        "-cp", f"{CLASSI}:{cp}:{classi_lancio}",
        "Lancio", PACCHETTO,
    ]
    print("+ rendo le anteprime su", java21)
    esito = esegui(comando, capture_output=True)
    print(esito.stdout)
    if esito.returncode != 0:
        sys.stderr.write(esito.stderr[-4000:])
        return esito.returncode

    immagini = sorted(glob.glob(os.path.join(RENDER, "**", "*.png"), recursive=True))
    if not immagini:
        print("\nNessuna immagine prodotta: guarda l'output qui sopra.", file=sys.stderr)
        return 1

    # Guardia: due anteprime che differiscono SOLO per la lingua devono dare
    # immagini diverse. Se sono identiche, la lingua non e' arrivata al
    # contenuto — tipico delle finestre di dialogo, che il renderer non cattura
    # e che escono come un rettangolo vuoto uguale in tutte le lingue. Senza
    # questo controllo un'immagine vuota passerebbe per «verificato».
    sospette = coppie_identiche(immagini)
    if sospette:
        print(f"\n{len(sospette)} anteprime rendono la STESSA immagine in lingue diverse,")
        print("quindi la lingua non arriva al contenuto (o l'anteprima e' vuota):")
        for base, lingue in sospette:
            print(f"  {base}  lingue: {', '.join(sorted(lingue))}")
        return 1
    print(f"\n{len(immagini)} immagini in {os.path.relpath(RENDER, RADICE)}:")
    for i in immagini:
        print("  " + os.path.relpath(i, RADICE))
    return 0


if __name__ == "__main__":
    sys.exit(main())
