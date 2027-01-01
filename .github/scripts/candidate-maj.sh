# shellcheck shell=bash disable=SC2154  # chargé par candidate-emulateur.sh, qui fournit les fonctions et les variables
# VE-6 : la mise à jour intégrée, d'une version de test vers la candidate : réseau coupé en plein téléchargement,
# stockage insuffisant, puis réussite. VE-5 : les deux extensions, installées depuis l'appli mise à jour.
installee() { adb shell dumpsys package "$1" < /dev/null | tr -d '\r' | grep -m1 versionName= | cut -d= -f2; }
descendre_et_toucher() { # texte : descend dans la page jusqu'à le trouver
  for _ in $(seq 8); do toucher "$1" 1 && return 0; adb shell input swipe 360 1100 360 600 400 < /dev/null; sleep 1; done
  return 1
}
accepter() { # la question d'Android avant d'installer
  toucher_motif '^(INSTALLER|Installer|METTRE À JOUR|Mettre à jour|INSTALL|Install|UPDATE|Update)$' "${1:-10}"
}
bouton_maj() { # sous les nouveautés, longues : il faut descendre
  for _ in $(seq 12); do
    toucher_motif '^(Réessayer|Télécharger et installer|Télécharger)$' 1 && return 0
    adb shell input swipe 300 1050 300 350 300 < /dev/null; sleep 1
  done
  return 1
}
relancer_maj() {
  bouton_maj && return 0
  for _ in $(seq 12); do adb shell input swipe 300 350 300 1100 100 < /dev/null; done
  descendre_et_toucher "Chercher les mises à jour" || return 1
  sleep 8; bouton_maj
}

page_maj() {
  adb shell am start -n "$pkg/.MainActivity" --ez mise-a-jour true < /dev/null >/dev/null; sleep 4
  for t in "C'est noté" Compris; do toucher "$t" 1; done
}
# GitHub sert 60 demandes anonymes par heure et par adresse, et les machines de GitHub partagent les leurs : l'appli, qui
# demande sans compte, y reçoit souvent un refus. On attend que le compteur ait de la place (le lire ne compte pas).
attendre_github() {
  local reste fin
  for _ in $(seq 14); do
    read -r reste fin <<< "$(curl -s -m 20 https://api.github.com/rate_limit | python3 -I -c 'import json, sys; c = json.load(sys.stdin)["resources"]["core"]; print(c["remaining"], c["reset"])' 2>/dev/null)"
    [ "${reste:-0}" -ge 6 ] && return 0
    fin=$((${fin:-0} - $(date +%s) + 3)); [ "$fin" -lt 20 ] && fin=20; [ "$fin" -gt 300 ] && fin=300
    echo "GitHub : plus de demande anonyme pour cette adresse, attente de $fin s"; sleep "$fin"
  done
}
proposee() { # la candidate, proposée par la page des mises à jour
  for _ in $(seq 6); do
    attendre_github; relancer_maj && return 0
    [[ "$(textes)" == *"HTTP 403"* ]] || sleep 10
  done
  return 1
}
attendre_texte() { # expression, secondes
  for _ in $(seq $(($2 / 4))); do [[ "$(textes)" =~ $1 ]] && return 0; sleep 3; done
  return 1
}

maj() {
  local avant nom=${ETIQUETTE:?étiquette de la candidate} nouvelle
  nouvelle=${nom#v}; nouvelle=${nouvelle/-build.0/+build.}
  local candidate=$apk; apk=${ANCIEN:?APK de la version de test}
  installer || return; apk=$candidate
  accorder; adb shell appops set "$pkg" REQUEST_INSTALL_PACKAGES allow < /dev/null
  ouvrir; toucher Passer || { echec "Assistant introuvable"; return; }
  avant=$(installee "$pkg"); echo "Version de départ : $avant, candidate : $nouvelle"
  page_maj
  adb emu network speed 6000:6000 >/dev/null  # environ deux minutes de téléchargement : le temps de le couper
  proposee || { echec "La candidate n'est pas proposée à la version de test"; return; }
  attendre_texte "Téléchargement de" 30 || { echec "Le téléchargement ne démarre pas"; return; }
  sleep 3; echo "Coupure : $(textes | cut -c1-200)"; reseau disable
  attendre_texte "Réessayer|impossible|Échec|échoué|abort|connect|Unable|timeout|reset" 180 || echec "Réseau coupé : aucun message"
  echo "Réseau coupé, l'appli dit : $(textes | cut -c1-500)"
  [ "$(installee "$pkg")" = "$avant" ] || echec "La version installée a changé après la coupure"
  vivante "mise à jour coupée en plein téléchargement"

  reseau enable; sleep 15
  local libre; libre=$(adb shell df -k /data < /dev/null | tail -1 | awk '{print $4}')
  adb shell "fallocate -l $((libre - 30000))K /data/local/tmp/plein" < /dev/null
  echo "Espace libre : $(adb shell df -k /data < /dev/null | tail -1 | awk '{print $4}') Ko"
  adb emu network speed full >/dev/null
  relancer_maj || echec "Impossible de réessayer la mise à jour"
  sleep 5; attendre_texte "Réessayer|impossible|Échec|pas assez|ENOSPC" 180 || echec "Stockage insuffisant : aucun message"
  echo "Stockage plein, l'appli dit : $(textes | cut -c1-500)"
  adb shell rm -f /data/local/tmp/plein < /dev/null
  [ "$(installee "$pkg")" = "$avant" ] || echec "La version installée a changé avec un stockage plein"
  vivante "mise à jour sans assez de place"

  relancer_maj || echec "Impossible de réessayer après avoir libéré la place"
  attendre_texte "téléchargée et vérifiée" 180 || echec "La candidate ne se télécharge pas après les deux pannes"
  descendre_et_toucher Installer || echec "Bouton Installer introuvable"
  for _ in $(seq 30); do [ "$(installee "$pkg")" = "$nouvelle" ] && break; accepter 1; sleep 3; done
  [ "$(installee "$pkg")" = "$nouvelle" ] || { echec "La mise à jour n'aboutit pas : $(installee "$pkg")"; return; }
  sleep 10; ouvrir; vivante "mise à jour vers la candidate par l'appli elle-même"

  # « Fichiers terminés » puis « Extensions de recherche qBittorrent », par « Rechercher partout ».
  adb shell 'for i in $(ime list -s); do ime disable $i; done' < /dev/null >/dev/null 2>&1
  local mots page bouton paquet
  while IFS='|' read -r mots page bouton paquet; do
    attendre_github
    for t in "Plus tard" Compris Fermer; do toucher "$t" 1; done
    adb shell am start -n "$pkg/.MainActivity" --ez rechercher-partout true < /dev/null >/dev/null; sleep 3
    ecrire "$mots"; sleep 3
    toucher "$page" || { echec "Page « $page » introuvable"; continue; }
    descendre_et_toucher "$bouton" || { echec "Bouton « $bouton » introuvable"; continue; }
    for _ in $(seq 30); do [ -n "$(installee "$paquet")" ] && break; accepter 1; sleep 3; done
    [ "$(installee "$paquet")" = "$nouvelle" ] && echo "ok : $paquet $nouvelle" || echec "$paquet : version « $(installee "$paquet") » au lieu de $nouvelle"
  done <<'L'
Fichiers%stermines|Fichiers terminés|Installer l'extension RAR|fr.lillite.partage.rar
Extensions%sde%srecherche%sqBittorrent|Extensions de recherche qBittorrent|Installer l'extension Python|fr.lillite.partage.python
L
  vivante "extensions installées"
}
