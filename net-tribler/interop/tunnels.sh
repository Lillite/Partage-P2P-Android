#!/usr/bin/env bash
# LH-21: three real py-ipv8 tunnel nodes for TunnelInteropTest and AnonymousDownloadTest: py-ipv8's
# sources at the commit Tribler 8.4 uses (gradle/libs.versions.toml, pyipv8Commit) and a Python of its
# own with ipv8-rust-tunnels at a fixed version. Prints the Gradle properties to pass.
set -euo pipefail
racine="$(cd "$(dirname "$0")/../.." && pwd)"
dossier="${RUNNER_TEMP:-/tmp}/tunnels-interop"
commit="$(sed -n 's/^pyipv8Commit = "\(.*\)"/\1/p' "$racine/gradle/libs.versions.toml")"
[ -n "$commit" ] || { echo "pyipv8Commit absent de libs.versions.toml" >&2; exit 1; }
mkdir -p "$dossier"
if [ ! -d "$dossier/py-ipv8/.git" ]; then
  git init -q "$dossier/py-ipv8"
  git -C "$dossier/py-ipv8" remote add origin https://github.com/Tribler/py-ipv8.git
fi
git -C "$dossier/py-ipv8" fetch -q --depth 1 origin "$commit"
git -C "$dossier/py-ipv8" checkout -q --detach FETCH_HEAD
python3 -m venv "$dossier/venv"
"$dossier/venv/bin/pip" install -q --disable-pip-version-check --no-deps -r "$racine/net-tribler/interop/requirements-tunnels.txt"
echo "-Dtribler.python=$dossier/venv/bin/python -Dtribler.pyipv8=$dossier/py-ipv8 -Dtribler.interop=$racine/net-tribler/interop -Djava.library.path=$racine/native/out/linux-x86_64"
