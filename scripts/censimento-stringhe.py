#!/usr/bin/env python3
"""Censimento del testo utente hardcoded nei sorgenti Kotlin di Flectos Android.

Perche' un lexer e non una grep: una regex sulle virgolette legge i commenti
(che in questo progetto sono italiani e NON si traducono), legge gli apostrofi
dentro i char literal, e sbaglia l'accoppiamento quando una stringa contiene un
escape o un template. Il guardiano del sito ha trovato cinque difetti di questo
tipo MISURANDO, non leggendo: qui si parte da un tokenizzatore vero.

Uso:
    python3 scripts/censimento-stringhe.py            # riepilogo per file
    python3 scripts/censimento-stringhe.py --dettaglio # ogni stringa trovata
    python3 scripts/censimento-stringhe.py --json     # macchina
"""
from __future__ import annotations

import json
import os
import re
import sys
from collections import defaultdict

RADICE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "kotlin")

# ── Il tokenizzatore ────────────────────────────────────────────────────────


def tokenizza(src: str):
    """Estrae i letterali di stringa VERI, saltando commenti, char e backtick.

    Restituisce una lista di tuple (inizio, fine, tipo, contenuto) dove tipo e'
    'string' (doppi apici) o 'raw' (tripli apici). Gli indici sono offset nel
    sorgente, e servono a calcolare riga e contesto.
    """
    n = len(src)
    i = 0
    fuori = []
    while i < n:
        c = src[i]
        # Commento di riga.
        if c == "/" and i + 1 < n and src[i + 1] == "/":
            j = src.find("\n", i)
            i = n if j < 0 else j
            continue
        # Commento di blocco. In Kotlin i commenti di blocco ANNIDANO: senza il
        # contatore, `/* /* */ */` chiuderebbe al primo `*/` e il resto del
        # commento verrebbe letto come codice.
        if c == "/" and i + 1 < n and src[i + 1] == "*":
            prof = 1
            i += 2
            while i < n and prof:
                if src[i] == "/" and i + 1 < n and src[i + 1] == "*":
                    prof += 1
                    i += 2
                elif src[i] == "*" and i + 1 < n and src[i + 1] == "/":
                    prof -= 1
                    i += 2
                else:
                    i += 1
            continue
        # Stringa grezza: nessun escape, puo' andare a capo. Il contenuto puo'
        # contenere virgolette singole e doppie, mai tre di fila.
        if src.startswith('"""', i):
            j = src.find('"""', i + 3)
            if j < 0:
                j = n
                fuori.append((i, n, "raw", src[i + 3 :]))
                i = n
            else:
                fuori.append((i, j + 3, "raw", src[i + 3 : j]))
                i = j + 3
            continue
        if c == '"':
            j = i + 1
            buf = []
            while j < n:
                if src[j] == "\\":
                    buf.append(src[j : j + 2])
                    j += 2
                    continue
                if src[j] == '"' or src[j] == "\n":
                    break
                buf.append(src[j])
                j += 1
            fuori.append((i, j + 1, "string", "".join(buf)))
            i = j + 1
            continue
        # Char literal: `'a'`, `'\n'`, `'\''`. L'apostrofo NON apre una stringa.
        if c == "'":
            j = i + 1
            while j < n:
                if src[j] == "\\":
                    j += 2
                    continue
                if src[j] == "'" or src[j] == "\n":
                    break
                j += 1
            i = j + 1
            continue
        # Identificatore fra backtick (`fun nome con spazi`).
        if c == "`":
            j = src.find("`", i + 1)
            i = n if j < 0 else j + 1
            continue
        i += 1
    return fuori


TEMPLATE_GRAFFE = re.compile(r"\$\{[^}]*\}")
TEMPLATE_VAR = re.compile(r"\$[A-Za-z_][A-Za-z0-9_]*")


def parti_letterali(contenuto: str) -> list[str]:
    """Le parti di testo di un template, senza `$var` e `${...}`."""
    senza = TEMPLATE_GRAFFE.sub("\u0000", contenuto)
    senza = TEMPLATE_VAR.sub("\u0000", senza)
    return [p for p in senza.split("\u0000") if p.strip()]


# ── Il rilevatore di italiano ───────────────────────────────────────────────

ACCENTI = re.compile(r"[àèéìòùÀÈÉÌÒÙ]")

PAROLE_FUNZIONE = re.compile(
    r"\b(il|lo|la|le|gli|un|una|uno|del|della|dei|delle|dello|che|non|per|con|sono|tuo|tua|tuoi|tue|"
    r"questo|questa|questi|queste|puoi|deve|devi|essere|già|anche|solo|tutti|tutte|mai|senza|nella|nel|"
    r"al|alla|dal|dalla|come|quando|dove|più|meno|adesso|suo|sua|quel|quella|quello|tra|fra|oppure|sul|"
    r"sulla|agli|dai|dallo|sia|viene|vengono|quindi|però|dopo|prima|sempre|niente|nulla|qualcosa|chi|cosa|"
    r"cui|se|ha|hai|hanno|era|stato|stata|fare|fatto|qui|nei|nelle|dallo|dagli|loro|nostro|vostro)\b",
    re.IGNORECASE,
)

# Forme ESPLICITE, mai `\w*` finale: `notifica\w*` riconoscerebbe l'inglese
# `notifications`. E' l'errore che il guardiano del sito ha pagato con 71 falsi
# positivi. Qui la lista e' estesa col vocabolario dell'app Android, che il sito
# non ha (chiamate, squilli, biometria, Drive, gruppi).
PAROLE_DOMINIO = re.compile(
    r"\b(messaggi|messaggio|utente|utenti|cartella|cartelle|impostazioni|impostazione|chiave|chiavi|identità|"
    r"gruppo|gruppi|giorno|giorni|settimana|settimane|mese|mesi|anno|anni|minuto|minuti|secondo|secondi|errore|"
    r"errori|avviso|avvisi|attenzione|sicurezza|rubrica|rubriche|soprannome|soprannomi|allegato|allegati|allegata|"
    r"allegate|notifica|notifiche|chiamata|chiamate|dispositivo|dispositivi|profilo|profili|copia|copiato|copiata|"
    r"salva|salvato|salvata|chiudi|chiuso|annulla|elimina|eliminare|eliminato|conferma|confermare|caricamento|"
    r"caricato|anteprima|destinatario|destinatari|mittente|mittenti|consegna|consegnato|consegnata|sostegno|"
    r"donazione|donazioni|sessione|sessioni|accesso|verifica|verificare|registrazione|esposto|esposta|espone|"
    r"cifratura|cifrato|cifrata|cifrati|cifrate|blocca|bloccare|bloccato|sblocca|silenzia|silenziare|archivia|"
    r"archiviare|rimuovi|rimuovere|riprova|invia|inviare|inviato|inoltra|inoltrare|inoltro|reazione|reazioni|"
    r"scadenza|scadenze|scaduto|scaduta|consenso|quota|disponibile|impossibile|fallito|fallita|falliti|riuscito|"
    r"riuscita|valido|valida|richiesto|richiede|necessario|necessaria|configurato|configurata|configurazione|"
    r"attivato|attivata|disattivato|disattivata|nascondi|mostra|apri|crea|aggiungi|modifica|gestisci|seleziona|"
    r"condividi|scarica|carica|sostituisci|ripristina|annullare|chiudere|accettare|rifiutare|ignorare|suggerimento|"
    r"benvenuto|nessuno|nessuna|nessun|cerca|cercare|cercato|pubblico|pubblica|pubblici|pubbliche|indipendente|"
    r"indipendenti|nuovo|nuova|nuovi|nuove|pronto|pronta|connessione|connesso|disconnesso|ricevuto|ricevuta|letto|"
    r"letta|attesa|salvataggio|incolla|condiviso|visibile|nascosto|nascosta|attivo|attiva|sicuro|sicura|torna|"
    r"sposta|azioni|azione|elenco|elemento|elementi|titolo|soglia|esito|colonna|colonne|ordinare|ordina|"
    r"deseleziona|selezionati|selezionato|scatta|esporta|squillo|squilli|squillare|rispondi|rifiuta|riaggancia|"
    r"microfono|fotocamera|fotocamere|foto|video|vocale|sblocco|sbloccare|impronta|biometria|biometrica|pin|"
    r"promemoria|ricevuti|inviati|bozza|bozze|silenzioso|suoneria|vibrazione|badge|conversazione|conversazioni|"
    r"contatto|contatti|invito|inviti|membro|membri|amministratore|amministratori|proprietario|cancella|"
    r"cancellare|cancellato|riprovare|scaricare|caricare|scegli|scegliere|inserisci|digitare|scrivi|scrivere|"
    r"scritto|leggi|leggere|letto|aprire|creare|aggiungere|modificare|gestire|selezionare|condividere|"
    r"sostituire|ripristinare|accettato|rifiutato|ignorato|inviata|ricevuta|attendere|attendi|completato|"
    r"completata|avviato|avviata|terminato|terminata|interrotto|interrotta|perso|persa|occupato|occupata|"
    r"disponibile|non disponibile|profilo|nickname|nota|note|musica|suono|record|predefinito|predefinita)\b",
    re.IGNORECASE,
)

# Contesti in cui una stringa NON e' testo utente.
LOG = re.compile(r"\b(Log\.[dviwe]|println|System\.out\.print|printStackTrace|Timber\.\w+|log\()\s*\([^)]*$")
REGOLE = re.compile(r"(Regex\(|\.matches\(|\.toRegex\()")

# Un indirizzo email o un URL: un DATO, non una frase. Senza questo filtro
# `https://flectos.com/allegati` finisce nel conteggio, perche' contiene la
# parola «allegati» — e riscriverlo romperebbe il recapito.
EMAIL_O_URL = re.compile(r"^\S+@\S+\.\S+$|^[a-zA-Z][a-zA-Z0-9+.-]*://")

# Un identificatore PUNTATO: chiave di traduzione, dominio, percorso di modulo.
# `identity.field.nome` contiene la parola «nome», ma un identificatore non si
# traduce: e' un NOME.
IDENTIFICATORE = re.compile(r"^[A-Za-z][\w-]*(?:\.[\w-]+)+$")


def sembra_italiano(testo: str) -> bool:
    """Conservativo: meglio perdere una stringa rara che gridare al lupo."""
    t = testo.strip()
    if len(t) < 3:
        return False
    if not re.search(r"[a-zA-ZàèéìòùÀÈÉÌÒÙ]", t):
        return False
    if EMAIL_O_URL.match(t):
        return False
    if IDENTIFICATORE.match(t):
        return False
    if ACCENTI.search(t):
        return True
    if PAROLE_DOMINIO.search(t):
        return True
    funzioni = {m.group(0).lower() for m in PAROLE_FUNZIONE.finditer(t)}
    return len(funzioni) >= 2


# ── La scansione ────────────────────────────────────────────────────────────


def riga_di(src: str, indice: int) -> int:
    return src.count("\n", 0, indice) + 1


def e_log(src: str, inizio: int) -> bool:
    """La stringa sta dentro una chiamata di log? Si guarda la riga corrente."""
    inizio_riga = src.rfind("\n", 0, inizio) + 1
    prima = src[inizio_riga:inizio]
    return bool(LOG.search(prima))


def scandisci(percorso: str):
    with open(percorso, encoding="utf-8") as f:
        src = f.read()
    trovate = []
    for inizio, fine, tipo, contenuto in tokenizza(src):
        if e_log(src, inizio):
            continue
        for parte in parti_letterali(contenuto):
            if not sembra_italiano(parte):
                continue
            trovate.append(
                {
                    "riga": riga_di(src, inizio),
                    "testo": parte.strip(),
                    "raw": tipo == "raw",
                }
            )
    return trovate


def file_kotlin():
    for radice, _dirs, files in os.walk(RADICE):
        for nome in sorted(files):
            if nome.endswith(".kt"):
                yield os.path.join(radice, nome)


def main() -> int:
    dettaglio = "--dettaglio" in sys.argv
    come_json = "--json" in sys.argv

    per_file: dict[str, list] = {}
    totale = 0
    for percorso in file_kotlin():
        rel = os.path.relpath(percorso, RADICE)
        v = scandisci(percorso)
        if v:
            per_file[rel] = v
            totale += len(v)

    if come_json:
        print(json.dumps({"totale": totale, "file": len(per_file), "perFile": per_file}, ensure_ascii=False, indent=1))
        return 0

    ordinati = sorted(per_file.items(), key=lambda kv: -len(kv[1]))
    print(f"STRINGHE ITALIANE SOSPETTE: {totale} in {len(per_file)} file\n")
    print(f"{'stringhe':>8}  file")
    for rel, v in ordinati:
        print(f"{len(v):>8}  {rel}")

    if dettaglio:
        print("\n" + "=" * 70)
        for rel, v in ordinati:
            print(f"\n### {rel}")
            for x in v:
                print(f"  {x['riga']:>5}: {x['testo'][:110]}")

    if "--file" in sys.argv:
        # Ogni letterale di UN file, anche quelli che il rilevatore NON segnala.
        #
        # Serve durante la migrazione di un blocco: il rilevatore e'
        # conservativo per scelta, quindi «Accedi», «Chat», «Entra in FLECTOS»
        # non le vede (una parola sola senza accenti, o identica in inglese).
        # Un file migrato leggendo solo le sue segnalazioni resterebbe con
        # dentro meta' del testo utente, e sembrerebbe finito.
        quale = sys.argv[sys.argv.index("--file") + 1]
        percorso = os.path.join(RADICE, quale)
        with open(percorso, encoding="utf-8") as f:
            src = f.read()
        print(f"\n{'=' * 70}\n### TUTTI I LETTERALI — {quale}\n")
        for inizio, _fine, tipo, contenuto in tokenizza(src):
            if e_log(src, inizio):
                continue
            for parte in parti_letterali(contenuto):
                p = parte.strip()
                if not p:
                    continue
                marca = "IT" if sembra_italiano(p) else "  "
                print(f"  {marca} {riga_di(src, inizio):>5}: {p[:120]}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
