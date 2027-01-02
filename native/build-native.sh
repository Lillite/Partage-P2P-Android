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
# SANITIZER=address (linux-x86_64 seulement, robot AddressSanitizer asan.yml) : libtorrent4j.so et
# libi2pd4j.so instrumentées, avec leurs symboles, dans native/out-address/ (jamais native/out,
# jamais dans l'APK), puis arrêt : le moteur des tunnels (Rust) n'est pas instrumenté.
SANITIZER=${SANITIZER:-}
case "$SANITIZER:$target" in
  :*|address:linux-x86_64) ;;
  *) echo "SANITIZER=$SANITIZER : seulement « address », pour linux-x86_64" >&2; exit 2 ;;
esac
OUT=$here/out${SANITIZER:+-$SANITIZER}/$target
JOBS=${JOBS:-$(nproc)}
mkdir -p "$WORK" "$OUT"
cd "$WORK"

# Reproducible output (cahier RP-2): same bytes whatever the machine, the folder, the user, the
# time zone or the language. Absolute paths are rewritten in debug info and macros, dates come
# from native/versions.properties (SOURCE_DATE_EPOCH, also read by clang for __DATE__/__TIME__), archives
# carry no time stamp. In the CI the Android targets are built in reproductible/Dockerfile.
export LC_ALL=C TZ=UTC
umask 022
# Fixed in versions.properties (not the commit date): the compiled engine is cached per set of
# versions, so its bytes must not depend on the commit that happened to build it.
if [ -z "${SOURCE_DATE_EPOCH:-}" ]; then
  SOURCE_DATE_EPOCH=$(prop source_date_epoch); SOURCE_DATE_EPOCH=${SOURCE_DATE_EPOCH:-0}
fi
export SOURCE_DATE_EPOCH
export ZERO_AR_DATE=1
PREFIX_MAP="-ffile-prefix-map=$repo=/partage"
case "$WORK" in "$repo"/*) ;; *) PREFIX_MAP="$PREFIX_MAP -ffile-prefix-map=$WORK=/partage-work" ;; esac

fetch() { # url file sum-key: the archive must match its sha256 in versions.properties
  [ -f "$2" ] || curl -fsSL --retry 5 --retry-delay 5 -o "$2.part" "$1" && { [ -f "$2" ] || mv "$2.part" "$2"; }
  local want got
  want=$(prop "$3")
  got=$(sha256sum "$2" | cut -d' ' -f1)
  if [ -z "$want" ]; then
    echo "AVERTISSEMENT : pas de somme $3 dans versions.properties ; somme obtenue : $got" >&2
  elif [ "$want" != "$got" ]; then
    echo "Somme sha256 fausse pour $2 : attendu $want, obtenu $got" >&2
    rm -f "$2"; exit 1
  fi
}
# a git tag must point at the commit recorded in versions.properties (a tag can be moved)
check_commit() { # dir commit-key
  local want got
  want=$(prop "$2"); got=$(git -C "$1" rev-parse HEAD)
  [ -z "$want" ] || [ "$want" = "$got" ] || { echo "Commit inattendu pour $1 : attendu $want, obtenu $got" >&2; exit 1; }
}

# Applies every patch of a folder (in name order) to a cloned source tree, once. A stamp in the
# tree's .git folder records the sha256 of the patch set applied; when it differs (patch added or
# changed, tree patched by an older script without stamp), the tracked sources are first put back
# as cloned (git checkout, git clean without -x: ignored build outputs stay), then all patches are
# applied in order. A fresh clone (CI) gets exactly the same result as before: all patches, in order.
apply_patches() { # tree patch-dir
  local tree=$1 dir=$2 stamp want p
  stamp=$(git -C "$tree" rev-parse --absolute-git-dir)/lillite-patches
  want=$(cd "$dir" && sha256sum -- *.patch 2>/dev/null || true)
  [ -f "$stamp" ] && [ "$(cat "$stamp")" = "$want" ] && return 0
  rm -f "$stamp"
  git -C "$tree" checkout -q -- .
  git -C "$tree" clean -fdq
  for p in "$dir"/*.patch; do
    [ -e "$p" ] || continue
    git -C "$tree" apply "$p"
  done
  printf '%s\n' "$want" > "$stamp"
}

# libtorrent (with libdatachannel for WebTorrent, and try_signal)
if [ ! -d "libtorrent-$LT" ]; then
  git clone -q --depth 1 --branch "v$LT" --recurse-submodules --shallow-submodules \
    https://github.com/arvidn/libtorrent "libtorrent-$LT"
  check_commit "libtorrent-$LT" libtorrent.commit
fi
# Our fixes to libtorrent (native/patches/libtorrent), each one backed by a test.
apply_patches "libtorrent-$LT" "$here/patches/libtorrent"
# Boost
if [ ! -d "boost-$BOOST" ]; then
  fetch "https://github.com/boostorg/boost/releases/download/boost-$BOOST/boost-$BOOST-b2-nodocs.tar.xz" "boost-$BOOST.tar.xz" boost.sha256
  tar xJf "boost-$BOOST.tar.xz"
fi
[ -x "boost-$BOOST/b2" ] || (cd "boost-$BOOST" && ./bootstrap.sh >/dev/null)
# OpenSSL sources
if [ ! -d "openssl-$OSSL" ]; then
  fetch "https://github.com/openssl/openssl/releases/download/openssl-$OSSL/openssl-$OSSL.tar.gz" "openssl-$OSSL.tar.gz" openssl.sha256
  tar xzf "openssl-$OSSL.tar.gz"
fi

API=26
case "$target" in
  android-*)
    if [ ! -d "android-ndk-$NDK" ]; then
      fetch "https://dl.google.com/android/repository/android-ndk-$NDK-linux.zip" "android-ndk-$NDK.zip" ndk.sha256
      unzip -qq "android-ndk-$NDK.zip"
    fi
    export ANDROID_TOOLCHAIN=$WORK/android-ndk-$NDK/toolchains/llvm/prebuilt/linux-x86_64
    export AR=$ANDROID_TOOLCHAIN/bin/llvm-ar RANLIB=$ANDROID_TOOLCHAIN/bin/llvm-ranlib
    STRIP=$ANDROID_TOOLCHAIN/bin/llvm-strip OBJCOPY=$ANDROID_TOOLCHAIN/bin/llvm-objcopy NM=$ANDROID_TOOLCHAIN/bin/llvm-nm
    ;;
  linux-x86_64)
    STRIP=strip OBJCOPY=objcopy NM=nm
    # jni.h for the JVM build (on Android the NDK has it)
    java_home=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
    export CPATH="$java_home/include:$java_home/include/linux${CPATH:+:$CPATH}" JAVA_HOME=$java_home
    ;;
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
    ./Configure "$ossl_target" no-shared no-makedepend no-ui-console \
      no-zlib no-zlib-dynamic no-docs no-tests no-apps -fno-strict-aliasing -fvisibility=hidden -O3 -fPIC $ossl_flags $PREFIX_MAP \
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
bin=$WORK/bin/$target
b2_args=(--user-config="config/$jam" lto=on)
if [ -n "$SANITIZER" ]; then
  # Sans optimisation à l'édition des liens ni retrait des symboles (piles lisibles), avec les
  # contrôles de bornes de la bibliothèque C++. libstdc++ et libgcc partagées : liées en statique,
  # les exceptions C++ échappent au détecteur (constaté par le fil de la vitesse, 31 déc.).
  bin=$WORK/bin-$SANITIZER/$target
  sed -e '/-static-libstdc++/d' -e '/-static-libgcc/d' "$repo/third-party/libtorrent4j/swig/config/$jam" > "$WORK/$SANITIZER-$jam"
  b2_args=(--user-config="$WORK/$SANITIZER-$jam" debug-symbols=on "$SANITIZER-sanitizer=on")
  # Copies de usrsctp/libjuice d'un essai raté : refaites (même réparation que la ligne rm ci-dessous).
  rm -f "${bin:?}"/libusrsctp.a "${bin:?}"/libjuice-*.a
  PREFIX_MAP="$PREFIX_MAP -fno-omit-frame-pointer -D_GLIBCXX_ASSERTIONS"
fi
# libdatachannel builds usrsctp and libjuice with CMake in fixed folders of the libtorrent tree
# (deps/usrsctp/build-release, deps/libjuice/build-openssl-release), the same for every target. A
# CMake cache left there by another target keeps that target's compiler: in one tree building
# several targets in a row (the reproduction kit), android-arm then linked arm64 objects and failed
# (« libusrsctp.a(...) is incompatible with armelf_linux_eabi », 25 Dec). Each target starts them
# afresh. b2 only reruns them when this target's libusrsctp.a / libjuice-*.a are missing, so those
# copies go too: a tree where a wrong one was already copied (a failed run) is repaired.
rm -rf "${LIBTORRENT_ROOT:?}"/deps/libdatachannel/deps/usrsctp/build-* \
  "${LIBTORRENT_ROOT:?}"/deps/libdatachannel/deps/libjuice/build-* \
  "${WORK:?}/bin/$target"/libusrsctp.a "${WORK:?}/bin/$target"/libjuice-*.a
cd "$repo/third-party/libtorrent4j/swig"
# iostream=on: libtorrent 2.1.3 prints a sha1_hash to a stringstream in torrent.cpp (debug log)
# and does not build with BOOST_NO_IOSTREAM.
# OPT-5: link-time optimisation and dead-code removal. Measured on linux-x86_64: library 16 %
# smaller (19.9 -> 16.8 MB stripped), same throughput, every JNI entry point still exported.
# lld (Android) also folds identical functions.
lto_link="-Wl,--gc-sections -Wl,--exclude-libs,ALL"
case "$target" in android-*) lto_link="$lto_link -Wl,--icf=all" ;; esac
"$BOOST_ROOT/b2" -j"$JOBS" "${b2_args[@]}" variant=release toolset="$toolset" \
  target-os="${target%%-*}" location="$bin" iostream=on \
  "cxxflags=-ffunction-sections -fdata-sections $PREFIX_MAP" "cflags=$PREFIX_MAP" "linkflags=$lto_link"
# Every Java_* entry point of the bindings must survive the dead-code removal.
want=$(grep -c '^SWIGEXPORT .*JNICALL Java_' libtorrent_jni.cpp)
got=$("$NM" -D --defined-only "$bin/libtorrent4j.so" | grep -c ' Java_')
[ "$got" -ge "$want" ] || { echo "Points d'entrée JNI perdus : $got sur $want" >&2; exit 1; }
so=$bin/libtorrent4j.so
# No Boost symbol may be left for the dynamic loader: Boost is linked statically, so one left
# undefined means a compiled Boost library is missing, and the app would only crash at launch
# (seen with Boost 1.93, Boost.JSON needing Boost.Charconv).
manque_boost() {
  local u m
  u=$("$NM" -D --undefined-only "$1") || { echo "nm a échoué sur $(basename "$1")" >&2; exit 1; }
  # Fonctions (_ZN), fonctions membres const (_ZNK), vtables et typeinfo (_ZTV, _ZTI, _ZTS).
  m=$(printf '%s\n' "$u" | grep -E ' _Z(NK?|T[VIS]N)5boost' || true)
  [ -z "$m" ] || { echo "Symboles Boost non définis dans $(basename "$1") (bibliothèque Boost compilée manquante) :" >&2; echo "$m" >&2; exit 1; }
}
manque_boost "$so"
# Bibliothèque instrumentée copiée telle quelle (symboles gardés) ; le contrôle lit la sortie de nm
# en entier avant grep -q (sinon nm peut recevoir SIGPIPE et l'erreur serait fausse).
instrumentee() { # bibliothèque
  local u
  cp "$1" "$OUT/$(basename "$1")"
  u=$("$NM" -D --undefined-only "$OUT/$(basename "$1")")
  grep -q ' __asan_' <<<"$u" || { echo "$(basename "$1") n'est pas instrumentée par $SANITIZER" >&2; exit 1; }
}
if [ -n "$SANITIZER" ]; then
  instrumentee "$so"
else
  "$OBJCOPY" --only-keep-debug "$so" "$OUT/libtorrent4j.so.debug"
  "$STRIP" --strip-unneeded -x "$so" -o "$OUT/libtorrent4j.so"
fi
ls -la "$OUT"
# ---- i2pd (I2P router built into the app), same Boost and OpenSSL ----
I2PD=$(prop i2pd)
cd "$WORK"
if [ ! -d "i2pd-$I2PD" ]; then
  git clone -q --depth 1 --branch "$I2PD" https://github.com/PurpleI2P/i2pd "i2pd-$I2PD"
  check_commit "i2pd-$I2PD" i2pd.commit
fi
# Our fixes to i2pd (native/patches/i2pd, explained in native/README.md).
apply_patches "i2pd-$I2PD" "$here/patches/i2pd"
# Instrumenté : Boost d'i2pd à part, pour que les drapeaux du détecteur (PREFIX_MAP) n'entrent
# jamais dans les bibliothèques de la compilation normale, qui partage ce dossier de travail.
boost_libs=$WORK/boost-libs-$target${SANITIZER:+-$SANITIZER}
if [ ! -f "$boost_libs/lib/libboost_program_options.a" ]; then
  (cd "$BOOST_ROOT" && ./b2 -j"$JOBS" --user-config="$repo/third-party/libtorrent4j/swig/config/$jam" \
    toolset="$toolset" target-os="${target%%-*}" link=static runtime-link=shared variant=release \
    "cxxflags=-fPIC $PREFIX_MAP" "cflags=-fPIC $PREFIX_MAP" --with-filesystem --with-program_options --with-atomic \
    --build-dir="$WORK/boost-build-$target${SANITIZER:+-$SANITIZER}" --stagedir="$boost_libs" stage >/dev/null)
fi
cmake_args=()
case "$target" in
  android-arm64)  cmake_args=(-DANDROID_ABI=arm64-v8a) ;;
  android-arm)    cmake_args=(-DANDROID_ABI=armeabi-v7a) ;;
  android-x86_64) cmake_args=(-DANDROID_ABI=x86_64) ;;
esac
if [ -n "$triple" ]; then
  cmake_args+=(-DCMAKE_TOOLCHAIN_FILE="$WORK/android-ndk-$NDK/build/cmake/android.toolchain.cmake" -DANDROID_PLATFORM=$API)
  unset CC CXX
fi
# Paths rewritten through CFLAGS/CXXFLAGS (added to the toolchain's own flags): passing
# -DCMAKE_C_FLAGS would replace the NDK defaults (-DANDROID, stack protector, FORTIFY...).
# Instrumentée : dossier CMake à part, détecteur à la compilation et à l'édition des liens, avec
# symboles (PREFIX_MAP porte déjà -fno-omit-frame-pointer et -D_GLIBCXX_ASSERTIONS).
i2build=$WORK/i2pd-build-$target
if [ -n "$SANITIZER" ]; then
  i2build=$WORK/i2pd-build-$target-$SANITIZER
  # CMake ne relit CFLAGS/CXXFLAGS qu'à la création de son cache : cache refait à chaque passage.
  rm -f "${i2build:?}/CMakeCache.txt"
  cmake_args+=(-DCMAKE_SHARED_LINKER_FLAGS="-fsanitize=$SANITIZER")
  PREFIX_MAP="$PREFIX_MAP -fsanitize=$SANITIZER -g"
fi
CFLAGS="${CFLAGS:+$CFLAGS }$PREFIX_MAP" CXXFLAGS="${CXXFLAGS:+$CXXFLAGS }$PREFIX_MAP" \
cmake -S "$here/i2pd" -B "$i2build" -DCMAKE_BUILD_TYPE=Release "${cmake_args[@]}" \
  -DI2PD_SRC="$WORK/i2pd-$I2PD" -DBOOST_ROOT="$BOOST_ROOT" -DBOOST_LIBS="$boost_libs/lib" -DOPENSSL_ROOT="$ossl_prefix" >/dev/null
cmake --build "$i2build" -j"$JOBS"
i2so=$i2build/libi2pd4j.so
manque_boost "$i2so"
if [ -n "$SANITIZER" ]; then
  instrumentee "$i2so"
  ls -la "$OUT"
  exit 0
fi
"$OBJCOPY" --only-keep-debug "$i2so" "$OUT/libi2pd4j.so.debug"
"$STRIP" --strip-unneeded -x "$i2so" -o "$OUT/libi2pd4j.so"
ls -la "$OUT"

# i2pd's certificates (reseed and family signatures), copied into the APK assets
mkdir -p "$here/out/i2pd-assets/i2pd"
rm -rf "${here:?}/out/i2pd-assets/i2pd/certificates"
cp -r "$WORK/i2pd-$I2PD/contrib/certificates" "$here/out/i2pd-assets/i2pd/certificates"

# Android: also lay it out as jniLibs/<abi>/ for the Gradle build of :net-bittorrent
case "$target" in
  android-arm64)  abi=arm64-v8a ;;
  android-arm)    abi=armeabi-v7a ;;
  android-x86_64) abi=x86_64 ;;
  *) abi= ;;
esac
if [ -n "$abi" ]; then
  mkdir -p "$here/out/jniLibs/$abi"
  cp "$OUT/libtorrent4j.so" "$OUT/libi2pd4j.so" "$here/out/jniLibs/$abi/"
fi

# LH-13: Tribler's tunnel engine (Rust), with the same NDK and the same work folder
WORK=$WORK "$here/build-tunnels.sh" "$target"
