#!/usr/bin/env bash
# Attend qu'Android soit VRAIMENT prêt : l'émulateur annonce parfois la fin du démarrage alors
# que ses services (gestionnaire d'applis, activités) redémarrent encore, et l'installation échoue.
#
# Puis met le téléphone de l'émulateur en français (CF-62, LG-2) : « Automatique » suit la langue du
# téléphone dès qu'elle est traduite, et les tests, parcours et captures lisent les textes français.
# Une fois par émulateur : la langue est gardée (persist.sys.locale), seul le système Android
# redémarre, pas l'émulateur. Si le passage échoue, l'étape échoue en le disant : un test lancé en
# anglais par erreur ne doit jamais passer pour un vrai défaut de l'appli.
pret() {
  for _ in $(seq 1 150); do
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] \
      && adb shell pm path android 2>/dev/null | grep -q '^package:' \
      && adb shell cmd activity get-current-user >/dev/null 2>&1 \
      && adb shell settings get global airplane_mode_on >/dev/null 2>&1; then
      return 0
    fi
    sleep 2
  done
  echo "::error::L'émulateur n'est jamais devenu prêt."
  adb logcat -b crash -d | tail -60 || true
  exit 1
}

# « config: mcc310-mnc260-fr-rFR-… », ou « config: fr-rFR-… » tant que la carte SIM n'est pas relue
en_francais() { adb shell am get-config 2>/dev/null | grep -qE '(^|[ -])fr-rFR(-|$)'; }

pret
if ! en_francais; then
  adb root >/dev/null 2>&1 || true
  adb wait-for-device
  if [ "$(adb shell id -u 2>/dev/null | tr -d '\r')" != 0 ]; then
    echo "::error::adb root refusé par l'image de l'émulateur : impossible de mettre le téléphone en français."
    exit 1
  fi
  # pas d'écran verrouillé au retour du système (le lanceur de l'émulateur ne le déverrouille qu'au démarrage)
  adb shell locksettings set-disabled true >/dev/null 2>&1 || true
  avant=$(adb shell pidof system_server 2>/dev/null | tr -d '\r')
  adb shell setprop persist.sys.locale fr-FR
  adb shell setprop ctl.restart zygote
  # sys.boot_completed reste à 1 pendant le redémarrage : on attend un system_server neuf (120 s au plus)
  for _ in $(seq 1 60); do
    sleep 2
    apres=$(adb shell pidof system_server 2>/dev/null | tr -d '\r')
    [ -n "$apres" ] && [ "$apres" != "$avant" ] && break
  done
  if [ -z "$apres" ] || [ "$apres" = "$avant" ]; then
    echo "::error::Le système Android n'a pas redémarré après le passage en français."
    exit 1
  fi
  # les tests gardent les droits habituels d'adb (pas root)
  adb unroot >/dev/null 2>&1 || true
  adb wait-for-device
  pret
  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
  adb shell input keyevent 82 >/dev/null 2>&1 || true
  sleep 5
  if ! en_francais; then
    echo "::error::Le téléphone de l'émulateur n'est pas passé en français (persist.sys.locale = $(adb shell getprop persist.sys.locale | tr -d '\r'))."
    adb shell am get-config 2>/dev/null | head -3 || true
    exit 1
  fi
fi
echo "Android prêt, en français."
exit 0
