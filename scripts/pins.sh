#!/usr/bin/env bash
# Calcola i pin SPKI (SHA-256, base64) di ogni certificato della catena di un host.
# È la forma che Android si aspetta in network_security_config.xml.
set -uo pipefail

host="$1"
port="${2:-443}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

timeout 25 openssl s_client -connect "$host:$port" -servername "$host" -showcerts </dev/null 2>/dev/null \
  | awk -v d="$tmp" '/-----BEGIN CERTIFICATE-----/{n++} n{print > (d "/cert" n ".pem")}'

echo "== $host =="
for f in "$tmp"/cert*.pem; do
  [ -e "$f" ] || continue
  subj=$(openssl x509 -in "$f" -noout -subject 2>/dev/null | sed 's/^subject=//')
  notafter=$(openssl x509 -in "$f" -noout -enddate 2>/dev/null | sed 's/^notAfter=//')
  pin=$(openssl x509 -in "$f" -pubkey -noout 2>/dev/null \
        | openssl pkey -pubin -outform der 2>/dev/null \
        | openssl dgst -sha256 -binary | openssl enc -base64)
  echo "  $subj"
  echo "    scade: $notafter"
  echo "    pin  : $pin"
done
