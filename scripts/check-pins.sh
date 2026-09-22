#!/usr/bin/env bash
#
# Verifica che i pin in network_security_config.xml combacino ancora con la
# catena reale degli host pinnati, e avvisa se `expiration` si avvicina.
#
# Esiste perché il difetto che ha reso inutile il pinning precedente era
# INVISIBILE: il certificato foglia di nostr.build era stato ruotato, il pin non
# combaciava più e l'app continuava a funzionare passando solo dal pin di
# riserva. Nessun errore, nessun log, nessuno se ne è accorto per settimane —
# se ne è accorto un audit. Un controllo che gira da solo trasforma quel
# silenzio in una build rossa.
#
# Uso:  scripts/check-pins.sh [percorso/network_security_config.xml]
# Esce 1 se un host non ha piu' NESSUN pin valido, o se expiration e' passata.
set -uo pipefail

CONFIG="${1:-app/src/main/res/xml/network_security_config.xml}"
# Giorni di preavviso prima della scadenza dichiarata nel pin-set.
GIORNI_AVVISO=90

[ -f "$CONFIG" ] || { echo "::error::config non trovata: $CONFIG"; exit 1; }

problemi=0
oggi=$(date -u +%s)


# Estrae le coppie (dominio, pin...) da ogni <domain-config>.
domini=$(python3 - "$CONFIG" <<'PY'
import sys, xml.etree.ElementTree as ET
radice = ET.parse(sys.argv[1]).getroot()
for dc in radice.findall('domain-config'):
    ps = dc.find('pin-set')
    # FL-47: un domain-config SENZA pin-set non si salta piu' in silenzio. Prima
    # spariva dall'elenco, quindi un pin-set rimosso (o mai messo) non veniva
    # verificato da nessuno e lo script usciva verde: la stessa forma di guasto
    # silenzioso che questo controllo esiste per intercettare.
    if ps is None:
        for d in dc.findall('domain'):
            print('|'.join([d.text.strip(), '', '']))  # nessun pin: lo segnala lo shell
        continue
    for d in dc.findall('domain'):
        pin = [p.text.strip() for p in ps.findall('pin') if p.text]
        # Separatore '|' e non spazio: con expiration assente i campi
        # slitterebbero e i pin finirebbero letti come data.
        print('|'.join([d.text.strip(), ps.get('expiration', ''), ','.join(pin)]))
PY
)

# FL-47: se l'estrazione non trova NESSUN dominio il controllo non ha verificato
# niente, e uscire verdi in quello stato e' peggio che non avere il controllo:
# dice "pin a posto" su un file che potrebbe non avere piu' un solo pin.
if [ -z "$domini" ]; then
    echo "::error::nessun dominio con pin-set in $CONFIG: il controllo non ha verificato nulla"
    exit 1
fi

while IFS='|' read -r host scadenza pin_attesi; do
    [ -n "$host" ] || continue
    echo "== $host =="

    # --- scadenza del pin-set ---
    if [ -n "$scadenza" ]; then
        ts=$(date -u -d "$scadenza" +%s 2>/dev/null || echo 0)
        if [ "$ts" -eq 0 ]; then
            echo "::error::expiration illeggibile per $host: '$scadenza'"
            problemi=$((problemi + 1))
        else
            giorni=$(( (ts - oggi) / 86400 ))
            if [ "$giorni" -lt 0 ]; then
                echo "::error::$host — il pin-set e' SCADUTO da $(( -giorni )) giorni: il pinning non e' piu' applicato"
                problemi=$((problemi + 1))
            elif [ "$giorni" -lt "$GIORNI_AVVISO" ]; then
                # FL-68 (audit 2026-09-21): era un WARNING, e un avviso giallo in un
                # job settimanale che nessuno legge lascia scadere il pin-set in
                # silenzio: con expiration passata Android NON applica piu' i pin e
                # l'app accetta qualunque certificato valido per quell'host. La
                # soglia e' tarata per dare mesi di preavviso (il job gira il
                # lunedi'), quindi un rosso qui e' un lavoro da fare, non rumore.
                echo "::error::$host — il pin-set scade fra $giorni giorni (soglia $GIORNI_AVVISO): rialza expiration"
                problemi=$((problemi + 1))
            else
                echo "  expiration fra $giorni giorni: ok"
            fi
        fi
    else
        # Senza expiration, un cambio di CA taglia fuori ogni installazione
        # esistente senza possibilita' di rimedio lato server.
        echo "::error::$host — pin-set senza attributo expiration"
        problemi=$((problemi + 1))
    fi

    # --- almeno un pin deve combaciare con la catena reale ---
    tmp=$(mktemp -d)
    timeout 25 openssl s_client -connect "$host:443" -servername "$host" -showcerts </dev/null 2>/dev/null \
      | awk -v d="$tmp" '/-----BEGIN CERTIFICATE-----/{n++} n{print > (d "/c" n ".pem")}'

    if ! ls "$tmp"/c*.pem >/dev/null 2>&1; then
        # Un host irraggiungibile non e' un pin sbagliato: si avvisa e basta,
        # o un blip di rete farebbe fallire una verifica di sicurezza.
        echo "::warning::$host irraggiungibile, verifica dei pin saltata"
        rm -rf "$tmp"; continue
    fi

    vivi=""
    for f in "$tmp"/c*.pem; do
        p=$(openssl x509 -in "$f" -pubkey -noout 2>/dev/null \
            | openssl pkey -pubin -outform der 2>/dev/null \
            | openssl dgst -sha256 -binary | openssl enc -base64)
        vivi="$vivi $p"
    done
    rm -rf "$tmp"

    trovati=0
    IFS=',' read -ra attesi <<< "$pin_attesi"
    for a in "${attesi[@]}"; do
        if [[ " $vivi " == *" $a "* ]]; then
            trovati=$((trovati + 1))
        else
            echo "::warning::$host — pin non piu' presente nella catena: $a"
        fi
    done

    if [ "$trovati" -eq 0 ]; then
        echo "::error::$host — NESSUN pin configurato combacia: l'app non raggiungera' piu' questo host"
        echo "  catena attuale:$vivi"
        problemi=$((problemi + 1))
    elif [ "$trovati" -lt "${#attesi[@]}" ]; then
        # FL-68: un solo pin valido significa che la RISERVA non c'e' piu'. E' lo
        # stato in cui si e' verificato il guasto precedente: il leaf ruotato, il
        # pin non piu' combaciante, e l'app che continuava a funzionare passando
        # DAL SOLO pin di riserva. Al prossimo rinnovo non c'e' nulla dopo: errore.
        echo "::error::$host — solo $trovati pin su ${#attesi[@]} combaciano: la riserva e' andata, aggiornala prima del prossimo rinnovo"
        problemi=$((problemi + 1))
    else
        echo "  tutti i $trovati pin combaciano"
    fi
done <<< "$domini"

if [ "$problemi" -gt 0 ]; then
    echo "::error::$problemi problema/i sui pin"
    exit 1
fi
echo "pin a posto"
