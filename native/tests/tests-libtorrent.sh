#!/usr/bin/env bash
# Tests C++ de libtorrent lies a nos correctifs et aux protections reprises de l'amont (RS-48,
# docs/CORRECTIFS.md) : compile les tests choisis de libtorrent (test/<nom>.cpp, sources deja
# corrigees par native/build-native.sh) avec leur cadre de test, contre les bibliotheques
# statiques laissees par native/build-native.sh linux-x86_64 dans $WORK/bin/linux-x86_64, puis les
# lance. Echoue si un seul test echoue.
#   test_peer_list           : correctifs 0013 a 0016 (liste des pairs, filtres d'IP et de ports)
#   test_dht                 : filtre d'IP applique aux noeuds DHT (amont abc121b1, dans 2.1.3)
#   test_dht_storage         : anti-inondation de la DHT par un meme prefixe IPv6 (amont 6089cdee)
#   test_ip_filter           : le filtre lui-meme
#   test_webtorrent_transfer : filtre d'IP applique aux pairs WebRTC (amont 4e0cd613), en local
#   test_copy_file           : correctif 0027 (copie vers un stockage plein, DG-71)
# Usage : native/tests/tests-libtorrent.sh [test_...]
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
prop() { sed -n "s/^$1=//p" "$here/versions.properties" | tr -d '\r'; }
WORK=${WORK:-$here/work}
LT=$(prop libtorrent); BOOST=$(prop boost)
B=$WORK/bin/linux-x86_64
OSSL=$WORK/openssl-install-linux-x86_64
SRC=$WORK/libtorrent-$LT
TESTS=("$@")
[ ${#TESTS[@]} -gt 0 ] || TESTS=(test_peer_list test_dht test_dht_storage test_ip_filter test_webtorrent_transfer test_copy_file)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
# memes definitions que la compilation de libtorrent (third-party/libtorrent4j/swig/Jamfile)
DEFS="-DBOOST_ALL_NO_LIB -DBOOST_ASIO_ENABLE_CANCELIO -DBOOST_ASIO_HAS_STD_CHRONO -DBOOST_ASIO_NO_DEPRECATED
 -DBOOST_JSON_HEADER_ONLY -DBOOST_MULTI_INDEX_DISABLE_SERIALIZATION -DBOOST_NO_DEPRECATED
 -DBOOST_SYSTEM_NO_DEPRECATED -DBOOST_SYSTEM_USE_UTF8 -DNDEBUG -DTORRENT_ABI_VERSION=100
 -DTORRENT_DISK_LATENCY_STATS=0 -DTORRENT_SSL_PEERS -DTORRENT_USE_I2P=1 -DTORRENT_USE_LIBCRYPTO
 -DTORRENT_USE_OPENSSL -DTORRENT_USE_RTC=1 -D_FILE_OFFSET_BITS=64"
INC="-I$SRC/include -I$SRC/test -I$WORK/boost-$BOOST -I$OSSL/include"
# cadre de test de libtorrent (bibliotheque test_common de test/CMakeLists.txt)
COMMUN="broadcast_socket dht_server main make_torrent peer_server settings setup_transfer swarm_suite test
 test_utils udp_tracker web_seed_suite"
objets=(); pids=()
for f in $COMMUN; do
  # shellcheck disable=SC2086
  g++ -std=c++17 -O1 $DEFS $INC -c "$SRC/test/$f.cpp" -o "$T/$f.o" & pids+=($!); objets+=("$T/$f.o")
done
for f in to_chars from_chars; do
  # shellcheck disable=SC2086
  g++ -std=c++17 -O2 $DEFS -I"$WORK/boost-$BOOST" -c "$WORK/boost-$BOOST/libs/charconv/src/$f.cpp" -o "$T/$f.o" &
  pids+=($!); objets+=("$T/$f.o")
done
for p in "${pids[@]}"; do wait "$p"; done
code=0
for t in "${TESTS[@]}"; do
  # shellcheck disable=SC2086
  g++ -std=c++17 -O1 $DEFS $INC "$SRC/test/$t.cpp" "${objets[@]}" -o "$T/$t" -flto=auto \
    "$B/libtorrent-rasterbar.a" "$B/libdatachannel.a" "$B/libjuice-openssl.a" "$B/libusrsctp.a" \
    "$B/libtry_signal.a" "$B/signal_error_code.o" \
    "$OSSL/lib/libssl.a" "$OSSL/lib/libcrypto.a" -lpthread -ldl
  # chaque test dans son dossier : libtorrent y cree ses fichiers temporaires
  mkdir -p "$T/run-$t"
  # 10 min au plus par test : un test bloque (reseau local, minuterie) ne doit pas tenir le CI
  rc=0
  (cd "$T/run-$t" && timeout 600 "$T/$t" > sortie.txt 2>&1) || rc=$?
  if [ "$rc" -eq 0 ]; then
    echo "$t : $(grep -c 'PASS' "$T/run-$t/sortie.txt" || true) tests passes"
  elif [ "$rc" -eq 124 ]; then
    code=1
    echo "$t : ECHEC, arrete apres 600 s ; fin de la sortie :" >&2
    tail -40 "$T/run-$t/sortie.txt" >&2
  else
    code=1
    echo "$t : ECHEC (code $rc)" >&2
    grep -E "TEST_ERROR|\*\*\*\*\*" "$T/run-$t/sortie.txt" | head -20 >&2 || tail -40 "$T/run-$t/sortie.txt" >&2
  fi
done
exit $code
