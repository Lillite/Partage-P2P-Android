#!/usr/bin/env bash
# Lancé par performances.yml une fois l'émulateur démarré.
set -euo pipefail
.github/scripts/attendre-android.sh
adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || true
sleep 10
.github/scripts/attendre-android.sh
mkdir -p mesures

# 1. Profil de démarrage, rangé dans app/src/release/generated/baselineProfiles/.
# Un parcours en échec est nommé, comme les mesures ci-dessous.
./gradlew :app:generateBaselineProfile || {
  python3 .github/scripts/resume-tests.py baselineprofile/build/outputs/androidTest-results || true
  exit 1
}
f=app/src/release/generated/baselineProfiles/baseline-prof.txt
if [ ! -f "$f" ]; then
  echo "::error::Le profil de démarrage n'a pas été produit (voir le journal ci-dessus)."
  exit 1
else
  echo "Profil de démarrage : $(wc -l < "$f") règles."
  if ! git diff --quiet -- app/src/release/generated 2>/dev/null || [ -n "$(git status --porcelain -- app/src/release/generated)" ]; then
    echo "::notice::Le profil de démarrage a changé : le nouveau est dans l'artefact « performances » (app/src/release/generated/baselineProfiles)."
  fi
fi

# 2. Mesures, sur la version optimisée qui contient ce profil.
# Une mesure en échec est nommée dans la PR (annotation et résumé), avec son message.
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark || {
  python3 .github/scripts/resume-tests.py baselineprofile/build/outputs/androidTest-results || true
  exit 1
}
find baselineprofile/build/outputs -name '*benchmarkData.json' -exec cp {} mesures/ \;
ls -la mesures

# 3. PF-H9 : la version de référence (main avant ce changement), mesurée juste après sur le même
# émulateur. C'est elle que comparer-mesures.py prend pour référence quand elle a pu être mesurée.
# Sur une PR ou dans la file de fusion (PARTAGE_REFERENCE_PARTIELLE=oui), seulement les tests que la
# comparaison avec les exécutions passées de main dit dégradés : sans écart, rien de plus à mesurer.
# Sans historique de main (cache expiré) ou si la comparaison échoue, toutes les mesures, comme sur main.
if [ "${PARTAGE_REFERENCE_PARTIELLE:-}" = oui ] && [ -n "${PARTAGE_REFERENCE:-}" ] \
  && [ -n "$(find mesures-main -name '*.json' 2>/dev/null | head -1)" ] \
  && python3 .github/scripts/comparer-mesures.py --a-reverifier mesures mesures-main > a-reverifier.txt; then
  .github/scripts/mesurer-reference.sh "$PARTAGE_REFERENCE" a-reverifier.txt
else
  rm -f a-reverifier.txt
  .github/scripts/mesurer-reference.sh "${PARTAGE_REFERENCE:-}"
fi
