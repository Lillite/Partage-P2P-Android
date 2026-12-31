#!/usr/bin/env bash
# Journal brut d'un job GitHub Actions sur la sortie standard : journal-job.sh <dépôt> <id du job>.
#
# Depuis fin décembre 2026, gh refuse d'écrire une réponse qui contient des séquences de terminal
# (« the response contains terminal escape sequences; pass --allow-escape-sequences ») : presque
# tous nos journaux en ont (couleurs de Gradle, de l'émulateur). Le robot « Relance des robots »
# lisait alors un journal vide et ne relançait plus aucune panne passagère (31 déc. 2026). Les
# anciennes versions de gh ne connaissent pas l'option : on l'essaie, puis on retombe sans elle.
# Le journal n'est jamais affiché dans un terminal ici, seulement filtré par grep.
#
# La même fonction est recopiée dans .github/workflows/relance.yml, qui ne récupère aucun fichier
# du dépôt ; test_journal_job.py vérifie que les deux copies restent identiques.
set -euo pipefail

# DEBUT journal_job
journal_job() {
  local err
  err=$(mktemp)
  if gh api --allow-escape-sequences "repos/$1/actions/jobs/$2/logs" 2>"$err"; then
    rm -f "$err"
    return 0
  fi
  if grep -q "unknown flag: --allow-escape-sequences" "$err"; then
    rm -f "$err"
    gh api "repos/$1/actions/jobs/$2/logs"
    return
  fi
  cat "$err" >&2
  rm -f "$err"
  return 1
}
# FIN journal_job

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  [ $# -eq 2 ] || { echo "usage : $0 <dépôt> <id du job>" >&2; exit 64; }
  journal_job "$1" "$2"
fi
