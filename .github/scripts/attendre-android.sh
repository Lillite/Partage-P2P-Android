#!/usr/bin/env bash
# Attend qu'Android soit VRAIMENT prêt : l'émulateur annonce parfois la fin du démarrage alors
# que ses services (gestionnaire d'applis, activités) redémarrent encore, et l'installation échoue.
for _ in $(seq 1 150); do
  if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] \
    && adb shell pm path android 2>/dev/null | grep -q '^package:' \
    && adb shell cmd activity get-current-user >/dev/null 2>&1 \
    && adb shell settings get global airplane_mode_on >/dev/null 2>&1; then
    echo "Android prêt."
    exit 0
  fi
  sleep 2
done
echo "::error::L'émulateur n'est jamais devenu prêt."
adb logcat -b crash -d | tail -60 || true
exit 1
