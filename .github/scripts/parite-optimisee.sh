#!/usr/bin/env bash
# Lancé par parite-optimisee.yml une fois l'émulateur démarré (cahier PF-A3).
# La version optimisée (R8) doit faire tout ce que fait la version de débogage, sans planter :
# lancement, assistant, chaque onglet, démarrage des réseaux, liens magnet et ed2k venus d'une
# autre appli, puis le singe (graines déjà fautives rejouées, puis une graine neuve).
set -uo pipefail
mkdir -p parite
pkg=fr.lillite.partage
status=0

.github/scripts/attendre-android.sh || exit 1
adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || adb shell settings put global airplane_mode_on 1
adb shell svc wifi disable >/dev/null 2>&1 || true
adb shell svc data disable >/dev/null 2>&1 || true
sleep 10
.github/scripts/attendre-android.sh || exit 1
adb logcat -c || true
adb logcat -v threadtime > parite/logcat.txt 2>&1 &
logcat=$!

apk=$(ls app/build/outputs/apk/release/*x86_64*-release.apk | head -1)
echo "Version optimisée installée : $(basename "$apk")"
# `adb install` peut rester bloqué sans fin (vu le 23 déc. sur Android 9 : 68 min sans réponse,
# job coupé par son délai, ce qui ressemblait à un échec de l'appli). Chaque essai est borné à
# 5 min ; un blocage relance le serveur adb et retente une fois, puis échoue avec un message clair.
installer_apk() {
  local essai code
  for essai in 1 2; do
    timeout -k 10 300 adb install -r "$1"
    code=$?
    [ "$code" -eq 0 ] && return 0
    # 124 : délai dépassé ; 137 : adb a ignoré l'arrêt poli et a été tué 10 s plus tard.
    if [ "$code" -eq 124 ] || [ "$code" -eq 137 ]; then
      echo "::warning::adb install bloqué plus de 5 min (essai $essai sur 2) : panne de l'émulateur ou d'adb, pas de l'appli."
      [ "$essai" -eq 2 ] && break
      adb kill-server >/dev/null 2>&1 || true
      adb start-server >/dev/null 2>&1 || true
      adb wait-for-device >/dev/null 2>&1 || true
      .github/scripts/attendre-android.sh || { echo "::error::Android ne répond plus après la relance d'adb."; return 1; }
      # La relance du serveur coupe le relevé logcat lancé plus haut : on le reprend à la suite.
      kill "$logcat" 2>/dev/null || true
      adb logcat -v threadtime >> parite/logcat.txt 2>&1 &
      logcat=$!
    else
      return "$code"
    fi
  done
  echo "::error::adb install bloqué deux fois 5 min : panne de l'émulateur ou d'adb, l'appli n'a pas été lancée."
  return 1
}
installer_apk "$apk" || { echo "::error::Installation de la version optimisée impossible"; exit 1; }
autoriser() {
  for p in android.permission.POST_NOTIFICATIONS android.permission.ACCESS_LOCAL_NETWORK \
           android.permission.WRITE_EXTERNAL_STORAGE; do
    adb shell pm grant "$pkg" "$p" >/dev/null 2>&1 || true
  done
}
autoriser

# Touche l'élément dont le texte est exactement $1 (d'après l'arbre de l'écran), s'il est affiché.
toucher() {
  adb shell uiautomator dump /sdcard/ecran.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/ecran.xml parite/ecran.xml >/dev/null 2>&1 || return 1
  local xy
  xy=$(python3 -I - "$1" parite/ecran.xml <<'PY'
import re, sys
import xml.etree.ElementTree as ET
texte, fichier = sys.argv[1], sys.argv[2]
for n in ET.parse(fichier).getroot().iter("node"):
    if n.get("text") == texte or n.get("content-desc") == texte:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
)
  [ -n "$xy" ] || return 1
  # shellcheck disable=SC2086
  adb shell input tap $xy
  sleep 2
}

vivante() { # étape
  if [ -z "$(adb shell pidof "$pkg" 2>/dev/null | tr -d '\r')" ]; then
    echo "::error::La version optimisée n'est plus en vie après : $1"
    adb logcat -b crash -d | tail -120 || true
    status=1
    return 1
  fi
  echo "ok : $1"
}

# 1. Lancement à froid, mesuré par Android (information).
adb shell am start -W -n "$pkg/.MainActivity" | tee parite/lancement.txt
sleep 5
vivante "lancement" || true
toucher "Passer" || echo "Pas d'assistant affiché."
vivante "assistant" || true

# 2. Chaque onglet de la barre du bas.
for onglet in Accueil Flux Torrents eMule Plus Réglages Recherche; do
  if toucher "$onglet"; then vivante "onglet $onglet" || true
  else echo "::warning::Onglet « $onglet » introuvable à l'écran (voir parite/ecran.xml)."; fi
done

# 3. Les réseaux démarrent à l'ouverture (mode avion : ils démarrent sans pairs) ; on leur laisse 45 s.
sleep 45
vivante "démarrage des réseaux" || true

# 4. Liens venus d'une autre appli : l'appli demande toujours avant de télécharger.
adb shell am start -a android.intent.action.VIEW \
  -d "'magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=essai'" >/dev/null
sleep 4; vivante "lien magnet" || true
toucher "Annuler" || adb shell input keyevent KEYCODE_BACK
adb shell am start -a android.intent.action.VIEW \
  -d "'ed2k://|file|essai.txt|1024|0123456789ABCDEF0123456789ABCDEF|/'" >/dev/null
sleep 4; vivante "lien ed2k" || true
toucher "Annuler" || adb shell input keyevent KEYCODE_BACK

# 5. Rotation : l'écran est recréé (démarrage tiède).
adb shell settings put system accelerometer_rotation 0 >/dev/null 2>&1 || true
adb shell settings put system user_rotation 1 >/dev/null 2>&1 || true
sleep 4; vivante "rotation" || true
adb shell settings put system user_rotation 0 >/dev/null 2>&1 || true
sleep 2

# Plantage enregistré par Android pendant le parcours (même si l'appli a été relancée depuis).
crashs=$(adb logcat -b crash -d 2>/dev/null || true)
if grep -q "$pkg" <<< "$crashs"; then
  echo "::error::Android a enregistré un plantage de la version optimisée pendant le parcours :"
  adb logcat -b crash -d | grep -A60 "$pkg" | head -150
  status=1
fi

# 6. Singe : mêmes graines que tests-emulateur.sh, sur la version optimisée.
singe() { # graine, nombre de gestes
  local graine=$1 gestes=$2 sortie="parite/singe-$1.txt"
  adb shell pm clear "$pkg" >/dev/null 2>&1 || true
  autoriser
  adb logcat -b crash -c >/dev/null 2>&1 || true
  echo "Singe : graine ${graine}, ${gestes} gestes"
  adb shell monkey -p "$pkg" -s "$graine" --throttle 50 --pct-syskeys 0 --pct-appswitch 0 \
    --ignore-security-exceptions -v "$gestes" > "$sortie" 2>&1 || true
  if grep -qiE '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie"; then
    echo "::error::Le singe a fait planter ou geler la version optimisée (graine ${graine}). Détails : artefact, parite/singe-${graine}.txt."
    grep -iA150 -E '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie" | head -200
    adb logcat -b crash -d | tail -150 || true
    status=1
  elif grep -q 'System appears to have crashed' "$sortie"; then
    echo "::warning::Le système de l'émulateur a lâché pendant le singe (pas l'appli) : test partiel."
  else
    tail -3 "$sortie"
  fi
}
while read -r graine gestes _; do
  case "$graine" in ''|'#'*) continue ;; esac
  singe "$graine" "${gestes:-3000}"
done < .github/scripts/graines-singe.txt
singe "$SEED" 3000

sleep 2  # les dernières lignes du journal arrivent avant l'arrêt de sa copie
kill "$logcat" 2>/dev/null || true
wait "$logcat" 2>/dev/null || true
# 7. Erreurs de classe, de méthode, de champ, de sérialisation ou JNI que l'appli a rattrapées sans
# planter (R8 a pu retirer ou renommer ce qu'elle cherche) : relevées dans tout le journal du parcours
# et du singe, processus de l'appli seulement.
python3 -I .github/scripts/erreurs-r8.py parite/logcat.txt .github/parite-erreurs-connues.txt || status=1
exit "$status"
