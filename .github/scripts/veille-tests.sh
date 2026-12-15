#!/usr/bin/env bash
# Lance une commande de tests (Gradle) en surveillant les blocages.
#   .github/scripts/veille-tests.sh <minutes> <commande…>
# Passé <minutes>, puis toutes les 10 minutes tant que la commande tourne, écrit dans le journal
# les piles de chaque processus de test : fils Java (jstack) et fils natifs (gdb : libtorrent,
# i2pd…), avec les noms de fonctions et les lignes du code natif quand les symboles de
# native/out (fichiers .debug) sont là (artefact « symboles-* » du moteur natif).
# Rien n'est sauté ni masqué : la commande garde son propre résultat. Une seule exception, un
# blocage connu et reconnu sans ambiguïté : un fil de test arrêté depuis BLOCAGE_MIN minutes
# dans la fermeture d'une session libtorrent (delete_session, qui attend un fil réseau qui ne
# s'arrête pas). Ses piles sont écrites, l'erreur est annoncée (journal, annotation, résumé),
# puis le processus de test est arrêté : les tests échouent tout de suite, au lieu de figer le
# job jusqu'à son délai sans rien dire. L'état interne est lu à la première attache de gdb (qui
# peut à elle seule débloquer la fermeture : réveil manqué) ; si la fermeture se termine juste
# après, le processus n'est pas arrêté mais l'étape échoue quand même. Une fermeture qui a duré
# une minute ou plus avant de se terminer est signalée de la même façon. Voir docs/ROBOTS.md (« Blocage à la fermeture de libtorrent »).
set -uo pipefail
minutes=${1:?minutes avant le premier relevé}
shift
BLOCAGE_MIN=${BLOCAGE_MIN:-10}
RACINE=$(pwd)
ici=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# Symboles natifs rangés par identifiant de construction : gdb les trouve tout seul.
symboles=$(mktemp -d)
while IFS= read -r dbg; do
  id=$(readelf -n "$dbg" 2>/dev/null | sed -n 's/.*Build ID: \([0-9a-f]*\).*/\1/p' | head -1)
  [ -n "$id" ] || continue
  mkdir -p "$symboles/.build-id/${id:0:2}"
  ln -sf "$dbg" "$symboles/.build-id/${id:0:2}/${id:2}.debug"
done < <(find "$RACINE/native/out" -name '*.debug' -type f 2>/dev/null)

piles_natives() {
  sudo timeout 120 gdb -p "$1" -batch -nx -ex 'set pagination off' \
    -iex "set debug-file-directory $symboles:/usr/lib/debug" -ex 'thread apply all bt 30' 2>/dev/null \
    | grep -vE '^\[New LWP|^\[Thread debugging' | head -1500
}

releve() {
  local pids
  pids=$(pgrep -f 'Gradle Test Executor' || true)
  echo "::group::Tests encore en cours après $(( SECONDS / 60 )) min : piles Java et natives"
  for pid in $pids; do
    echo "===== Processus de test $pid : fils Java ====="
    "${JAVA_HOME:-/usr}/bin/jstack" "$pid" 2>/dev/null | head -600
    echo "===== Processus de test $pid : fils natifs ====="
    piles_natives "$pid"
  done
  echo "::endgroup::"
}

# 0 si un fil « Test worker » du processus est dans delete_session (3 premières lignes de sa
# pile), 1 s'il n'y est pas, 2 si jstack n'a rien rendu de lisible (aucun fil « Test worker » :
# JVM qui ne répond pas, processus terminé) : on ne conclut rien dans ce cas.
dans_fermeture() {
  timeout 30 "${JAVA_HOME:-/usr}/bin/jstack" "$1" 2>/dev/null | awk '
    /^"Test worker/ { fil = 1; vu = 1; n = 0; next }
    /^"/ { fil = 0 }
    fil && /^\tat / { n++; if (n <= 3 && /libtorrent_jni\.delete_session/) trouve = 1 }
    END { exit trouve ? 0 : (vu ? 1 : 2) }'
}

# État interne des sessions libtorrent (sockets uTP bloquées, pairs morts-vivants, requêtes de
# tracker, sockets UDP en attente d'écriture), lu en lecture seule par gdb : ce qui empêche la
# fin de l'arrêt (ticket #112).
etat_libtorrent() {
  sudo timeout 120 gdb -p "$1" -batch -nx -iex "set debug-file-directory $symboles:/usr/lib/debug" \
    -ex 'set pagination off' -ex "source $ici/etat-libtorrent.py" 2>&1 \
    | sed -n '/^Sessions libtorrent/,$p' | head -800
}

blocage() {
  local pid=$1
  # L'état interne est lu EN PREMIER, à la première attache de gdb : attacher un débogueur
  # interrompt les appels système en cours (epoll_wait rend EINTR) et a déjà suffi une fois à
  # débloquer la fermeture (15 déc., PR 113). Lu après, l'état n'était plus celui du blocage.
  echo "::group::Blocage à la fermeture de libtorrent (processus $pid) : état interne des sessions"
  etat_libtorrent "$pid"
  echo "::endgroup::"
  echo "::group::Blocage à la fermeture de libtorrent (processus $pid) : piles Java et natives"
  timeout 60 "${JAVA_HOME:-/usr}/bin/jstack" "$pid" 2>/dev/null | head -600
  piles_natives "$pid"
  echo "::endgroup::"
  local msg="Un test est bloqué depuis ${BLOCAGE_MIN} min dans la fermeture d'une session libtorrent (delete_session). Blocage connu, cause recherchée dans le ticket #112 (voir docs/ROBOTS.md). État interne, piles Java et natives ci-dessus."
  # Témoin : l'étape échoue même si Gradle ignore les échecs de tests (couverture : ignoreFailures).
  : > "$symboles/blocage"
  sleep 20
  local etat=0
  dans_fermeture "$pid" || etat=$?
  if [ "$etat" -ne 1 ]; then
    # toujours bloqué, ou jstack muet : on ne présume pas d'un déblocage
    msg="$msg Le processus de test est arrêté pour que l'échec soit visible tout de suite."
    kill -9 "$pid" 2>/dev/null || true
  else
    # Sorti de delete_session juste après les relevés : le fil réseau attendait sans fin un
    # réveil qui n'est venu que de l'interruption par le débogueur (réveil manqué). Les tests
    # continuent, pour garder leurs résultats, mais l'étape échoue quand même : sans le
    # débogueur, le blocage durait jusqu'au délai du job.
    msg="$msg La fermeture s'est terminée juste après l'attache de gdb : le fil réseau n'attendait plus qu'un réveil (réveil manqué, débloqué par l'interruption du débogueur). Les tests continuent, l'étape échouera quand même."
  fi
  echo "::error title=Blocage à la fermeture de libtorrent::$msg"
  [ -n "${GITHUB_STEP_SUMMARY:-}" ] && echo "**Blocage à la fermeture de libtorrent** : $msg" >> "$GITHUB_STEP_SUMMARY"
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

# Chaque minute : nombre de minutes d'affilée passées dans delete_session, par processus.
(
  declare -A minutes_bloque
  while true; do
    sleep 60
    for pid in $(pgrep -f 'Gradle Test Executor' || true); do
      etat=0
      dans_fermeture "$pid" || etat=$?
      if [ "$etat" -eq 2 ]; then
        continue  # jstack muet : ni compté ni remis à zéro
      elif [ "$etat" -eq 0 ]; then
        minutes_bloque[$pid]=$(( ${minutes_bloque[$pid]:-0} + 1 ))
        if [ "${minutes_bloque[$pid]}" -ge "$BLOCAGE_MIN" ]; then
          blocage "$pid"
          unset "minutes_bloque[$pid]"
        fi
      else
        # Vu au moins deux relevés de suite dans delete_session, puis sorti : fermeture d'une
        # minute ou plus (normale : moins d'une seconde). Signalée, jamais tue : un relevé
        # périodique (gdb) peut l'avoir débloquée, comme le 15 déc. (ticket #112).
        if [ "${minutes_bloque[$pid]:-0}" -ge 2 ]; then
          lente="Une fermeture de session libtorrent (delete_session) a duré environ ${minutes_bloque[$pid]} min avant de se terminer (normale : moins d'une seconde). Ticket #112 (voir docs/ROBOTS.md)."
          echo "::error title=Fermeture de libtorrent anormalement lente::$lente"
          [ -n "${GITHUB_STEP_SUMMARY:-}" ] && echo "**Fermeture de libtorrent anormalement lente** : $lente" >> "$GITHUB_STEP_SUMMARY"
          : > "$symboles/blocage"
        fi
        unset "minutes_bloque[$pid]"
      fi
    done
  done
) &
garde=$!

status=0
"$@" || status=$?
kill "$veille" "$garde" 2>/dev/null || true
if [ -e "$symboles/blocage" ] && [ "$status" -eq 0 ]; then
  echo "::error title=Blocage à la fermeture de libtorrent::La commande de tests a rendu 0 alors qu'un blocage ou une fermeture anormalement lente de libtorrent a été relevé (voir les erreurs ci-dessus) : l'étape échoue quand même."
  status=1
fi
rm -rf "$symboles"
exit "$status"
