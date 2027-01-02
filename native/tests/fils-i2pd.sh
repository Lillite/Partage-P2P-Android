#!/usr/bin/env bash
# Datagrammes SAM du routeur I2P intégré (correctif i2pd 0003, docs/CORRECTIFS.md) : compile i2pd
# (sources déjà corrigées par native/build-native.sh) et fils-i2pd.cpp avec ThreadSanitizer, puis
# lance le programme plusieurs fois. Échoue si un envoi de datagramme se fait hors du fil de sa
# destination, ou si l'arrêt du routeur échoue pendant que des datagrammes arrivent encore ou que les
# clients du pont SAM ferment leurs connexions (correctif i2pd 0004). Aucun réseau.
# Usage : native/tests/fils-i2pd.sh [passages]
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
prop() { sed -n "s/^$1=//p" "$here/versions.properties" | tr -d '\r'; }
WORK=${WORK:-$here/work}
SRC=${I2PD_SRC:-$WORK/i2pd-$(prop i2pd)}
OSSL=$WORK/openssl-install-linux-x86_64
BOOST_LIBS=$WORK/boost-libs-linux-x86_64/lib
passages=${1:-5}
T=$(mktemp -d)
trap 'rm -rf "${T:?}"' EXIT
# mêmes définitions que native/i2pd/CMakeLists.txt
FLAGS=(-std=c++20 -O1 -g -fsanitize=thread -fno-strict-aliasing -Wno-deprecated-declarations -Wno-tsan
  -D_DEFAULT_SOURCE -D_GNU_SOURCE -DNO_TORRENTS -DBOOST_SP_USE_STD_ATOMIC -DOPENSSL_SUPPRESS_DEPRECATED -DBOOST_ALL_NO_LIB
  "-I$SRC/libi2pd" "-I$SRC/libi2pd_client" "-I$SRC/i18n" "-I$SRC/daemon" "-I$WORK/boost-$(prop boost)" "-I$OSSL/include")
sources=("$SRC"/libi2pd/*.cpp "$SRC"/libi2pd_client/*.cpp "$SRC"/i18n/*.cpp "$here/tests/fils-i2pd.cpp")
for f in Daemon HTTPServer I2PControl I2PControlHandlers UPnP UnixDaemon; do sources+=("$SRC/daemon/$f.cpp"); done
pids=()
for i in "${!sources[@]}"; do
  while [ "$(jobs -rp | wc -l)" -ge "$(nproc)" ]; do wait -n; done
  g++ "${FLAGS[@]}" -c "${sources[$i]}" -o "$T/$i.o" & pids+=($!)
done
for p in "${pids[@]}"; do wait "$p"; done
g++ -fsanitize=thread "$T"/*.o -o "$T/fils" "$BOOST_LIBS"/libboost_{program_options,filesystem,atomic}.a \
  "$OSSL/lib/libssl.a" "$OSSL/lib/libcrypto.a" -lz -lpthread -ldl
for n in $(seq "$passages"); do
  d=$T/donnees-$n; mkdir "$d"
  # d'autres signalements viennent d'i2pd lui-même : seuls ceux des datagrammes comptent ici
  code=0
  TSAN_OPTIONS="exitcode=0 log_path=$T/rapport-$n" timeout -s ABRT -k 10 120 "$T/fils" "$d" > "$T/sortie-$n" 2>&1 || code=$?
  cat "$T/rapport-$n".* > "$T/rapport" 2>/dev/null || : > "$T/rapport"
  # un plantage ne change pas le code de sortie (exitcode=0) : le programme doit être allé au bout
  if [ "$code" != 0 ] || ! grep -q '^datagrammes : 2000$' "$T/sortie-$n"; then
    echo "Passage $n : arrêté avant la fin (code $code)" >&2
    { cat "$T/sortie-$n"; grep -A40 'SEGV\|heap-use-after-free' "$T/rapport" || true; } | head -150 >&2
    exit 1
  fi
  if grep -qE 'i2p::datagram::Datagram(Session|Destination)::|SAMSession::SendDatagram' "$T/rapport"; then
    echo "Passage $n : datagrammes envoyés hors du fil de leur destination" >&2
    grep -m1 -B5 -A40 -E 'i2p::datagram::Datagram(Session|Destination)::|SAMSession::SendDatagram' "$T/rapport" >&2
    exit 1
  fi
  # les deux dans le même signalement : Terminate seul touche aussi des courses connues d'i2pd, sans arrêt
  awk -v RS='==================' '/SAMSocket::Terminate/ && /SAMBridge::Stop/' "$T/rapport" > "$T/arret"
  if [ -s "$T/arret" ]; then
    echo "Passage $n : connexion du pont SAM fermée par deux fils à la fois" >&2
    head -60 "$T/arret" >&2
    exit 1
  fi
done
echo "Datagrammes SAM : $passages passages sans faute"
