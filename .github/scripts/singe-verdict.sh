#!/usr/bin/env bash
# Verdict d'une passe du singe (sortie de « adb shell monkey -v ») pour tests-emulateur.sh.
# Usage : singe-verdict.sh <sortie du singe> <paquet de l'appli>
# Écrit une ligne :
#   appli          : l'appli a planté ou gelé, ou le singe s'est arrêté sans dire pourquoi
#   autre <proc>   : un AUTRE processus (ex. com.android.systemui:screenshot) a planté ou gelé :
#                    le singe s'arrête aussi, mais ce n'est pas un défaut de l'appli
#   systeme        : l'émulateur lui-même a lâché (« System appears to have crashed »)
#   ok             : passe complète sans incident
# Dans le doute (processus illisible), le verdict est « appli » : on ne cache jamais un défaut.
set -u
sortie=$1 pkg=$2
ligne=$(grep -m1 -iE '// (CRASH|NOT RESPONDING)' "$sortie" || true)
if [ -n "$ligne" ]; then
  proc=$(printf '%s\n' "$ligne" | sed -nE 's#.*// (CRASH|NOT RESPONDING): ([^ ]+).*#\2#Ip')
  case "$proc" in
    "") echo appli ;;
    "$pkg" | "$pkg":*) echo appli ;;
    *) echo "autre $proc" ;;
  esac
elif grep -qi 'monkey aborted' "$sortie"; then
  echo appli
elif grep -q 'System appears to have crashed' "$sortie"; then
  echo systeme
else
  echo ok
fi
