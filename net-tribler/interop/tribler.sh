#!/usr/bin/env bash
# LH-21: Tribler's own Content Discovery community for TriblerInteropTest: Tribler's sources at the
# commit of gradle/libs.versions.toml (tribler, triblerCommit) and a Python of its own with py-ipv8,
# pony and lz4 at fixed versions. Prints the two Gradle properties to pass (tribler.python, tribler.src).
set -euo pipefail
racine="$(cd "$(dirname "$0")/../.." && pwd)"
dossier="${RUNNER_TEMP:-/tmp}/tribler-interop"
commit="$(sed -n 's/^triblerCommit = "\(.*\)"/\1/p' "$racine/gradle/libs.versions.toml")"
[ -n "$commit" ] || { echo "triblerCommit absent de libs.versions.toml" >&2; exit 1; }
mkdir -p "$dossier"
if [ ! -d "$dossier/tribler/.git" ]; then
  git init -q "$dossier/tribler"
  git -C "$dossier/tribler" remote add origin https://github.com/Tribler/tribler.git
fi
git -C "$dossier/tribler" fetch -q --depth 1 origin "$commit"
git -C "$dossier/tribler" checkout -q --detach FETCH_HEAD
python3 -m venv "$dossier/venv"
"$dossier/venv/bin/pip" install -q --disable-pip-version-check -r "$racine/net-tribler/interop/requirements.txt"
echo "-Dtribler.python=$dossier/venv/bin/python -Dtribler.src=$dossier/tribler/src"
