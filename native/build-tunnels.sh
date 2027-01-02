#!/usr/bin/env bash
# LH-13: Tribler's tunnel engine for one target, as libpartagetunnels.so beside libtorrent4j.so:
#   android-arm64 | android-arm | android-x86_64 | linux-x86_64
# ipv8-rust-tunnels at the commit of native/versions.properties, our patches (native/patches/
# ipv8-rust-tunnels/, docs/CORRECTIFS.md), then the JNI facade native/tunnels (Cargo.lock: every
# crate at a fixed version). Rust comes from native/tunnels/rust-toolchain.toml (rustup installs
# that exact version). Called at the end of native/build-native.sh (same WORK, same NDK); also runs
# alone on a Linux machine with git, rustup and, for Android, the NDK that build-native.sh fetched.
set -euo pipefail
target=${1:?cible : android-arm64, android-arm, android-x86_64 ou linux-x86_64}
here=$(cd "$(dirname "$0")" && pwd)
repo=$(dirname "$here")
prop() { sed -n "s/^$1=//p" "$here/versions.properties" | tr -d '\r'; }
WORK=${WORK:-$here/work}
OUT=$here/out/$target
NDK=$(prop ndk)
COMMIT=$(prop ipv8-rust-tunnels.commit)
[ -n "$COMMIT" ] || { echo "ipv8-rust-tunnels.commit absent de versions.properties" >&2; exit 1; }
mkdir -p "$WORK" "$OUT"
export LC_ALL=C TZ=UTC
umask 022

# the crate, at its commit (a fetch of that commit only), patched once; taken again when the commit
# or any patch changes (the patches' own hash is kept beside the clone)
src=$WORK/ipv8-rust-tunnels
stamp=$(cat "$here"/patches/ipv8-rust-tunnels/*.patch | sha256sum | cut -c1-64)
if [ ! -d "$src/.git" ] || [ "$(git -C "$src" rev-parse HEAD 2>/dev/null)" != "$COMMIT" ] \
  || [ "$(cat "$src.patches" 2>/dev/null)" != "$stamp" ]; then
  rm -rf "$src"
  git init -q "$src"
  git -C "$src" remote add origin https://github.com/Tribler/ipv8-rust-tunnels.git
  git -C "$src" fetch -q --depth 1 origin "$COMMIT"
  git -C "$src" checkout -q --detach FETCH_HEAD
  for p in "$here"/patches/ipv8-rust-tunnels/*.patch; do
    git -C "$src" apply --whitespace=nowarn "$p"
  done
  echo "$stamp" > "$src.patches"
fi
# the facade reads the crate at ../work/ipv8-rust-tunnels: the same place whatever WORK is
if [ "$WORK" != "$here/work" ]; then
  mkdir -p "$here/work"
  ln -sfn "$src" "$here/work/ipv8-rust-tunnels"
fi

case "$target" in
  android-arm64)  rt=aarch64-linux-android;   cc=aarch64-linux-android ;;
  android-arm)    rt=armv7-linux-androideabi; cc=armv7a-linux-androideabi ;;
  android-x86_64) rt=x86_64-linux-android;    cc=x86_64-linux-android ;;
  linux-x86_64)   rt=x86_64-unknown-linux-gnu; cc= ;;
  *) echo "cible inconnue : $target" >&2; exit 2 ;;
esac
API=26
cd "$here/tunnels"
rustup show active-toolchain >/dev/null
rustup target add "$rt" >/dev/null
# Reproducible output: no path of this machine in the library, and the flags of .cargo/config.toml
# repeated here (RUSTFLAGS replaces them): tokio_unstable is needed by the crate.
cargo_home=${CARGO_HOME:-$HOME/.cargo}
flags="--cfg tokio_unstable --remap-path-prefix=$repo=/partage --remap-path-prefix=$WORK=/partage-work --remap-path-prefix=$cargo_home=/cargo -C link-arg=-Wl,--build-id=none"
export CARGO_TARGET_DIR=$WORK/tunnels-target
if [ -n "$cc" ]; then
  tc=${ANDROID_TOOLCHAIN:-$WORK/android-ndk-$NDK/toolchains/llvm/prebuilt/linux-x86_64}
  [ -x "$tc/bin/${cc}${API}-clang" ] || { echo "NDK absent : $tc (lancer d'abord native/build-native.sh $target)" >&2; exit 1; }
  linker_var="CARGO_TARGET_$(echo "$rt" | tr '[:lower:]-' '[:upper:]_')_LINKER"
  export "$linker_var=$tc/bin/${cc}${API}-clang"
  export "CC_${rt//-/_}=$tc/bin/${cc}${API}-clang" "AR_${rt//-/_}=$tc/bin/llvm-ar"
  # 16 KiB pages (Android 15 and later), as for libtorrent4j.so
  flags="$flags -C link-arg=-Wl,-z,max-page-size=16384"
fi
RUSTFLAGS="$flags" cargo build --locked --release --target "$rt"
# our bencode (native/bencode, tickets #390 to #392): its tests run on the build machine, once,
# in debug (overflow checks on) and in release (the code shipped)
if [ "$target" = linux-x86_64 ]; then
  cargo test --locked -p bencode
  cargo test --locked --release -p bencode
  # the facade: a stopped community leaves nothing in memory (patch 0003)
  cargo test --locked -p partage-tunnels
fi
cp "$CARGO_TARGET_DIR/$rt/release/libpartagetunnels.so" "$OUT/libpartagetunnels.so"
ls -la "$OUT/libpartagetunnels.so"

case "$target" in
  android-arm64)  abi=arm64-v8a ;;
  android-arm)    abi=armeabi-v7a ;;
  android-x86_64) abi=x86_64 ;;
  *) abi= ;;
esac
if [ -n "$abi" ]; then
  mkdir -p "$here/out/jniLibs/$abi"
  cp "$OUT/libpartagetunnels.so" "$here/out/jniLibs/$abi/"
fi
