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

en_francais() { adb shell am get-config 2>/dev/null | grep -q -- '-fr-rFR'; }

pret
if ! en_francais; then
  adb root >/dev/null 2>&1 || true
  adb wait-for-device
  adb shell setprop persist.sys.locale fr-FR
  adb shell setprop ctl.restart zygote
  # le système redémarre : sys.boot_completed reste à 1, d'où l'attente avant de revérifier
  sleep 15
  # les tests gardent les droits habituels d'adb (pas root)
  adb unroot >/dev/null 2>&1 || true
  adb wait-for-device
  pret
  if ! en_francais; then
    echo "::error::Le téléphone de l'émulateur n'est pas passé en français (persist.sys.locale = $(adb shell getprop persist.sys.locale | tr -d '\r'))."
    adb shell am get-config 2>/dev/null | head -3 || true
    exit 1
  fi
fi
echo "Android prêt, en français."
exit 0
