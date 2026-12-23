#!/bin/bash
# Installs the real qbittorrent-api library (MIT, Python), at the version of gradle/libs.versions.toml,
# in a virtual environment for QbtApiInteropTest (LE-26: our qBittorrent-compatible API driven by
# the library Sonarr-like tools and scripts use). Output: build/qbittorrent-api/venv; without it the
# test is skipped. Nothing of it goes in the APK.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
version=$(sed -n 's/^qbittorrentApi = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")
out="$root/build/qbittorrent-api"
rm -rf "$out" && mkdir -p "$out"
python3 -m venv "$out/venv"
"$out/venv/bin/python" -m pip install --quiet --disable-pip-version-check "qbittorrent-api==$version"
"$out/venv/bin/python" -c "import qbittorrentapi; print('qbittorrent-api', qbittorrentapi.__version__ if hasattr(qbittorrentapi, '__version__') else '$version', 'dans', '$out/venv')"
