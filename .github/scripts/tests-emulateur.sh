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

status=0
./gradlew :app:connectedDebugAndroidTest || status=$?
# Si l'appli plante avant le premier test, Gradle peut annoncer un succès sans rien avoir lancé.
n=$(find app/build/outputs/androidTest-results/connected -name 'TEST-*.xml' -exec grep -ho 'tests="[0-9]*"' {} + 2>/dev/null \
  | grep -o '[0-9]*' | paste -sd+ - | bc 2>/dev/null || echo 0)
echo "Tests exécutés sur l'émulateur : ${n:-0}"
if [ "${n:-0}" -eq 0 ]; then
  echo "::error::Aucun test n'a tourné sur l'émulateur (voir logcat.txt)."
  find app/build/outputs/androidTest-results app/build/reports/androidTests -type f 2>/dev/null | head -20
  grep -E "TestRunner|AndroidRuntime|Orchestrator|FATAL|Instrumentation|crash" emulateur/logcat.txt | tail -80
  adb logcat -b crash -d | tail -60 || true
  status=1
fi

# Le système de l'émulateur (pas l'appli) a-t-il planté pendant les tests ? On montre pourquoi.
if grep -q 'FATAL EXCEPTION IN SYSTEM PROCESS' emulateur/logcat.txt; then
  echo "::warning::Le système Android de l'émulateur a planté pendant les tests (voir ci-dessous)."
  grep -A25 'FATAL EXCEPTION IN SYSTEM PROCESS' emulateur/logcat.txt | head -60
fi
.github/scripts/attendre-android.sh || exit 1

# Singe : 3 000 gestes au hasard (touches, glissements, retour…) dans l'appli seule.
# La graine change à chaque exécution et s'affiche : un plantage se rejoue avec la même graine.
./gradlew :app:installDebug || status=$?
for p in android.permission.POST_NOTIFICATIONS android.permission.ACCESS_LOCAL_NETWORK; do
  adb shell pm grant "$pkg" "$p" >/dev/null 2>&1 || true
done
echo "Singe : graine ${SEED}"
adb shell monkey -p "$pkg" -s "$SEED" --throttle 50 --pct-syskeys 0 --pct-appswitch 0 \
  --ignore-security-exceptions -v 3000 > emulateur/singe.txt 2>&1 || true
if grep -qiE '// (CRASH|NOT RESPONDING)|monkey aborted' emulateur/singe.txt; then
  echo "::error::Le singe a fait planter ou geler l'appli, ou n'a pas pu la lancer (graine ${SEED}). Détails : artefact, fichier singe.txt."
  grep -iA40 -E '// (CRASH|NOT RESPONDING)|monkey aborted' emulateur/singe.txt | head -80
  status=1
elif grep -q 'System appears to have crashed' emulateur/singe.txt; then
  # L'émulateur lui-même (pas l'appli) a lâché en cours de route : on le signale sans échouer.
  echo "::warning::Le système de l'émulateur a lâché pendant le singe (pas l'appli) : test partiel."
  tail -3 emulateur/singe.txt
else
  tail -3 emulateur/singe.txt
fi

kill "$logcat" 2>/dev/null || true
exit "$status"
