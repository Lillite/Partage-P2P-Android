#!/usr/bin/env bash
# Nom d'étiquette d'une release (RL-1). Un seul endroit pour le calculer, appelé par build.yml.
#
# v<partage.version>-build.<N sur 5 chiffres>, par ex. v1.0.0-alpha1-build.00460.
# GitHub range les releases d'un même jour en comparant les noms comme du texte : sans les zéros,
# « build.94 » passait devant « build.452 ». Avec 5 chiffres, ordre du texte = ordre des nombres.
# La mise à jour intégrée (UpdatePolicy.versionCode) lit build\.(\d+) : « 00460 » donne bien 460.
#
# La version finale garde cette forme (v1.0.0-build.02400) : sans numéro de build, aucun téléphone
# déjà équipé ne la verrait (RL-33, publier-version.yml).
#
# Usage : etiquette-release.sh <version> <numéro de build>
set -euo pipefail
version="${1:?version manquante}"
build="${2:?numéro de build manquant}"
if ! [[ "$build" =~ ^[0-9]+$ ]] || (( 10#$build > 99999 )); then
  echo "numéro de build invalide : $build" >&2
  exit 1
fi
printf 'v%s-build.%05d\n' "$version" "$((10#$build))"
