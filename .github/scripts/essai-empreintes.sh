#!/usr/bin/env bash
# Preuve qu'une bibliothèque modifiée est refusée : une empreinte est faussée le temps de l'essai, et la
# compilation doit s'arrêter sur la vérification ; puis, avec la vraie liste, elle doit réussir.
# Le fichier d'origine est toujours remis.
set -euo pipefail
cd "$(dirname "$0")/../.."
fichier=gradle/verification-metadata.xml
python3 -I .github/scripts/empreintes.py controler "$fichier"
journal=$(mktemp) copie=$(mktemp)
cp "$fichier" "$copie"
trap 'cp "$copie" "$fichier"; rm -f "$copie" "$journal"' EXIT
python3 -I .github/scripts/empreintes.py fausser "$fichier"
if ./gradlew --no-configuration-cache --no-build-cache :core:compileKotlin --rerun > "$journal" 2>&1; then
  echo "::error::Une bibliothèque dont l'empreinte ne correspond pas a été acceptée"
  exit 1
fi
if ! grep -q "Dependency verification failed" "$journal"; then
  tail -40 "$journal"
  echo "::error::La compilation a échoué pour une autre raison que l'empreinte"
  exit 1
fi
echo "Bibliothèque modifiée : refusée."
cp "$copie" "$fichier"
./gradlew --no-configuration-cache :core:compileKotlin
echo "Vraies bibliothèques : acceptées."
