#!/usr/bin/env bash
# Builds the software decoders of the built-in player (lot 6c, LG-18) for one Android target:
#   android-arm64 | android-arm | android-x86_64
# - FFmpeg (LGPL 2.1, only the decoders of native/decodeurs/versions.properties, libavcodec,
#   libswresample, libavutil, static) and androidx/media's JNI wrapper → libffmpegJNI.so
# - dav1d (BSD-2, static) with cpu_features (Apache-2.0) and androidx/media's JNI wrapper → libdav1dJNI.so
# Versions: native/decodeurs/versions.properties; the NDK is the one of native/versions.properties.
# Output: native/out/decodeurs/jniLibs/<abi>/, packaged by :third-party:media3-decodeurs.
# Needs git, curl, unzip, make, cmake, ninja, meson and nasm (x86_64). Used by
# .github/workflows/moteur-natif.yml (job « decodeurs »).
set -euo pipefail
target=${1:?cible : android-arm64, android-arm ou android-x86_64}
here=$(cd "$(dirname "$0")" && pwd)
repo=$(dirname "$here")
dprop() { sed -n "s/^$1=//p" "$here/decodeurs/versions.properties" | tr -d '\r'; }
nprop() { sed -n "s/^$1=//p" "$here/versions.properties" | tr -d '\r'; }
FFMPEG=$(dprop ffmpeg); DAV1D=$(dprop dav1d); CPUF=$(dprop cpu_features); API=$(dprop api)
NDK=$(nprop ndk)
WORK=${WORK:-$here/work}
JOBS=${JOBS:-$(nproc)}
mkdir -p "$WORK"
cd "$WORK"

# Same reproducibility rules as build-native.sh (cahier RP-2): no machine path, no date.
export LC_ALL=C TZ=UTC
umask 022
if [ -z "${SOURCE_DATE_EPOCH:-}" ]; then
  SOURCE_DATE_EPOCH=$(nprop source_date_epoch); SOURCE_DATE_EPOCH=${SOURCE_DATE_EPOCH:-0}
fi
export SOURCE_DATE_EPOCH ZERO_AR_DATE=1
PREFIX_MAP="-ffile-prefix-map=$repo=/partage -ffile-prefix-map=$WORK=/partage-work"

case "$target" in
  android-arm64)  abi=arm64-v8a;   triple=aarch64-linux-android;    ff_arch=aarch64; ff_cpu=armv8-a; meson_cpu=aarch64; meson_family=aarch64 ;;
  android-arm)    abi=armeabi-v7a; triple=armv7a-linux-androideabi; ff_arch=arm;     ff_cpu=armv7-a; meson_cpu=armv7;   meson_family=arm ;;
  android-x86_64) abi=x86_64;      triple=x86_64-linux-android;     ff_arch=x86_64;  ff_cpu=x86-64;  meson_cpu=x86_64;  meson_family=x86_64 ;;
  *) echo "cible inconnue : $target" >&2; exit 2 ;;
esac

# The NDK, checked by its sha256 (same file as build-native.sh)
if [ ! -d "android-ndk-$NDK" ]; then
  [ -f "android-ndk-$NDK.zip" ] || curl -fsSL --retry 5 --retry-delay 5 -o "android-ndk-$NDK.zip" \
    "https://dl.google.com/android/repository/android-ndk-$NDK-linux.zip"
  got=$(sha256sum "android-ndk-$NDK.zip" | cut -d' ' -f1)
  [ "$got" = "$(nprop ndk.sha256)" ] || { echo "Somme sha256 fausse pour le NDK : $got" >&2; rm -f "android-ndk-$NDK.zip"; exit 1; }
  # unzipped aside then moved: an interrupted run never leaves a half NDK that looks whole
  rm -rf "ndk-unzip-$NDK"
  unzip -qq "android-ndk-$NDK.zip" -d "ndk-unzip-$NDK"
  mv "ndk-unzip-$NDK/android-ndk-$NDK" "android-ndk-$NDK"
  rm -rf "ndk-unzip-$NDK"
fi
NDK_DIR=$WORK/android-ndk-$NDK
TC=$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin

# Sources at their recorded commits (a tag can be moved)
clone() { # url tag dir commit-key
  if [ ! -d "$3" ]; then git clone -q --depth 1 --branch "$2" "$1" "$3"; fi
  local want got
  want=$(dprop "$4"); got=$(git -C "$3" rev-parse HEAD)
  [ "$want" = "$got" ] || { echo "Commit inattendu pour $3 : attendu $want, obtenu $got" >&2; exit 1; }
}
clone https://github.com/FFmpeg/FFmpeg.git "n$FFMPEG" "ffmpeg-$FFMPEG" ffmpeg.commit
clone https://github.com/videolan/dav1d.git "$DAV1D" "dav1d-$DAV1D" dav1d.commit
clone https://github.com/google/cpu_features.git "v$CPUF" "cpu_features-$CPUF" cpu_features.commit

# 1. FFmpeg, static, decoders only. armeabi-v7a as upstream (softfp, Cortex-A8 fix); no assembly
# on x86_64 as upstream (it would need text relocations in a shared library).
ff_prefix=$WORK/ffmpeg-out-$target
rm -rf "${WORK:?}/ffmpeg-build-$target" "$ff_prefix"
mkdir -p "$WORK/ffmpeg-build-$target"
decoders=()
for d in $(dprop ffmpeg.decoders); do decoders+=("--enable-decoder=$d"); done
extra=()
case "$target" in
  android-arm)    extra=(--extra-cflags="-march=armv7-a -mfloat-abi=softfp $PREFIX_MAP" --extra-ldflags="-Wl,--fix-cortex-a8") ;;
  android-x86_64) extra=(--disable-asm --extra-cflags="$PREFIX_MAP") ;;
  *)              extra=(--extra-cflags="$PREFIX_MAP") ;;
esac
(cd "$WORK/ffmpeg-build-$target" && "$WORK/ffmpeg-$FFMPEG/configure" \
  --prefix="$ff_prefix" --libdir="$ff_prefix/lib" \
  --target-os=android --arch="$ff_arch" --cpu="$ff_cpu" --enable-cross-compile \
  --cc="$TC/$triple$API-clang" --cxx="$TC/$triple$API-clang++" \
  --nm="$TC/llvm-nm" --ar="$TC/llvm-ar" --ranlib="$TC/llvm-ranlib" --strip="$TC/llvm-strip" \
  --enable-static --disable-shared --enable-pic \
  --disable-doc --disable-programs --disable-everything \
  --disable-avdevice --disable-avformat --disable-swscale --disable-avfilter \
  --disable-symver --disable-vulkan --disable-autodetect \
  --enable-swresample "${decoders[@]}" "${extra[@]}" >/dev/null)
# Every decoder asked must be in the library: a name FFmpeg does not know is dropped by configure
# without an error, and the player would then say « format not supported » for it.
for d in $(dprop ffmpeg.decoders); do
  grep -q "^#define CONFIG_$(echo "$d" | tr a-z A-Z)_DECODER 1" "$WORK/ffmpeg-build-$target/config_components.h" \
    || { echo "Décodeur FFmpeg absent : $d" >&2; exit 1; }
done
make -C "$WORK/ffmpeg-build-$target" -j"$JOBS" >/dev/null
make -C "$WORK/ffmpeg-build-$target" install-libs install-headers >/dev/null

# 2. dav1d, static, without its tools and tests
d_prefix=$WORK/dav1d-out-$target
rm -rf "${WORK:?}/dav1d-build-$target" "$d_prefix"
cross=$WORK/dav1d-$target.meson
cat > "$cross" <<EOC
[binaries]
c = '$TC/$triple$API-clang'
cpp = '$TC/$triple$API-clang++'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
[built-in options]
c_args = ['-ffile-prefix-map=$repo=/partage', '-ffile-prefix-map=$WORK=/partage-work']
[host_machine]
system = 'android'
cpu_family = '$meson_family'
cpu = '$meson_cpu'
endian = 'little'
EOC
meson setup "$WORK/dav1d-build-$target" "$WORK/dav1d-$DAV1D" --cross-file="$cross" \
  --prefix="$d_prefix" --libdir=lib --buildtype=release --default-library=static \
  -Denable_tools=false -Denable_tests=false -Denable_examples=false >/dev/null
ninja -C "$WORK/dav1d-build-$target" install >/dev/null

# 3. The two JNI libraries, with the NDK's CMake toolchain (C++ library linked in, as Gradle does)
out=$here/out/decodeurs/jniLibs/$abi
mkdir -p "$out"
jni() { # name source-dir cmake-args...
  local b=$WORK/$1-build-$target
  rm -rf "$b"
  CFLAGS="$PREFIX_MAP" CXXFLAGS="$PREFIX_MAP" cmake -S "$2" -B "$b" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$NDK_DIR/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM="$API" -DANDROID_STL=c++_static "${@:3}" >/dev/null
  cmake --build "$b" -j"$JOBS" >/dev/null
  mkdir -p "$here/out/decodeurs/symboles/$abi"
  "$TC/llvm-objcopy" --only-keep-debug "$b/lib$1.so" "$here/out/decodeurs/symboles/$abi/lib$1.so.debug"
  "$TC/llvm-strip" --strip-unneeded -x "$b/lib$1.so" -o "$out/lib$1.so"
}
jni ffmpegJNI "$here/decodeurs/ffmpeg" -DFFMPEG_PREFIX="$ff_prefix"
jni dav1dJNI "$here/decodeurs/av1" -DDAV1D_PREFIX="$d_prefix" -DCPU_FEATURES_SRC="$WORK/cpu_features-$CPUF" \
  -DBUILD_TESTING=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON

ls -la "$out"
