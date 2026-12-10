#!/bin/bash
# Compiles the DHT of i2psnark (I2P's BitTorrent client, GPL, not kept in this repository) for
# I2psnarkInteropTest, at the I2P version of gradle/libs.versions.toml. Output:
# build/i2psnark/classes, read by the test; without it the test is skipped.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
version=$(sed -n 's/^i2p = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")
out="$root/build/i2psnark"
maven=${MAVEN_MIRROR:-https://maven-central.storage-download.googleapis.com/maven2}
rm -rf "$out" && mkdir -p "$out/src" "$out/lib" "$out/classes"
git clone -q --depth 1 --branch "i2p-$version" --filter=blob:none --sparse https://github.com/i2p/i2p.i2p "$out/src"
git -C "$out/src" sparse-checkout set apps/i2psnark/java/src/org/klomp/snark
for a in net/i2p/i2p:i2p net/i2p/router:router net/i2p/client/streaming:streaming net/i2p/client/mstreaming:mstreaming; do
  path=${a%%:*}; name=${a##*:}
  curl -fsSL -o "$out/lib/$name.jar" "$maven/$path/$version/$name-$version.jar"
done
cp=$(ls "$out"/lib/*.jar | tr '\n' ':')
# javac follows the references from KRPC: only the classes the DHT needs
(cd "$out/src/apps/i2psnark/java/src" && javac -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath . -cp "$cp" org/klomp/snark/dht/KRPC.java)
echo "i2psnark $version : $(find "$out/classes" -name '*.class' | wc -l) classes dans $out/classes"
