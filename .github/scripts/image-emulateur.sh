#!/usr/bin/env bash
# Trouve le nom exact de l'image système d'émulateur la plus récente pour un niveau d'API
# (ex. 37 → 37.0 ou 37.1 selon ce que Google publie) et l'écrit dans GITHUB_OUTPUT (api=…).
# Usage : image-emulateur.sh <niveau> <cible, ex. google_apis>
set -euo pipefail
niveau=$1 cible=$2
sdkm="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
liste=$("$sdkm" --list 2>/dev/null | sed -n "s/^ *system-images;android-\([^;]*\);$cible;x86_64 .*/\1/p" | sort -V -u)
echo "Images $cible x86_64 disponibles : $(echo "$liste" | tr '\n' ' ')"
api=$(echo "$liste" | grep -E "^${niveau}(\.[0-9]+)?$" | tail -1 || true)
[ -n "$api" ] || { echo "::error::Aucune image d'émulateur $cible x86_64 pour l'API $niveau."; exit 1; }
echo "Image choisie : android-$api"
echo "api=$api" >> "$GITHUB_OUTPUT"
