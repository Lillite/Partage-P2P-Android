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
# LF-18: BiglyBT's chat extension (azmsgsync, GPL) at the commit of libs.versions.toml, and the driver of
# ChatBiglyBtInteropTest (interop/biglybt-chat/BbtChat.java, in the extension's package)
chat=$(sed -n 's/^azmsgsync = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")
git init -q "$out/azmsgsync"
git -C "$out/azmsgsync" fetch -q --depth 1 https://github.com/BiglySoftware/biglybt-plugin-azmsgsync "$chat"
git -C "$out/azmsgsync" checkout -q FETCH_HEAD
find "$out/azmsgsync" -name '*.java' > "$out/chat-sources.txt"
javac -nowarn -encoding UTF-8 -proc:none -d "$out/classes" -cp "$out/classes" @"$out/chat-sources.txt" "$root/net-bittorrent/interop/biglybt-chat/BbtChat.java"
# LF-19: BiglyBT's I2P extension (azneti2phelper, GPL) at the commit of libs.versions.toml: its I2P DHT
# (DHTI2P, its AZ DHT) and its DHTPluginInterface, unchanged, with five stubs of the plugin's router
# and plugin classes (interop/biglybt-i2p/stubs: no I2P router runs, the test hands the DHT a session),
# on I2P's core library, and the driver of ChatBiglyBtI2pInteropTest. Apart from the classes above:
# the stubs never reach the other tests.
i2p=$(sed -n 's/^i2p = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")
helper=$(sed -n 's/^azneti2phelper = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")
maven=${MAVEN_MIRROR:-https://maven-central.storage-download.googleapis.com/maven2}
mkdir -p "$out/i2p-lib" "$out/i2p-classes"
for a in net/i2p/i2p:i2p net/i2p/router:router net/i2p/client/streaming:streaming net/i2p/client/mstreaming:mstreaming; do
  path=${a%%:*}; name=${a##*:}
  curl -fsSL -o "$out/i2p-lib/$name.jar" "$maven/$path/$i2p/$name-$i2p.jar"
done
git init -q "$out/azneti2phelper"
git -C "$out/azneti2phelper" fetch -q --depth 1 https://github.com/BiglySoftware/biglybt-plugin-azneti2phelper "$helper"
git -C "$out/azneti2phelper" checkout -q FETCH_HEAD
cp -r "$root/net-bittorrent/interop/biglybt-i2p/stubs/org" "$out/azneti2phelper/"
i2pcp="$(ls "$out"/i2p-lib/*.jar | tr '\n' ':')$out/classes"
# javac follows the references from these two: only the classes the DHT needs
(cd "$out/azneti2phelper" && javac -nowarn -encoding UTF-8 -proc:none -d "$out/i2p-classes" -sourcepath . -cp "$i2pcp" \
  org/parg/azureus/plugins/networks/i2p/vuzedht/DHTI2P.java org/parg/azureus/plugins/networks/i2p/plugindht/I2PHelperDHTPluginInterface.java)
javac -nowarn -encoding UTF-8 -proc:none -d "$out/i2p-classes" -cp "$i2pcp:$out/i2p-classes" "$root/net-bittorrent/interop/biglybt-i2p/BbtI2pChat.java"
echo "BiglyBT $version : $(find "$out/classes" -name '*.class' | wc -l) classes dans $out/classes"
