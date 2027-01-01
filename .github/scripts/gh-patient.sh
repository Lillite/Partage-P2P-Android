#!/usr/bin/env bash
# Lance une commande gh et, si GitHub répond par la limite d'appels (jeton des robots : 1 000 appels
# par heure pour tout le dépôt), attend son renouvellement puis réessaie, au lieu d'échouer (#487).
# Toute autre erreur est rendue telle quelle, sans nouvel essai : un vrai échec reste visible.
# Usage : gh-patient.sh gh api … ; la sortie de la commande va sur la sortie standard.
# GH_PATIENT_MAX : attente totale permise, en secondes (20 min par défaut).
set -uo pipefail
reste=${GH_PATIENT_MAX:-1200}
erreur=$(mktemp)
trap 'rm -f -- "$erreur"' EXIT
while :; do
    code=0
    "$@" 2>"$erreur" || code=$?
    cat "$erreur" >&2
    if [ "$code" -eq 0 ]; then
        exit 0
    fi
    if ! grep -qiE "rate limit exceeded|secondary rate limit" "$erreur"; then
        exit "$code"
    fi
    # La page rate_limit ne compte pas dans la limite.
    fin=$(gh api rate_limit --jq '.resources.core.reset' 2>/dev/null || true)
    maintenant=$(date +%s)
    if [[ "$fin" =~ ^[0-9]+$ ]] && [ "$fin" -gt "$maintenant" ]; then
        attente=$((fin - maintenant + 5))
    else
        attente=60  # limite secondaire, ou heure de fin illisible
    fi
    if [ "$attente" -gt "$reste" ]; then
        echo "::error::Limite d'appels de GitHub : renouvellement dans ${attente} s, au-delà de l'attente permise. Ce n'est pas un défaut de l'appli." >&2
        exit "$code"
    fi
    echo "Limite d'appels de GitHub atteinte : nouvel essai dans ${attente} s." >&2
    sleep "$attente"
    reste=$((reste - attente))
done
