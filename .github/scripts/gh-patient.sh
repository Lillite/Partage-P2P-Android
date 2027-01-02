#!/usr/bin/env bash
# Lance une commande gh et, si GitHub répond par la limite d'appels (jeton des robots : 1 000 appels
# par heure pour tout le dépôt), attend son renouvellement puis réessaie, au lieu d'échouer (#487).
# Toute autre erreur est rendue telle quelle, sans nouvel essai : un vrai échec reste visible.
# Usage : gh-patient.sh gh api … ; la sortie de la commande va sur la sortie standard, une seule
# fois : celle de l'essai qui réussit, ou celle du dernier essai (gh écrit aussi le corps JSON d'une
# erreur sur la sortie standard, qui ne doit pas se mêler au résultat d'un essai suivant).
# GH_PATIENT_MAX : attente totale permise, en secondes (20 min par défaut).
set -uo pipefail
reste=${GH_PATIENT_MAX:-1200}
sortie=$(mktemp)
erreur=$(mktemp)
trap 'rm -f -- "$sortie" "$erreur"' EXIT
while :; do
    code=0
    "$@" >"$sortie" 2>"$erreur" || code=$?
    cat "$erreur" >&2
    if [ "$code" -eq 0 ]; then
        cat "$sortie"
        exit 0
    fi
    if ! grep -qiE "rate limit exceeded|secondary rate limit" "$erreur" "$sortie"; then
        cat "$sortie"
        exit "$code"
    fi
    # La page rate_limit ne compte pas dans la limite. On n'attend sa fin de fenêtre que si la
    # limite principale est vraiment épuisée ; sinon c'est la limite secondaire : une minute.
    etat=$(gh api rate_limit --jq '"\(.resources.core.remaining) \(.resources.core.reset)"' 2>/dev/null || true)
    read -r restants fin <<< "$etat"
    maintenant=$(date +%s)
    if [ "${restants:-}" = 0 ] && [[ "${fin:-}" =~ ^[0-9]+$ ]] && [ "$fin" -gt "$maintenant" ]; then
        attente=$((fin - maintenant + 5))
    else
        attente=60
    fi
    if [ "$attente" -gt "$reste" ]; then
        cat "$sortie"
        echo "::error::Limite d'appels de GitHub : renouvellement dans ${attente} s, au-delà de l'attente permise. Ce n'est pas un défaut de l'appli." >&2
        exit "$code"
    fi
    echo "Limite d'appels de GitHub atteinte : nouvel essai dans ${attente} s." >&2
    sleep "$attente"
    reste=$((reste - attente))
done
