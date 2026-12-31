#!/usr/bin/env bash
# PN-20, PN-21 sur un vrai Android : l'appli est plantée trois fois de suite (am crash). Après le premier
# plantage et le deuxième, elle s'ouvre normalement ; après le troisième, la page de secours s'affiche à sa
# place et aucun service ne tourne ; « Redémarrer sans les réseaux » ramène l'appli.
# Appelé par tests-emulateur.sh, appli de débogage installée.
set -uo pipefail
pkg=fr.lillite.partage
sortie=${1:-emulateur}
mkdir -p "$sortie"

au_premier_plan() { adb shell dumpsys activity activities < /dev/null 2>/dev/null | grep -E 'ResumedActivity' | head -3; }

ouvrir() { adb shell am start -n "$pkg/.MainActivity" < /dev/null >/dev/null 2>&1; }

# activité attendue, étape : l'écran est redemandé une fois à mi-chemin (un message d'Android peut le couvrir)
attendre() {
  for i in $(seq 30); do
    au_premier_plan | grep -q "$1" && return 0
    [ "$i" = 15 ] && ouvrir
    sleep 2
  done
  echo "::error::Démarrage de secours : $1 absent ($2). Au premier plan : $(au_premier_plan)"
  adb exec-out screencap -p > "$sortie/secours-echec.png" 2>/dev/null || true
  return 1
}

toucher() { # texte d'un bouton
  local point
  for _ in $(seq 10); do
    adb shell uiautomator dump /sdcard/secours.xml < /dev/null >/dev/null 2>&1
    point=$(adb exec-out cat /sdcard/secours.xml < /dev/null 2>/dev/null | python3 -I -c '
import re, sys
m = re.search(r"text=\"" + re.escape(sys.argv[1]) + r"\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", sys.stdin.read())
if m:
    a, b, c, d = map(int, m.groups())
    print((a + c) // 2, (b + d) // 2)
' "$1")
    if [ -n "$point" ]; then
      # shellcheck disable=SC2086
      adb shell input tap $point < /dev/null
      return 0
    fi
    sleep 2
  done
  echo "::error::Démarrage de secours : bouton « $1 » introuvable."
  return 1
}

adb shell settings put global hide_error_dialogs 1 < /dev/null >/dev/null 2>&1 || true
adb shell pm clear "$pkg" < /dev/null >/dev/null 2>&1
for p in android.permission.POST_NOTIFICATIONS android.permission.ACCESS_LOCAL_NETWORK android.permission.WRITE_EXTERNAL_STORAGE; do
  adb shell pm grant "$pkg" "$p" < /dev/null >/dev/null 2>&1 || true
done

for n in 1 2 3; do
  ouvrir
  attendre "$pkg/.MainActivity" "avant le plantage $n" || exit 1
  sleep 5
  adb shell am crash "$pkg" < /dev/null
  sleep 5
done
ouvrir
attendre "$pkg/.RescueActivity" "après le troisième plantage" || exit 1
sleep 3
adb exec-out screencap -p > "$sortie/secours.png" 2>/dev/null || true
if adb shell dumpsys activity services "$pkg" < /dev/null 2>/dev/null | grep -q 'ServiceRecord.*TransferService'; then
  echo "::error::Démarrage de secours : le service des transferts tourne."
  exit 1
fi
toucher "Redémarrer sans les réseaux" || toucher "Restart without the networks" || exit 1
attendre "$pkg/.MainActivity" "après « Redémarrer sans les réseaux »" || exit 1
echo "Démarrage de secours : trois plantages, page de secours, retour dans l'appli."
