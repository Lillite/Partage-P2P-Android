#!/usr/bin/env bash
# OUT-8 : une version publiée est installée, utilisée, puis la suivante est posée par-dessus, comme sur
# un vrai téléphone. Rien ne doit se perdre et l'appli ne doit pas planter.
# Lancé par mise-a-jour.yml une fois l'émulateur démarré. $APKS contient nouvelle.apk et anciennes/*.apk.
set -uo pipefail
pkg=fr.lillite.partage
apks=${APKS:?dossier des APK}
nom="Essai de mise a jour"
empreinte=0123456789abcdef0123456789abcdef01234567
sortie=mise-a-jour
mkdir -p "$sortie"
echecs=0

echec() {
  echo "::error::$1"
  echecs=$((echecs + 1))
  adb exec-out screencap -p < /dev/null > "$sortie/echec-$echecs.png" 2>/dev/null || true
}

# `adb install` peut rester bloqué sans fin (vu sur Android 9) : borné, un seul nouvel essai sur blocage.
installer() { # apk, options…
  local apk=$1 code; shift
  for essai in 1 2; do
    timeout -k 10 300 adb install "$@" "$apk" < /dev/null
    code=$?
    [ "$code" -eq 124 ] || [ "$code" -eq 137 ] || return "$code"
    echo "::warning::adb install bloqué plus de 5 min (essai $essai sur 2)."
    adb kill-server; adb start-server; adb wait-for-device
    .github/scripts/attendre-android.sh || return 1
  done
  return "$code"
}

ecran() { adb shell uiautomator dump /sdcard/ecran.xml < /dev/null >/dev/null 2>&1 && adb exec-out cat /sdcard/ecran.xml < /dev/null > "$sortie/ecran.xml"; }

visible() { # texte contenu dans un élément de l'écran
  ecran && python3 -I -c '
import sys, xml.etree.ElementTree as ET
sys.exit(0 if any(sys.argv[1] in (n.get("text") or "") for n in ET.parse(sys.argv[2]).iter("node")) else 1)' "$1" "$sortie/ecran.xml"
}

toucher() { # texte exact, nombre d'essais
  local xy
  for _ in $(seq "${2:-8}"); do
    if ecran; then
      xy=$(python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[2]).iter("node"):
    if sys.argv[1] in (n.get("text"), n.get("content-desc")):
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
        print((a + c) // 2, (b + d) // 2)
        break' "$1" "$sortie/ecran.xml")
      if [ -n "$xy" ]; then
        # shellcheck disable=SC2086
        adb shell input tap $xy < /dev/null
        sleep 2
        return 0
      fi
    fi
    sleep 2
  done
  return 1
}

fiche() { adb shell dumpsys package "$pkg" < /dev/null | tr -d '\r' | grep -m1 -oE "$1=.*" | cut -d= -f2-; }
code_version() { fiche versionCode | cut -d' ' -f1; }
ouvrir() { adb shell am start -W -n "$pkg/.MainActivity" < /dev/null | grep -E '^(Status|TotalTime)'; sleep 8; }

vivante() { # étape
  local ecran_actif plantages
  ecran_actif=$(adb shell dumpsys activity activities < /dev/null | grep ResumedActivity)
  plantages=$(adb logcat -b crash -d)
  [ -n "$(adb shell pidof "$pkg" < /dev/null | tr -d '\r')" ] || { echec "L'appli n'est plus en vie : $1"; adb logcat -b crash -d | tail -80; return 1; }
  if [[ "$ecran_actif" == *RescueActivity* ]]; then
    echec "La page de secours s'affiche : $1"; return 1
  fi
  if [[ "$plantages" == *"$pkg"* ]]; then echec "Plantage enregistré par Android : $1"; tail -80 <<< "$plantages"; return 1; fi
  echo "ok : $1"
}

# Ce que l'appli garde sur le disque : ses fichiers, et l'empreinte de ceux qui ne doivent jamais changer.
releve() { # fichier de sortie
  adb shell "cd /data/data/$pkg/files && find bittorrent ed2k -type f | sort" < /dev/null | tr -d '\r' > "$1"
  adb shell "cd /data/data/$pkg/files && sha256sum ed2k/cryptkey.* 2>/dev/null" < /dev/null | tr -d '\r' > "$1.identite"
}

.github/scripts/attendre-android.sh || exit 1
# Mode avion : aucun essai ne touche aux vrais réseaux P2P.
adb shell cmd connectivity airplane-mode enable < /dev/null >/dev/null 2>&1 || true
adb shell svc wifi disable < /dev/null >/dev/null 2>&1 || true
adb shell svc data disable < /dev/null >/dev/null 2>&1 || true
adb root >/dev/null 2>&1; adb wait-for-device; sleep 5
[ "$(adb shell id -u < /dev/null | tr -d '\r')" = 0 ] || { echo "::error::adb root refusé : les fichiers de l'appli ne peuvent pas être comparés."; exit 1; }

essai() { # ancien APK
  local ancien=$1 titre; titre=$(basename "$ancien" .apk)
  echo "=== $titre, puis la nouvelle version par-dessus ==="
  adb uninstall "$pkg" >/dev/null 2>&1
  adb logcat -b crash -c
  installer "$ancien" || { echec "Installation de $titre impossible"; return; }
  for p in POST_NOTIFICATIONS ACCESS_LOCAL_NETWORK WRITE_EXTERNAL_STORAGE; do
    adb shell pm grant "$pkg" "android.permission.$p" < /dev/null >/dev/null 2>&1 || true
  done
  ouvrir
  toucher Passer || { echec "Assistant de $titre introuvable"; return; }
  adb shell am start -a android.intent.action.VIEW -p "$pkg" -d "'magnet:?xt=urn:btih:$empreinte&dn=${nom// /%20}'" < /dev/null >/dev/null
  sleep 4
  toucher Ajouter || { echec "Ajout du torrent d'essai impossible dans $titre"; return; }
  sleep 40  # les réseaux démarrent et écrivent leur identité
  toucher Torrents 3; visible "$nom" || { echec "Le torrent d'essai n'est pas dans la liste de $titre"; return; }
  vivante "$titre utilisée" || return
  local v1 pose1 v2 pose2
  v1=$(code_version); pose1=$(fiche firstInstallTime)
  releve "$sortie/avant"
  [ -s "$sortie/avant" ] && [ -s "$sortie/avant.identite" ] || { echec "Aucun fichier relevé avant la mise à jour : l'essai ne prouverait rien"; return; }

  # L'appli tourne encore : c'est ainsi qu'Android la met à jour.
  installer "$apks/nouvelle.apk" -r || { echec "La nouvelle version ne s'installe pas par-dessus $titre"; return; }
  v2=$(code_version); pose2=$(fiche firstInstallTime)
  echo "Numéro de version : $v1 puis $v2"
  [ "$v2" -gt "$v1" ] || echec "Le numéro de version n'augmente pas ($v1, $v2)"
  [ "$pose1" = "$pose2" ] || echec "Android a réinstallé l'appli au lieu de la mettre à jour"
  ouvrir
  vivante "premier lancement après la mise à jour" || return
  if visible Bienvenue && visible Passer && ! visible Accueil; then echec "L'assistant du premier lancement revient : les réglages sont perdus"; fi
  toucher Compris 3 || true  # « Quoi de neuf »
  toucher Passer 2 || true   # visite guidée, si elle est nouvelle
  sleep 40
  toucher Torrents 3 || echec "Onglet Torrents introuvable après la mise à jour"
  visible "$nom" || echec "Le torrent d'essai a disparu après la mise à jour"
  releve "$sortie/apres"
  local perdus; perdus=$(grep -E '/(meta\.json|cryptkey\.[a-z]+|known\.met|clients\.met|preferences\.[a-z]+)$|\.resume$' "$sortie/avant" | comm -23 - "$sortie/apres")
  [ -z "$perdus" ] || echec "Fichiers disparus : $(echo "$perdus" | tr '\n' ' ')"
  cmp -s "$sortie/avant.identite" "$sortie/apres.identite" || echec "L'identité eMule a changé pendant la mise à jour"
  # Un second lancement à froid : ce que la nouvelle version a réécrit se relit.
  adb shell am force-stop "$pkg" < /dev/null; ouvrir; sleep 20
  vivante "second lancement après la mise à jour" || return
  toucher Torrents 3; visible "$nom" || echec "Le torrent d'essai a disparu au second lancement"
}

for a in "$apks"/anciennes/*.apk; do essai "$a"; done
adb logcat -d > "$sortie/logcat.txt" 2>/dev/null || true
[ "$echecs" -eq 0 ] && echo "Mise à jour par-dessus : rien de perdu, aucun plantage."
exit $((echecs > 0))
