#!/usr/bin/env bash
# Vérifie que scripts/retrace.sh rend lisible une pile de la version optimisée (cahier PF-A6) :
# prend dans mapping.txt une classe vraiment renommée par R8, écrit une pile qui la cite sous son
# nom court, et exige que le script redonne le vrai nom.
set -euo pipefail
mapping=app/build/outputs/mapping/release/mapping.txt
# Un seul awk qui s'arrête à la première classe renommée (pas de « | head » : sous pipefail, le
# SIGPIPE reçu par awk ferait échouer le script).
ligne=$(awk '/^[A-Za-z0-9_.$]+ -> [A-Za-z0-9_.$]+:$/ && $1 != substr($3, 1, length($3) - 1) { print; exit }' "$mapping")
original=${ligne%% -> *}
court=${ligne##* -> }; court=${court%:}
if [ -z "$original" ]; then
  echo "Aucune classe renommée dans mapping.txt : rien à relire."
  exit 0
fi
pile="$RUNNER_TEMP/pile.txt"
printf 'java.lang.IllegalStateException: essai\n\tat %s.a(SourceFile:1)\n' "$court" > "$pile"
sortie=$(scripts/retrace.sh "$mapping" "$pile")
echo "$sortie"
if ! grep -qF "$original" <<< "$sortie"; then
  echo "::error::scripts/retrace.sh n'a pas retrouvé $original à partir de $court"
  exit 1
fi
echo "Relecture des piles : $court → $original"
