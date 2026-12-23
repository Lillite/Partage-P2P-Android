#!/bin/bash
# LE-46 (tests du lot 4c) : lance de vrais clients sur la machine de la CI, pour RemoteInteropTest :
#   qBittorrent (qbittorrent-nox statique de userdocs, dernière version publiée), Web API 2.x ;
#   Transmission 4.0 (paquet Ubuntu 24.04), ancien protocole RPC ;
#   Transmission 4.1 ou plus (image lscr.io/linuxserver/transmission), JSON-RPC 2.0.
# Chacun a un identifiant et un mot de passe. Sortie : build/clients-distants/endpoints.properties
# (une ligne par client : nom=type|url|identifiant|mot de passe|version). Un client qui ne démarre
# pas est seulement absent du fichier ; le test le signale comme une case en échec. Rien ne va dans l'APK.
set -uo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
out="$root/build/clients-distants"
rm -rf "$out" && mkdir -p "$out"
props="$out/endpoints.properties"
: > "$props"
user=partage
pass=$(head -c 12 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')

attendre() { # url
  for _ in $(seq 1 60); do
    code=$(curl -s -o /dev/null -w '%{http_code}' "$1" || true)
    [ "$code" != "000" ] && return 0
    sleep 1
  done
  return 1
}

# --- qBittorrent ---------------------------------------------------------------------------
qbt() {
  local bin="$out/qbittorrent-nox" prof="$out/qbt" port=18080
  curl -fsSL -o "$bin" https://github.com/userdocs/qbittorrent-nox-static/releases/latest/download/x86_64-qbittorrent-nox || return 1
  chmod +x "$bin"
  mkdir -p "$prof/qBittorrent/config"
  # WebUI\Password_PBKDF2 : PBKDF2-HMAC-SHA512, 100 000 tours, sel de 16 octets (format de qBittorrent)
  local hash
  hash=$(python3 -I -c 'import hashlib,os,base64,sys
s=os.urandom(16); h=hashlib.pbkdf2_hmac("sha512", sys.argv[1].encode(), s, 100000)
print(base64.b64encode(s).decode()+":"+base64.b64encode(h).decode())' "$pass")
  cat > "$prof/qBittorrent/config/qBittorrent.conf" <<CONF
[LegalNotice]
Accepted=true

[Preferences]
WebUI\\Port=$port
WebUI\\Username=$user
WebUI\\Password_PBKDF2="@ByteArray($hash)"
WebUI\\LocalHostAuth=true
WebUI\\HostHeaderValidation=false
Connection\\PortRangeMin=0
CONF
  "$bin" --profile="$prof" --webui-port=$port --confirm-legal-notice > "$out/qbt.log" 2>&1 &
  attendre "http://127.0.0.1:$port/" || return 1
  local v
  v=$("$bin" --version 2>/dev/null | head -1)
  echo "qbittorrent=QBITTORRENT|http://127.0.0.1:$port|$user|$pass|$v" >> "$props"
}

# --- Transmission 4.0 (paquet) ------------------------------------------------------------
tr40() {
  sudo apt-get install -y -qq transmission-daemon > /dev/null || return 1
  sudo systemctl stop transmission-daemon 2>/dev/null || true
  local dir="$out/tr40" port=19092
  mkdir -p "$dir/dl"
  cat > "$dir/settings.json" <<JSON
{"rpc-enabled": true, "rpc-port": $port, "rpc-bind-address": "127.0.0.1",
 "rpc-authentication-required": true, "rpc-username": "$user", "rpc-password": "$pass",
 "rpc-whitelist-enabled": true, "rpc-whitelist": "127.0.0.1", "download-dir": "$dir/dl",
 "dht-enabled": false, "lpd-enabled": false, "pex-enabled": false, "port-forwarding-enabled": false}
JSON
  transmission-daemon --config-dir "$dir" --logfile "$out/tr40.log" || return 1
  attendre "http://127.0.0.1:$port/transmission/rpc" || return 1
  echo "transmission40=TRANSMISSION|http://127.0.0.1:$port|$user|$pass|$(transmission-daemon --version 2>&1 | head -1)" >> "$props"
}

# --- Transmission 4.1+ (image linuxserver) ------------------------------------------------
tr41() {
  local port=19091
  docker run -d --name tr41 -p 127.0.0.1:$port:9091 -e USER="$user" -e PASS="$pass" -e WHITELIST='*' \
    -e PUID="$(id -u)" -e PGID="$(id -g)" lscr.io/linuxserver/transmission:latest > /dev/null || return 1
  attendre "http://127.0.0.1:$port/transmission/rpc" || return 1
  local v
  v=$(docker exec tr41 transmission-daemon --version 2>&1 | head -1)
  echo "transmission41=TRANSMISSION|http://127.0.0.1:$port|$user|$pass|$v" >> "$props"
}

qbt || echo "::warning::qBittorrent n'a pas démarré"
tr40 || echo "::warning::Transmission 4.0 n'a pas démarré"
tr41 || echo "::warning::Transmission (linuxserver) n'a pas démarré"
# versions pour le tableau (libellé du client = version), sans les mots de passe
cut -d'|' -f1,5 "$props" | sed -e 's/=[A-Z]*|/=/' -e 's/^qbittorrent=/qBittorrent=/' -e 's/^transmission40=/Transmission 4.0=/' -e 's/^transmission41=/Transmission=/'
