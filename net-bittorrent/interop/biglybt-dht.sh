#!/bin/bash
# Compiles BiglyBT's core (GPL, not kept in this repository) and the small driver
# interop/biglybt-dht/BbtNode.java for VuzeBiglyBtInteropTest, at the BiglyBT version of
# gradle/libs.versions.toml (LD-40, DHT Vuze/BiglyBT). Output: build/biglybt/classes, read by the
# test; without it the test is skipped. A real BiglyBT DHT node then runs in the test's JVM process.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
version=$(sed -n 's/^biglybt = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")
out="$root/build/biglybt"
rm -rf "$out" && mkdir -p "$out/classes"
git clone -q --depth 1 --branch "v$version" --filter=blob:none --sparse https://github.com/BiglySoftware/BiglyBT "$out/src"
git -C "$out/src" sparse-checkout set core/src core/lib
cd "$out/src/core"
# AENameServiceDescriptor uses sun.net.spi.nameservice (Java 8 only): not needed by the DHT
find src -name '*.java' ! -name AENameServiceDescriptor.java > "$out/sources.txt"
javac -nowarn -encoding UTF-8 -proc:none -J-Xmx3g -d "$out/classes" -cp "lib/*" @"$out/sources.txt"
# its texts (MessagesBundle) and other resources, read at start
(cd src && find . -type f ! -name '*.java' -exec cp --parents {} "$out/classes" \;)
javac -nowarn -encoding UTF-8 -d "$out/classes" -cp "$out/classes" "$root/net-bittorrent/interop/biglybt-dht/BbtNode.java"
echo "BiglyBT $version : $(find "$out/classes" -name '*.class' | wc -l) classes dans $out/classes"
