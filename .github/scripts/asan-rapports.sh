#!/usr/bin/env bash
# Rapports d'AddressSanitizer du robot asan.yml : chaque fichier <dossier>/asan.* écrit par le
# détecteur (asan.<programme>.<pid>) est affiché en entier dans le journal (pile de la faute, de
# l'allocation et de la libération). Un rapport d'erreur (« ERROR: …Sanitizer ») est annoncé en
# erreur et fait échouer l'étape ; un fichier sans erreur (simple avertissement du détecteur) est
# affiché et annoncé en avertissement. Aucun fichier : aucune faute signalée.
#   .github/scripts/asan-rapports.sh <dossier>
set -uo pipefail
dossier=${1:?dossier des rapports (log_path d\'ASAN_OPTIONS)}
# Texte d'une commande de workflow GitHub : %, CR et LF échappés, dans cet ordre.
esc() { local s=${1//'%'/%25}; s=${s//$'\r'/%0D}; printf '%s' "${s//$'\n'/%0A}"; }
n=0
while IFS= read -r -d '' f; do
  nom=$(basename "$f")
  if erreur=$(grep -m1 -E 'ERROR: [A-Za-z]+Sanitizer' "$f"); then
    n=$((n + 1))
    echo "::error title=AddressSanitizer::$(esc "$erreur") ($nom)"
  else
    echo "::warning title=AddressSanitizer::$(esc "$(head -1 "$f")") ($nom)"
  fi
  echo "##[group]Rapport $nom"
  cat "$f"
  echo "##[endgroup]"
done < <(find "$dossier" -maxdepth 1 -type f -name 'asan.*' -print0 2>/dev/null | sort -z)
if [ "$n" -eq 0 ]; then
  echo "Aucune faute mémoire signalée par AddressSanitizer."
  exit 0
fi
echo "$n rapport(s) d'AddressSanitizer : faute mémoire dans le code natif."
exit 1
