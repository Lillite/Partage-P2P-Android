#!/usr/bin/env bash
# PF-H9 : mesure la version de référence (main avant ce changement) sur le même émulateur, juste
# après les mesures de cette version, et range ses résultats dans mesures-ref/ (et, sur une PR,
# les mêmes tests de cette version remesurés dans mesures-revu/).
#
# Pourquoi : d'une machine de la CI à l'autre, le même code donne des temps jusqu'à deux fois plus
# longs (24 déc. : durée d'une image des onglets 4,7 ms sur 11b27671, 9,0 et 10,0 ms sur
# 849885e2 et d59298bd, qui l'encadrent). L'étalon PF-H7 (démarrage des Réglages d'Android) n'a
# vu que ×1,14 : comparer à des exécutions passées, même corrigées, donnait de fausses alertes.
# Mesurées sur la même machine, à quelques minutes d'écart, les deux versions ne diffèrent plus
# que par leur code.
#
# Même profil de démarrage pour les deux (celui que ce passage vient de produire) et mêmes
# bibliothèques natives : seul le code Kotlin et les ressources diffèrent. Les mesures de
# référence viennent des tests de mesure de la référence elle-même : une mesure ajoutée par ce
# changement n'a simplement pas de référence.
#
# Usage : mesurer-reference.sh <commit de référence | parent> [fichier des tests à mesurer].
# Le passage du lundi donne le commit du passage du lundi précédent (#368), sans fichier.
# « parent » : le premier parent du commit mesuré, c'est-à-dire main à jour pour le commit de fusion
# d'une PR (refs/pull/N/merge) ou d'une file de fusion. Avec un fichier (un nom de test par ligne,
# donné par comparer-mesures.py --a-reverifier), seuls ces tests sont mesurés sur la référence :
# sur une PR, seulement ceux que la comparaison avec les exécutions passées de main dit dégradés.
# Fichier vide : rien de suspect, rien à mesurer. Sans fichier (envoi sur main) : toutes les mesures. N'échoue jamais le job : sans référence, comparer-mesures.py se rabat sur
# les exécutions passées de main, et le dit.
#
# Sur une PR, les mêmes tests de cette version sont ensuite remesurés dans un passage court
# identique (mesures-revu/), et c'est lui qu'on compare à la référence.
#
# Limites connues, écrites pour ne rien cacher : l'ordre des passages est fixe. Sur main, la
# référence passe après cette version ; sur une PR, cette version remesurée passe après la
# référence, et une machine qui ralentit en cours de passage la ferait paraître plus lente (biais
# prudent). comparer-mesures.py le signale quand l'étalon des deux côtés diffère. La référence a
# le profil de démarrage produit pour cette version, très proche du sien.
set -uo pipefail
ref="${1:-}"
if [ "$ref" = parent ]; then
  # La CI récupère le commit mesuré seul (clone à profondeur 1) : git show n'y voit aucun parent,
  # mais l'objet commit les nomme toujours. Rien à télécharger pour les lire.
  ref=$(git cat-file -p HEAD 2>/dev/null | sed -n 's/^parent //p' | head -1)
  if [ -z "$ref" ]; then
    echo "::warning::Parent du commit mesuré introuvable : pas de référence à machine égale, comparaison avec les exécutions passées de main."
    exit 0
  fi
fi
if [ -z "$ref" ] || [ "$ref" = "0000000000000000000000000000000000000000" ]; then
  echo "Pas de version de référence pour ce passage : comparaison avec les exécutions passées de main."
  exit 0
fi
liste="${2:-}"
filtre=()
if [ -n "$liste" ]; then
  if [ ! -s "$liste" ]; then
    echo "Aucune mesure dégradée par rapport aux exécutions passées de main : la référence n'est pas mesurée (PF-H9)."
    exit 0
  fi
  echo "Mesures à revérifier sur la référence, à machine égale : $(paste -sd' ' "$liste")"
fi
racine=$(pwd)
arbre="$racine/../reference-mesures"
rm -rf "$arbre" "${racine:?}/mesures-ref"
git worktree prune 2>/dev/null || true
echo "::group::Référence $ref : récupération et compilation"
if ! git fetch --no-tags --depth=1 origin "$ref" || ! git worktree add --detach "$arbre" "$ref"; then
  echo "::endgroup::"
  echo "::warning::Référence $ref introuvable : comparaison avec les exécutions passées de main."
  exit 0
fi
mkdir -p "$arbre/native" "$arbre/app/src/release/generated"
cp -r "$racine/native/out" "$arbre/native/out"
rm -rf "${arbre:?}/app/src/release/generated/baselineProfiles"
cp -r "$racine/app/src/release/generated/baselineProfiles" "$arbre/app/src/release/generated/baselineProfiles"
if [ -n "$liste" ]; then
  # Chaque test nommé est cherché dans les mesures de la référence elle-même : un test qu'elle n'a
  # pas encore n'a simplement pas de référence.
  classes=()
  mesures=()
  while read -r t; do
    [ -n "$t" ] || continue
    f=$(grep -rlE "fun $t\(" "$arbre/baselineprofile/src" 2>/dev/null | head -1)
    [ -n "$f" ] || continue
    paquet=$(sed -nE 's/^package ([a-zA-Z0-9_.]+).*/\1/p' "$f" | head -1)
    classes+=("$paquet.$(basename "$f" .kt)#$t")
    mesures+=("$t")
  done < "$liste"
  if [ ${#classes[@]} -eq 0 ]; then
    echo "::endgroup::"
    echo "La référence n'a aucun des tests à revérifier : comparaison avec les exécutions passées de main."
    exit 0
  fi
  filtre=("-Pandroid.testInstrumentationRunnerArguments.class=$(IFS=,; echo "${classes[*]}")")
fi
echo "::endgroup::"
mkdir -p "$racine/mesures-ref"
cd "$arbre" || { rm -rf "${racine:?}/mesures-ref"; exit 0; }
# Les applis de l'émulateur : la référence remplace cette version (même nom de paquet).
adb uninstall fr.lillite.partage >/dev/null 2>&1 || true
# Compilée d'abord, à part, puis une minute de repos : la mesure ne suit pas une compilation.
if ! ./gradlew :app:assembleBenchmarkRelease :baselineprofile:assemble; then
  echo "::warning::La référence $ref ne se compile pas : comparaison avec les exécutions passées de main."
  rm -rf "${racine:?}/mesures-ref"
  exit 0
fi
sleep "${PARTAGE_REPOS_REFERENCE:-60}"  # réglable pour les tests des scripts seulement
if ! ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark "${filtre[@]}"; then
  python3 "$racine/.github/scripts/resume-tests.py" baselineprofile/build/outputs/androidTest-results || true
  echo "::warning::Les mesures de la référence $ref ont échoué : comparaison avec les exécutions passées de main."
  rm -rf "${racine:?}/mesures-ref"
  exit 0
fi
find baselineprofile/build/outputs -name '*benchmarkData.json' -exec cp {} "$racine/mesures-ref/" \;
echo "$ref" > "$racine/mesures-ref/commit.txt"
# Seulement les tests trouvés et mesurés sur la référence : un test listé sans référence garde son verdict.
if [ -n "$liste" ]; then printf '%s\n' "${mesures[@]}" > "$racine/mesures-ref/tests.txt"; fi
ls -la "$racine/mesures-ref"

# Sur une PR (liste), les mêmes tests de cette version sont mesurés à nouveau, juste après et dans
# les mêmes conditions que la référence : un passage court, juste après une installation. Vu sur
# la PR 321 (code de l'appli identique des deux côtés) : les étapes du démarrage mesurées dans le
# passage complet paraissaient 22 à 33 % plus lentes que celles de la référence mesurée seule. Ce
# n'était pas le code, mais le contexte de la mesure. La comparaison se fait donc entre deux
# passages courts identiques (mesures-revu/ contre mesures-ref/).
if [ -n "$liste" ]; then
  cd "$racine" || exit 0
  rm -rf "${racine:?}/mesures-revu"
  adb uninstall fr.lillite.partage >/dev/null 2>&1 || true
  # Comme pour la référence : compilé d'abord (déjà à jour d'habitude), puis une minute de repos.
  ./gradlew :app:assembleBenchmarkRelease :baselineprofile:assemble || true
  sleep "${PARTAGE_REPOS_REFERENCE:-60}"
  # Les résultats du passage complet restent en place pour l'artefact : seuls les plus récents sont repris.
  if ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark "${filtre[@]}"; then
    mkdir -p "$racine/mesures-revu"
    find baselineprofile/build/outputs -name '*benchmarkData.json' -newer "$racine/mesures-ref/commit.txt" -exec cp {} "$racine/mesures-revu/" \;
    [ -n "$(ls "${racine:?}/mesures-revu" 2>/dev/null)" ] || rm -rf "${racine:?}/mesures-revu"
  else
    python3 "$racine/.github/scripts/resume-tests.py" baselineprofile/build/outputs/androidTest-results || true
  fi
  if [ ! -d "$racine/mesures-revu" ]; then
    echo "::warning::Les mêmes tests de cette version n'ont pas pu être mesurés à nouveau : revérification contre le passage complet, moins sûre."
  fi
fi
