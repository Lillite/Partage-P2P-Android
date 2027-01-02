#!/usr/bin/env bash
# Ouvre un ticket quand un robot planifié (le lundi) trouve un problème sur main, pour que
# quelqu'un le voie : personne ne regarde l'onglet Actions. Un seul ticket ouvert par sujet ;
# s'il existe déjà, on y ajoute le lien de la nouvelle exécution.
# Usage : signaler.sh "Titre" "Texte" ["Détail"]   (GH_TOKEN, GITHUB_REPOSITORY, GITHUB_RUN_ID requis)
# « Détail », facultatif, est ajouté au commentaire quand le ticket existe déjà.
set -euo pipefail
titre="$1"
texte="$2"
detail="${3:-}"
lien="${GITHUB_SERVER_URL:-https://github.com}/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID"
num=$(gh issue list -R "$GITHUB_REPOSITORY" --state open --search "\"$titre\" in:title" --json number,title \
    --jq "map(select(.title == \"$titre\")) | .[0].number // empty")
if [ -n "$num" ]; then
    gh issue comment "$num" -R "$GITHUB_REPOSITORY" --body "Toujours présent : $lien${detail:+

$detail}"
    echo "Ticket #$num mis à jour."
else
    gh issue create -R "$GITHUB_REPOSITORY" --title "$titre" --label ci \
        --body "$texte

Exécution : $lien

_Ouvert par un robot planifié. Le fermer une fois corrigé._"
fi
