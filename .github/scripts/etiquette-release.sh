#!/usr/bin/env bash
# Nom d'étiquette d'une release (RL-1). Un seul endroit pour le calculer, appelé par build.yml.
#
# Pré-version (fusion sur main) : v<versionName>-build.<N sur 5 chiffres>, par ex. v1.0.0-alpha1-build.00460.
# GitHub range les releases d'un même jour en comparant les noms comme du texte : sans les zéros,
# « build.94 » passait devant « build.452 ». Avec 5 chiffres, ordre du texte = ordre des nombres.
# La mise à jour intégrée (UpdatePolicy.versionCode) lit build\.(\d+) : « 00460 » donne bien 460.
#
# Version (étiquette v* poussée à la main) : le nom de l'étiquette, tel quel.
#
# Usage : etiquette-release.sh <versionName> <numéro de build> <GITHUB_REF>
set -euo pipefail
version="${1:?versionName manquant}"
build="${2:?numéro de build manquant}"
ref="${3:-refs/heads/main}"
if [[ "$ref" == refs/tags/v* ]]; then
  echo "${ref#refs/tags/}"
  exit 0
fi
if ! [[ "$build" =~ ^[0-9]+$ ]] || (( 10#$build > 99999 )); then
  echo "numéro de build invalide : $build" >&2
  exit 1
fi
printf 'v%s-build.%05d\n' "$version" "$((10#$build))"
