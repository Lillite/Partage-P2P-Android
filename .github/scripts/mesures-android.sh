#!/usr/bin/env bash
# Lancé par mesures-sources.yml (job « android », RS-92) une fois l'émulateur démarré : seul le
# banc des torrents actifs tourne, hors ligne (mode avion), puis son tableau est relu dans le
# journal et le résumé du job.
set -uo pipefail
mkdir -p emulateur
.github/scripts/attendre-android.sh || exit 1
adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || adb shell settings put global airplane_mode_on 1
adb shell svc wifi disable >/dev/null 2>&1 || true
adb shell svc data disable >/dev/null 2>&1 || true
sleep 10
.github/scripts/attendre-android.sh || exit 1
adb logcat -c || true
adb logcat -v brief > emulateur/logcat.txt 2>&1 &
logcat=$!
timeout --kill-after=60 80m ./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=fr.lillite.partage.MesuresActifsEmulateurTest \
  -Pandroid.testInstrumentationRunnerArguments.mesures=1 2>&1 | tee emulateur/banc.txt
status=${PIPESTATUS[0]}
kill "$logcat" 2>/dev/null || true
# Les lignes du tableau, écrites par le test sous l'étiquette PartageMesures.
grep -E "PartageMesures" emulateur/logcat.txt | sed -E 's/^.*PartageMesures\( *[0-9]+\): ?//' > emulateur/actifs-android.md || true
if [ -s emulateur/actifs-android.md ]; then
  cat emulateur/actifs-android.md
  [ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat emulateur/actifs-android.md >> "$GITHUB_STEP_SUMMARY"
else
  echo "::error::Le banc RS-92 n'a écrit aucun tableau (voir emulateur/banc.txt et logcat.txt)."
  status=1
fi
exit "$status"
