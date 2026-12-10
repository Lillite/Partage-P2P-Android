#!/usr/bin/env bash
# Lancé par tests-android.yml une fois l'émulateur démarré.
set -uo pipefail
mkdir -p emulateur
pkg=fr.lillite.partage

.github/scripts/attendre-android.sh || exit 1
# Mode avion : les tests ne doivent jamais joindre les vrais réseaux P2P.
adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || adb shell settings put global airplane_mode_on 1
adb shell svc wifi disable >/dev/null 2>&1 || true
adb shell svc data disable >/dev/null 2>&1 || true
sleep 10
.github/scripts/attendre-android.sh || exit 1

# Journal système complet, pour comprendre un échec.
adb logcat -c || true
adb logcat -v threadtime > emulateur/logcat.txt 2>&1 &
logcat=$!

# Pourquoi le système Android de l'émulateur (pas l'appli) est tombé : plantage Java ou natif de
# system_server, chien de garde, manque de mémoire.
diagnostic_systeme() {
  echo "::group::Diagnostic du système de l'émulateur"
  grep -E -A25 'FATAL EXCEPTION IN SYSTEM PROCESS|\*\*\* FATAL EXCEPTION|Fatal signal|WATCHDOG KILLING|Watchdog|lowmemorykiller|system_server.*(died|crash)|Abort message' emulateur/logcat.txt | head -120
  adb logcat -b crash -d 2>/dev/null | tail -80 || true
  echo "::endgroup::"
}

status=0
./gradlew :app:connectedDebugAndroidTest 2>&1 | tee emulateur/tests.txt
status=${PIPESTATUS[0]}
# Le système de l'émulateur a lâché en cours de route (« System has crashed ») : ce n'est pas
# l'appli, mais l'émulateur Android 17 de la CI est fragile. On montre pourquoi, on attend qu'il
# revienne, et on relance les tests une fois.
systeme_tombe() { grep -rqs 'System has crashed' emulateur/tests.txt app/build/outputs/androidTest-results; }
# Gradle peut annoncer un succès alors que le système est tombé en route (tests manquants) :
# on regarde les résultats eux-mêmes, quel que soit le code de sortie.
if systeme_tombe; then
  echo "::warning::Le système de l'émulateur a planté pendant les tests : diagnostic puis seconde tentative."
  diagnostic_systeme
  .github/scripts/attendre-android.sh || exit 1
  rm -rf app/build/outputs/androidTest-results/connected
  ./gradlew :app:connectedDebugAndroidTest 2>&1 | tee emulateur/tests.txt
  status=${PIPESTATUS[0]}
  if systeme_tombe; then
    diagnostic_systeme
    echo "::error::Le système de l'émulateur est retombé pendant la seconde tentative : tests incomplets."
    status=1
  fi
fi
# Si l'appli plante avant le premier test, Gradle peut annoncer un succès sans rien avoir lancé.
# Tests distincts (classe + nom) : un même test peut figurer dans plusieurs rapports XML.
n=$(python3 -c '
import pathlib, sys, xml.etree.ElementTree as ET
vus = set()
for f in pathlib.Path(sys.argv[1]).rglob("TEST-*.xml"):
    try:
        vus |= {(c.get("classname"), c.get("name")) for c in ET.parse(f).getroot().iter("testcase")}
    except ET.ParseError:
        pass
print(len(vus))
' app/build/outputs/androidTest-results/connected 2>/dev/null || echo 0)
# Nombre de tests attendus : les @Test des sources androidTest (l'orchestrateur les lance tous).
attendus=$(grep -rhoE '^\s*@Test\b' app/src/androidTest | wc -l)
echo "Tests exécutés sur l'émulateur : ${n:-0} sur ${attendus}"
if [ "${n:-0}" -gt 0 ] && [ "${n:-0}" -lt "$attendus" ]; then
  echo "::error::Seulement ${n} tests sur ${attendus} ont tourné sur l'émulateur : la série s'est arrêtée en route."
  status=1
fi
if [ "${n:-0}" -eq 0 ]; then
  echo "::error::Aucun test n'a tourné sur l'émulateur (voir logcat.txt)."
  find app/build/outputs/androidTest-results app/build/reports/androidTests -type f 2>/dev/null | head -20
  grep -E "TestRunner|AndroidRuntime|Orchestrator|FATAL|Instrumentation|crash" emulateur/logcat.txt | tail -80
  adb logcat -b crash -d | tail -60 || true
  status=1
fi

.github/scripts/attendre-android.sh || exit 1

# Singe : gestes au hasard (touches, glissements, retour…) dans l'appli seule, en partant d'une
# appli neuve (assistant de premier lancement compris). La graine s'affiche : un plantage se
# rejoue avec la même graine. Les graines qui ont déjà trouvé un plantage (graines-singe.txt)
# sont rejouées à chaque fois, pour vérifier qu'il ne revient pas ; puis une graine nouvelle.
singe() { # graine, nombre de gestes
  local graine=$1 gestes=$2 sortie="emulateur/singe-$1.txt"
  adb shell pm clear "$pkg" >/dev/null 2>&1 || true
  for p in android.permission.POST_NOTIFICATIONS android.permission.ACCESS_LOCAL_NETWORK \
           android.permission.WRITE_EXTERNAL_STORAGE; do
    adb shell pm grant "$pkg" "$p" >/dev/null 2>&1 || true
  done
  adb logcat -b crash -c >/dev/null 2>&1 || true
  echo "Singe : graine ${graine}, ${gestes} gestes"
  adb shell monkey -p "$pkg" -s "$graine" --throttle 50 --pct-syskeys 0 --pct-appswitch 0 \
    --ignore-security-exceptions -v "$gestes" > "$sortie" 2>&1 || true
  if grep -qiE '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie"; then
    echo "::error::Le singe a fait planter ou geler l'appli, ou n'a pas pu la lancer (graine ${graine}). Détails : artefact, fichier singe-${graine}.txt."
    echo "--- Derniers gestes avant le plantage ---"
    grep -iB40 -m1 -E '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie" | grep -E '^:|Sending|Switch|Allowing' | tail -40
    echo "--- Plantage ---"
    grep -iA150 -E '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie" | head -220
    echo "--- Pile complète (journal des plantages d'Android) ---"
    adb logcat -b crash -d | tail -150 || true
    status=1
  elif grep -q 'System appears to have crashed' "$sortie"; then
    # L'émulateur lui-même (pas l'appli) a lâché en cours de route : on le signale sans échouer.
    echo "::warning::Le système de l'émulateur a lâché pendant le singe (pas l'appli) : test partiel."
    tail -3 "$sortie"
    diagnostic_systeme
  else
    tail -3 "$sortie"
  fi
}

./gradlew :app:installDebug || status=$?
while read -r graine gestes _; do
  case "$graine" in ''|'#'*) continue ;; esac
  singe "$graine" "${gestes:-3000}"
done < .github/scripts/graines-singe.txt
singe "$SEED" 3000

kill "$logcat" 2>/dev/null || true
exit "$status"
