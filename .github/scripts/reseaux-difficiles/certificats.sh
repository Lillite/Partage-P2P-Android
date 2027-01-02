#!/usr/bin/env bash
# Autorité et certificats du laboratoire RD (RD-5, RD-6), dans le dossier donné (créé s'il manque) :
#   ca.pem             autorité du laboratoire, que seuls les tests RD acceptent ;
#   site.pem           *.exemple (certificat + clé), servi par le portail ouvert ;
#   portail.pem        portail.hotel (certificat + clé), servi par le portail fermé.
# Rien n'est installé dans le système : l'autorité n'est lue que par les tests RD.
set -euo pipefail
d="${1:?dossier}"
mkdir -p "$d"
cd "$d"
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=Autorite du laboratoire RD" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -keyout ca.key -out ca.pem 2>/dev/null
for nom in site portail; do
  case "$nom" in
    site) cn="*.exemple"; san="DNS:*.exemple,DNS:flux.exemple,DNS:site.exemple,DNS:bloque.exemple,DNS:double.exemple,DNS:exemple" ;;
    portail) cn="portail.hotel"; san="DNS:portail.hotel" ;;
  esac
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$cn" -keyout "$nom.key" -out "$nom.csr" 2>/dev/null
  printf 'subjectAltName=%s\nextendedKeyUsage=serverAuth\nkeyUsage=critical,digitalSignature,keyEncipherment\nauthorityKeyIdentifier=keyid,issuer\nsubjectKeyIdentifier=hash\n' "$san" > "$nom.ext"
  openssl x509 -req -in "$nom.csr" -CA ca.pem -CAkey ca.key -CAcreateserial -days 2 \
    -extfile "$nom.ext" -out "$nom.crt" 2>/dev/null
  cat "$nom.crt" "$nom.key" > "$nom.pem"
done
