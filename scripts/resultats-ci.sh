#!/usr/bin/env bash
# Résultats de tous les robots de la CI pour un commit, une branche ou une PR, lisibles sans
# l'interface web ni l'onglet Security : état de chaque contrôle, ses annotations (constats de
# Lint, Detekt, CodeQL, zizmor, Gitleaks, tests en échec, performances…), et les lignes
# d'erreur des jobs en échec. Demande seulement `gh` connecté avec la lecture du dépôt.
#   scripts/resultats-ci.sh                 la branche courante
#   scripts/resultats-ci.sh 24              la PR n° 24
#   scripts/resultats-ci.sh main | <sha>    une branche ou un commit
#   TOUT=1 scripts/resultats-ci.sh …        aussi les annotations des contrôles réussis
set -euo pipefail
depot="${DEPOT:-Lillite/Partage-P2P-Android}"
cible="${1:-$(git rev-parse --abbrev-ref HEAD)}"
if [[ "$cible" =~ ^[0-9]+$ ]]; then
    sha=$(gh api "repos/$depot/pulls/$cible" --jq .head.sha)
else
    sha=$(gh api "repos/$depot/commits/$cible" --jq .sha)
fi
echo "Commit $sha"
gh api "repos/$depot/commits/$sha/check-runs?per_page=100" \
    --jq '.check_runs[] | [.id, .name, .status, (.conclusion // "-"), .output.annotations_count] | @tsv' |
    sort -t$'\t' -k2 |
    while IFS=$'\t' read -r id nom etat conclusion nb; do
        printf '%-14s %-10s %s\n' "$conclusion" "$etat" "$nom"
        if [[ "$nb" != "0" && ( "$conclusion" != "success" || -n "${TOUT:-}" ) ]]; then
            gh api "repos/$depot/check-runs/$id/annotations?per_page=50" \
                --jq '.[] | "    [\(.annotation_level)] \(.path):\(.start_line) \(.title // "") : \(.message | split("\n")[0])"' || true
        fi
        if [[ "$conclusion" == "failure" ]]; then
            "$(cd "$(dirname "$(readlink -f "$0")")" && pwd)/../.github/scripts/journal-job.sh" "$depot" "$id" 2>/dev/null |
                grep -E '##\[error\]|FAILED|What went wrong|Exception|AssertionError|^e: ' | sed 's/^[^ ]* /    /' | head -25 || true
        fi
    done
