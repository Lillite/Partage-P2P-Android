#!/usr/bin/env bash
# Refait gradle/verification-metadata.xml : l'empreinte SHA-256 de chaque bibliothèque et de chaque outil
# que Gradle télécharge. À lancer après tout changement de version (gradle/libs.versions.toml, plugins,
# wrapper), puis relire le diff : seules les bibliothèques changées doivent y apparaître.
#   scripts/empreintes.sh            tout refaire (long : compile les deux versions, lint et Detekt)
#   scripts/empreintes.sh rapide     seulement les bibliothèques déclarées (suffit souvent)
# Gradle ajoute sans jamais retirer : les anciennes versions sont ôtées ici d'abord, sauf en « rapide ».
set -euo pipefail
cd "$(dirname "$0")/.."
fichier=gradle/verification-metadata.xml
ecrire=(./gradlew --write-verification-metadata sha256 --no-configuration-cache)
if [ "${1:-}" = rapide ]; then
  "${ecrire[@]}" -Pcouverture help
else
  python3 -I .github/scripts/empreintes.py vider "$fichier"
  # « help » résout toutes les configurations déclarées ; les autres tâches, celles que les outils
  # Android, R8, Lint, Detekt et Kover créent en cours de route.
  # L'extension RAR suit : elle n'a rien de plus que l'autre, et télécharge UnRAR en dehors de Gradle.
  "${ecrire[@]}" -Pcouverture help
  "${ecrire[@]}" :app:assembleDebug :app:assembleDebugAndroidTest :extension-python:assembleDebug
  # Une version à la fois : ensemble, elles dépassent la mémoire de Gradle sur un petit PC.
  for tache in :app:assembleRelease :app:assembleBenchmarkRelease :app:assembleNonMinifiedRelease :baselineprofile:assemble; do
    "${ecrire[@]}" "$tache"
  done
  "${ecrire[@]}" -Ppartage.testsOptimises :app:assembleOptimiseeTests :app:assembleOptimiseeTestsAndroidTest
  "${ecrire[@]}" detekt :app:lintDebug :extension-python:lintDebug
fi
# aapt2 pour les contributeurs sous Windows et macOS : la CI (Linux) ne le télécharge jamais.
python3 -I .github/scripts/empreintes.py autres-systemes "$fichier"
python3 -I .github/scripts/empreintes.py controler "$fichier"
