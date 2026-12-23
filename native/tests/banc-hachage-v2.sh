#!/usr/bin/env bash
# Banc de regression du correctif libtorrent 0012 (ticket #199, docs/CORRECTIFS.md) : compile
# native/tests/hachage-v2.cpp contre les bibliotheques statiques laissees par
# native/build-native.sh linux-x86_64 dans $WORK/bin/linux-x86_64, puis lance plusieurs copies en
# parallele (la charge elargit la fenetre de la course). Echoue si un seul passage finit sur
# « v1 and v2 hashes do not describe the same data », ou si plus d'un passage sur 10 echoue pour
# une autre raison. Mesure locale avec ce banc : 1 incoherence sur 600 passages sans 0012, 0 sur
# 1 200 avec. A ce taux, 1 200 passages reperent une rechute environ 9 fois sur 10.
# Usage : native/tests/banc-hachage-v2.sh [passages par copie] [copies]
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
prop() { sed -n "s/^$1=//p" "$here/versions.properties" | tr -d '\r'; }
WORK=${WORK:-$here/work}
LT=$(prop libtorrent); BOOST=$(prop boost)
B=$WORK/bin/linux-x86_64
OSSL=$WORK/openssl-install-linux-x86_64
PASSAGES=${1:-300}; COPIES=${2:-4}
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
# memes definitions que la compilation de libtorrent (third-party/libtorrent4j/swig/Jamfile)
DEFS="-DBOOST_ALL_NO_LIB -DBOOST_ASIO_ENABLE_CANCELIO -DBOOST_ASIO_HAS_STD_CHRONO -DBOOST_ASIO_NO_DEPRECATED
 -DBOOST_JSON_HEADER_ONLY -DBOOST_MULTI_INDEX_DISABLE_SERIALIZATION -DBOOST_NO_DEPRECATED
 -DBOOST_SYSTEM_NO_DEPRECATED -DBOOST_SYSTEM_USE_UTF8 -DNDEBUG -DTORRENT_ABI_VERSION=100
 -DTORRENT_DISK_LATENCY_STATS=0 -DTORRENT_SSL_PEERS -DTORRENT_USE_I2P=1 -DTORRENT_USE_LIBCRYPTO
 -DTORRENT_USE_OPENSSL -DTORRENT_USE_RTC=1 -D_FILE_OFFSET_BITS=64"
INC="-I$WORK/libtorrent-$LT/include -I$WORK/boost-$BOOST -I$OSSL/include"
# shellcheck disable=SC2086
for f in to_chars from_chars; do
  g++ -std=c++17 -O2 $DEFS -I"$WORK/boost-$BOOST" -c "$WORK/boost-$BOOST/libs/charconv/src/$f.cpp" -o "$T/$f.o"
done
# shellcheck disable=SC2086
g++ -std=c++17 -O2 $DEFS $INC "$here/tests/hachage-v2.cpp" -o "$T/hachage-v2" -flto=auto \
  "$B/libtorrent-rasterbar.a" "$B/libdatachannel.a" "$B/libjuice-openssl.a" "$B/libusrsctp.a" \
  "$B/libtry_signal.a" "$B/signal_error_code.o" "$T/to_chars.o" "$T/from_chars.o" \
  "$OSSL/lib/libssl.a" "$OSSL/lib/libcrypto.a" -lpthread -ldl
pids=()
for i in $(seq 1 "$COPIES"); do
  "$T/hachage-v2" "$PASSAGES" "$T/w$i" $((i * 1000)) > "$T/sortie$i.txt" 2>&1 & pids+=($!)
done
code=0
for p in "${pids[@]}"; do wait "$p" || code=1; done
for i in $(seq 1 "$COPIES"); do
  grep -E "INCOHERENCE" "$T/sortie$i.txt" | head -5 || true
  tail -1 "$T/sortie$i.txt"
done
exit $code
