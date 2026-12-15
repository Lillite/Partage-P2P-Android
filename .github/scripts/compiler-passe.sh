#!/usr/bin/env bash
# Double compilation (reproductibilite.yml, cahier RP-9) : lance une commande de compilation dans
# l'environnement figé, en passe 1 (conditions normales) ou en passe 2 (conditions différentes :
# autre dossier hors de l'espace de travail, autre utilisateur, masque de droits 0002, 2 cœurs).
#   compiler-passe.sh <1|2> <dossier du dépôt> <commande…>
# Écrit le dossier effectif de la compilation dans $GITHUB_OUTPUT (clé « dossier »).
set -euo pipefail
passe=$1; depot=$(cd "$2" && pwd); shift 2
if [ "$passe" = 1 ]; then
  (cd "$depot" && reproductible/compiler.sh "$@")
  echo "dossier=$depot" >> "${GITHUB_OUTPUT:-/dev/null}"
  exit 0
fi
id compilateur >/dev/null 2>&1 || sudo useradd -m -u 4242 -G docker compilateur
base=/srv/compil/un/autre/dossier/plus/profond/partage
sudo mkdir -p "$base"
sudo cp -a "$depot/." "$base/"
sudo chown -R compilateur "$base"
printf -v cmd '%q ' "$@"
# La passe 2 reconstruit l'image de l'environnement figé elle-même (pas de cache partagé : le dossier du
# runner ne lui est pas accessible, et deux constructions indépendantes renforcent la comparaison).
# PARTAGE_REPRO_UMASK : le masque 0002 s'applique aussi DANS le conteneur (reproductible/compiler.sh),
# là où tourne vraiment la compilation (un conteneur démarre sinon avec 022).
sudo -u compilateur env HOME=/home/compilateur RUNNER_TEMP=/tmp JOBS=2 GITHUB_RUN_NUMBER="${GITHUB_RUN_NUMBER:-}" \
  PARTAGE_REPRO_UMASK=0002 \
  bash -c "umask 0002; cd '$base' && git config --global --add safe.directory '$base' && reproductible/compiler.sh $cmd"
sudo chmod -R a+rX "$base"
echo "dossier=$base" >> "${GITHUB_OUTPUT:-/dev/null}"
