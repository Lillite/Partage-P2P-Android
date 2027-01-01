#!/usr/bin/env bash
# Rapports d'AddressSanitizer du robot asan.yml : chaque fichier <dossier>/asan.<pid> écrit par le
# détecteur est affiché en entier dans le journal (pile de la faute, de l'allocation et de la
# libération), annoncé en erreur, et fait échouer l'étape. Aucun fichier : aucune faute signalée.
#   .github/scripts/asan-rapports.sh <dossier>
set -uo pipefail
dossier=${1:?dossier des rapports (log_path d\'ASAN_OPTIONS)}
n=0
while IFS= read -r -d '' f; do
  n=$((n + 1))
  resume=$(grep -m1 -E 'ERROR: [A-Za-z]+Sanitizer' "$f" || head -1 "$f")
  echo "::error title=AddressSanitizer::${resume//$'\n'/ } ($(basename "$f"))"
  echo "##[group]Rapport $(basename "$f")"
  cat "$f"
  echo "##[endgroup]"
done < <(find "$dossier" -maxdepth 1 -type f -name 'asan.*' -print0 2>/dev/null | sort -z)
if [ "$n" -eq 0 ]; then
  echo "Aucune faute mémoire signalée par AddressSanitizer."
  exit 0
fi
echo "$n rapport(s) d'AddressSanitizer : faute mémoire dans le code natif."
exit 1
