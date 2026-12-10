#!/usr/bin/env bash
# Relit un rapport de plantage de la version optimisée (R8) avec les vrais noms du code (cahier PF-A6).
#
# Les classes de l'appli et des moteurs gardent déjà leurs noms (proguard-rules.pro) ; ce script
# rend aussi lisibles les bibliothèques (OkHttp, Compose, coroutines…) que R8 a renommées.
#
# 1. Le rapport indique « publiée, optimisée R8 (correspondance : build N) ».
# 2. Télécharger l'artefact « r8-correspondance » de l'exécution de « Compilation et tests »
#    dont le versionCode vaut N (versionCode = 1000 + numéro d'exécution).
# 3. scripts/retrace.sh <dossier ou mapping.txt de l'artefact> <rapport.txt>  → pile lisible.
set -euo pipefail
if [ $# -lt 2 ]; then
  echo "Usage : $0 <mapping.txt ou dossier de l'artefact r8-correspondance> <rapport de plantage>" >&2
  exit 2
fi
mapping=$1
[ -d "$mapping" ] && mapping=$(find "$mapping" -name mapping.txt | head -1)
if [ ! -f "${mapping:-}" ]; then
  echo "mapping.txt introuvable" >&2
  exit 2
fi
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
outil=$(ls "$sdk"/cmdline-tools/*/bin/retrace 2>/dev/null | sort | tail -1 || true)
if [ -z "$outil" ]; then
  echo "Outil retrace introuvable : installer les « Android SDK Command-line Tools » (ANDROID_HOME=$sdk)" >&2
  exit 2
fi
exec "$outil" "$mapping" "$2"
