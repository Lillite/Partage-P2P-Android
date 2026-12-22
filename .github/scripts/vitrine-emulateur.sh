#!/usr/bin/env bash
# Lancé par vitrine.yml une fois l'émulateur démarré (cahier SI, lot 2 : SI-54, SI-55).
# Seul VitrineTest tourne : captures clair et sombre de chaque écran, puis le parcours filmé
# (argument vitrineVideo=1). La vidéo est ensuite récupérée dans emulateur/vitrine.mp4.
set -uo pipefail
mkdir -p emulateur
.github/scripts/attendre-android.sh || exit 1
# Mode avion, comme tests-emulateur.sh : rien ne touche aux vrais réseaux P2P.
adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || adb shell settings put global airplane_mode_on 1
adb shell svc wifi disable >/dev/null 2>&1 || true
adb shell svc data disable >/dev/null 2>&1 || true
# Barre d'état de démonstration : heure fixe, batterie pleine, pas de notification (captures propres).
adb shell settings put global sysui_demo_allowed 1 >/dev/null 2>&1 || true
# « enter » d'abord : sans lui, SystemUI ignore les autres commandes de démonstration.
for cmd in "enter" "clock -e hhmm 1200" "battery -e level 100 -e plugged false" "network -e mobile hide -e wifi show -e level 4" "notifications -e visible false"; do
  # shellcheck disable=SC2086 # découpage voulu : sous-commande et ses options
  set -- $cmd
  adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null 2>&1 || true
done
sleep 5
.github/scripts/attendre-android.sh || exit 1
adb logcat -c || true
adb logcat -v threadtime > emulateur/logcat.txt 2>&1 &
logcat=$!
timeout --kill-after=60 25m ./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=fr.lillite.partage.VitrineTest \
  -Pandroid.testInstrumentationRunnerArguments.vitrineVideo=1 2>&1 | tee emulateur/tests.txt
status=${PIPESTATUS[0]}
if adb pull /data/local/tmp/vitrine.mp4 emulateur/vitrine.mp4 >/dev/null 2>&1; then
  echo "Vidéo récupérée : $(stat -c %s emulateur/vitrine.mp4) octets."
else
  echo "::warning::Pas de vidéo sur l'émulateur (screenrecord) : la vitrine sera publiée sans vidéo."
fi
kill "$logcat" 2>/dev/null || true
exit "$status"
