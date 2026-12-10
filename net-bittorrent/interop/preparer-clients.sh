#!/usr/bin/env bash
# Prépare les clients BitTorrent de ClientsExternesInteropTest (tableau d'interopérabilité, IO-2) :
# télécharge les dernières images officielles (qBittorrent, Transmission) et construit les autres
# (rTorrent, aria2, WebTorrent, BiglyBT) depuis net-bittorrent/interop/clients/*.Dockerfile.
# Écrit les versions et empreintes dans $1 (JSON, lu par tableaux.py). Un client qui ne se prépare
# pas est signalé et ignoré : les autres sont quand même testés.
#   preparer-clients.sh <versions.json> [clients séparés par des virgules | tous]
set -uo pipefail
ici=$(cd "$(dirname "$0")" && pwd)
sortie=${1:?fichier de versions}
choix=${2:-tous}
declare -A prets=()
veut() { [ "$choix" = tous ] || [[ ",$choix," == *",$1,"* ]]; }
tirer() { # clé image
  for essai in 1 2 3; do docker pull -q "$2" >/dev/null && { prets[$1]=$2; return 0; }; sleep $((essai * 10)); done
  echo "::warning::Image $2 indisponible : $1 ne sera pas testé."
}
construire() { # clé
  local img="partage-interop/$1:latest"
  for essai in 1 2; do
    docker build --pull -q -t "$img" -f "$ici/clients/$1.Dockerfile" "$ici/clients" >/dev/null && { prets[$1]=$img; return 0; }
    sleep 15
  done
  echo "::warning::Construction de l'image $1 impossible : $1 ne sera pas testé."
}
veut qbittorrent && tirer qbittorrent qbittorrentofficial/qbittorrent-nox:latest
veut transmission && tirer transmission lscr.io/linuxserver/transmission:latest
for c in rtorrent aria2 webtorrent biglybt; do veut "$c" && construire "$c"; done
{
  echo "{"
  premier=1
  for c in "${!prets[@]}"; do
    d=$(docker image inspect --format '{{if .RepoDigests}}{{index .RepoDigests 0}}{{else}}{{.Id}}{{end}}' "${prets[$c]}" | sed 's/.*@//' | cut -c1-19)
    [ $premier = 1 ] || echo ","
    premier=0
    printf '  "image-%s": "%s"' "$c" "$d"
  done
  echo
  echo "}"
} > "$sortie"
liste=$(IFS=,; echo "${!prets[*]}")
echo "Clients prêts : ${liste:-aucun}"
echo "clients=${liste}" >> "${GITHUB_OUTPUT:-/dev/null}"
