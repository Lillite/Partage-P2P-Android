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
manquants=0
veut() { [ "$choix" = tous ] || [[ ",$choix," == *",$1,"* ]]; }
# Client impossible à préparer : une case « Préparation du client » en échec (jamais une disparition
# silencieuse du tableau), dans INTEROP_RESULTATS s'il est donné ; le job échoue à la fin.
absent() { # clé nom raison
  manquants=$((manquants + 1))
  echo "::error::$2 : $3"
  [ -n "${INTEROP_RESULTATS:-}" ] || return 0
  mkdir -p "$INTEROP_RESULTATS"
  python3 -I -c 'import json,sys; json.dump({"reseau": "BitTorrent", "client": sys.argv[1], "scenario": "preparation", "libelle": "Préparation du client", "statut": "echec", "message": sys.argv[2]}, open(sys.argv[3], "w"), ensure_ascii=False)' \
    "$2" "$3" "$INTEROP_RESULTATS/$1-preparation.case.json"
}
tirer() { # clé nom image [image de secours]
  local cle=$1 nom=$2; shift 2
  for img in "$@"; do
    # Registres limités en débit (toomanyrequests) : attentes croissantes, 5 essais par image.
    for essai in 1 2 3 4 5; do
      docker pull -q "$img" >/dev/null && { prets[$cle]=$img; return 0; }
      sleep $((essai * 30))
    done
  done
  absent "$cle" "$nom" "image $* indisponible après 5 essais par registre"
}
construire() { # clé nom
  local img="partage-interop/$1:latest" journal
  journal=$(mktemp)
  for essai in 1 2 3; do
    docker build --pull --progress=plain -t "$img" -f "$ici/clients/$1.Dockerfile" "$ici/clients" >"$journal" 2>&1 && { prets[$1]=$img; rm -f "$journal"; return 0; }
    sleep $((essai * 30))
  done
  echo "--- construction de l'image $1 (fin du journal) ---"
  tail -n 60 "$journal"
  absent "$1" "$2" "construction de l'image impossible après 3 essais ($(grep -m1 -iE 'npm error|E: |error' "$journal" | cut -c1-200))"
  rm -f "$journal"
}
veut qbittorrent && tirer qbittorrent qBittorrent qbittorrentofficial/qbittorrent-nox:latest
veut transmission && tirer transmission Transmission lscr.io/linuxserver/transmission:latest docker.io/linuxserver/transmission:latest
declare -A noms=([rtorrent]=rTorrent [aria2]=aria2 [webtorrent]=WebTorrent [biglybt]=BiglyBT)
for c in rtorrent aria2 webtorrent biglybt; do veut "$c" && construire "$c" "${noms[$c]}"; done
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
echo "manquants=${manquants}" >> "${GITHUB_OUTPUT:-/dev/null}"
