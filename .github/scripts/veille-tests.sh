#!/usr/bin/env bash
# Lance une commande de tests (Gradle) en surveillant les blocages.
#   .github/scripts/veille-tests.sh <minutes> <commande…>
# Passé <minutes>, puis toutes les 10 minutes tant que la commande tourne, écrit dans le journal
# les piles de chaque processus de test : fils Java (jstack) et fils natifs (gdb : libtorrent,
# i2pd…). Rien n'est arrêté ni sauté : la commande garde son propre résultat ; seul le délai du
# job l'interrompt. Sert à comprendre un test figé au lieu d'attendre en silence.
set -uo pipefail
minutes=${1:?minutes avant le premier relevé}
shift

releve() {
  local pids
  pids=$(pgrep -f 'Gradle Test Executor' || true)
  echo "::group::Tests encore en cours après $(( SECONDS / 60 )) min : piles Java et natives"
  for pid in $pids; do
    echo "===== Processus de test $pid : fils Java ====="
    "${JAVA_HOME:-/usr}/bin/jstack" "$pid" 2>/dev/null | head -600
    echo "===== Processus de test $pid : fils natifs ====="
    sudo gdb -p "$pid" -batch -nx -ex 'set pagination off' -ex 'thread apply all bt 30' 2>/dev/null \
      | grep -vE '^\[New LWP|^\[Thread debugging' | head -1500
  done
  echo "::endgroup::"
}

command -v gdb >/dev/null || sudo apt-get install -y -qq --no-install-recommends gdb >/dev/null 2>&1 || true

(
  sleep $(( minutes * 60 ))
  while true; do
    releve
    sleep 600
  done
) &
veille=$!

status=0
"$@" || status=$?
kill "$veille" 2>/dev/null || true
exit "$status"
