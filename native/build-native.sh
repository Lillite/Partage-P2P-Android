#!/usr/bin/env bash
# Builds libtorrent4j.so (libtorrent + its Java bindings) for one target:
#   android-arm64 | android-arm | android-x86_64 | linux-x86_64
# Versions come from native/versions.properties. Sources are downloaded into $WORK
# (default: native/work), the library ends in native/out/<target>/libtorrent4j.so.
# Used by .github/workflows/moteur-natif.yml; also runs on a Linux machine with git, curl, perl,
# make and a C++ compiler (the Android NDK is downloaded).
set -euo pipefail
target=${1:?cible : android-arm64, android-arm, android-x86_64 ou linux-x86_64}
here=$(cd "$(dirname "$0")" && pwd)
repo=$(dirname "$here")
prop() { sed -n "s/^$1=//p" "$here/versions.properties" | tr -d '\r'; }
LT=$(prop libtorrent); BOOST=$(prop boost); OSSL=$(prop openssl); NDK=$(prop ndk)
WORK=${WORK:-$here/work}
OUT=$here/out/$target
JOBS=${JOBS:-$(nproc)}
mkdir -p "$WORK" "$OUT"
cd "$WORK"

fetch() { # url file
  [ -f "$2" ] || curl -fsSL --retry 5 --retry-delay 5 -o "$2.part" "$1" && { [ -f "$2" ] || mv "$2.part" "$2"; }
}

# libtorrent (with libdatachannel for WebTorrent, and try_signal)
if [ ! -d "libtorrent-$LT" ]; then
  git clone -q --depth 1 --branch "v$LT" --recurse-submodules --shallow-submodules \
    https://github.com/arvidn/libtorrent "libtorrent-$LT"
fi
# Boost
if [ ! -d "boost-$BOOST" ]; then
  fetch "https://github.com/boostorg/boost/releases/download/boost-$BOOST/boost-$BOOST-b2-nodocs.tar.xz" "boost-$BOOST.tar.xz"
  tar xJf "boost-$BOOST.tar.xz"
fi
[ -x "boost-$BOOST/b2" ] || (cd "boost-$BOOST" && ./bootstrap.sh >/dev/null)
# OpenSSL sources
if [ ! -d "openssl-$OSSL" ]; then
  fetch "https://github.com/openssl/openssl/releases/download/openssl-$OSSL/openssl-$OSSL.tar.gz" "openssl-$OSSL.tar.gz"
  tar xzf "openssl-$OSSL.tar.gz"
fi

API=26
case "$target" in
  android-*)
    if [ ! -d "android-ndk-$NDK" ]; then
      fetch "https://dl.google.com/android/repository/android-ndk-$NDK-linux.zip" "android-ndk-$NDK.zip"
      unzip -qq "android-ndk-$NDK.zip"
    fi
    export ANDROID_TOOLCHAIN=$WORK/android-ndk-$NDK/toolchains/llvm/prebuilt/linux-x86_64
    export AR=$ANDROID_TOOLCHAIN/bin/llvm-ar RANLIB=$ANDROID_TOOLCHAIN/bin/llvm-ranlib
    STRIP=$ANDROID_TOOLCHAIN/bin/llvm-strip OBJCOPY=$ANDROID_TOOLCHAIN/bin/llvm-objcopy
    ;;
  linux-x86_64) STRIP=strip OBJCOPY=objcopy ;;
  *) echo "cible inconnue : $target" >&2; exit 2 ;;
esac
case "$target" in
  android-arm64)  triple=aarch64-linux-android;     ossl_target=linux-aarch64; ossl_flags="-march=armv8-a+crypto"; jam=android-arm64-config.jam;  toolset=clang-arm64 ;;
  android-arm)    triple=armv7a-linux-androideabi;  ossl_target=linux-armv4;   ossl_flags="-march=armv7-a -mfpu=neon"; jam=android-arm-config.jam; toolset=clang-linux-arm ;;
  android-x86_64) triple=x86_64-linux-android;      ossl_target=linux-x86_64;  ossl_flags=""; jam=android-x86_64-config.jam; toolset=clang-x86_64 ;;
  linux-x86_64)   triple=;                          ossl_target=linux-x86_64;  ossl_flags=""; jam=linux-x86_64-config.jam;   toolset=gcc-x86_64 ;;
esac

# OpenSSL, static, only what libtorrent needs
ossl_prefix=$WORK/openssl-install-$target
if [ ! -f "$ossl_prefix/lib/libssl.a" ]; then
  rm -rf "openssl-build-$target" && cp -r "openssl-$OSSL" "openssl-build-$target"
  (
    cd "openssl-build-$target"
    if [ -n "$triple" ]; then export CC=$ANDROID_TOOLCHAIN/bin/${triple}${API}-clang; fi
    ./Configure "$ossl_target" no-shared no-makedepend no-stdio no-posix-io no-ui-console \
      no-zlib no-zlib-dynamic no-docs no-tests no-apps -fno-strict-aliasing -fvisibility=hidden -O3 -fPIC $ossl_flags \
      --prefix="$ossl_prefix" --libdir=lib >/dev/null
    make -j"$JOBS" build_libs >/dev/null 2>&1 || make -j1 build_libs
    make install_dev >/dev/null
  )
fi

# libtorrent + bindings
export BOOST_ROOT=$WORK/boost-$BOOST OPENSSL_ROOT=$ossl_prefix LIBTORRENT_ROOT=$WORK/libtorrent-$LT
if [ -n "$triple" ]; then
  export CXX=$ANDROID_TOOLCHAIN/bin/${triple}${API}-clang++ CC=$ANDROID_TOOLCHAIN/bin/${triple}${API}-clang
fi
cd "$repo/third-party/libtorrent4j/swig"
# iostream=on: libtorrent 2.1.3 prints a sha1_hash to a stringstream in torrent.cpp (debug log)
# and does not build with BOOST_NO_IOSTREAM.
"$BOOST_ROOT/b2" -j"$JOBS" --user-config="config/$jam" variant=release toolset="$toolset" \
  target-os="${target%%-*}" location="$WORK/bin/$target" iostream=on
so=$WORK/bin/$target/libtorrent4j.so
"$OBJCOPY" --only-keep-debug "$so" "$OUT/libtorrent4j.so.debug"
"$STRIP" --strip-unneeded -x "$so" -o "$OUT/libtorrent4j.so"
ls -la "$OUT"
# Android: also lay it out as jniLibs/<abi>/ for the Gradle build of :net-bittorrent
case "$target" in
  android-arm64)  abi=arm64-v8a ;;
  android-arm)    abi=armeabi-v7a ;;
  android-x86_64) abi=x86_64 ;;
  *) abi= ;;
esac
if [ -n "$abi" ]; then
  mkdir -p "$here/out/jniLibs/$abi"
  cp "$OUT/libtorrent4j.so" "$here/out/jniLibs/$abi/libtorrent4j.so"
fi
