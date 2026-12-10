#!/usr/bin/env bash
# Vérifie qu'une release de Partage P2P est reproductible (cahier RP-7) : recompile ses APK depuis
# le code source, dans l'environnement figé, et les compare au bit près aux APK publiés, signature
# mise à part. Voir docs/REPRODUCTIBLE.md.
#
#   scripts/verifier-reproductible.sh <étiquette> [--depot propriétaire/nom] [--json résultat.json] [--travail dossier]
#   ex. : scripts/verifier-reproductible.sh v1.0.0-alpha1-build.00500
#
# Il faut : Docker, git, curl, python3, unzip, ~25 Go de disque, 1 à 3 heures (le moteur natif est
# recompilé pour les 3 processeurs). Rien n'est installé sur la machine : tout se passe dans Docker.
# Code de sortie : 0 si tout est identique, 1 sinon, 2 en cas d'erreur.
set -euo pipefail
etiquette=${1:?usage : $0 <étiquette> [--depot propriétaire/nom] [--json fichier] [--travail dossier]}
shift
depot=Lillite/Partage-P2P-Android
json=""
travail=""
while [ $# -gt 0 ]; do
  case "$1" in
    --depot) depot=$2; shift 2 ;;
    --json) json=$(realpath -m "$2"); shift 2 ;;
    --travail) travail=$2; shift 2 ;;
    *) echo "option inconnue : $1" >&2; exit 2 ;;
  esac
done
for outil in docker git curl python3 unzip; do
  command -v "$outil" >/dev/null || { echo "Outil manquant : $outil" >&2; exit 2; }
done
case "$etiquette" in *[!A-Za-z0-9._-]*) echo "Étiquette invalide : $etiquette" >&2; exit 2 ;; esac
travail=${travail:-$(mktemp -d "${TMPDIR:-/tmp}/verif-partage.XXXXXX")}
mkdir -p "$travail/publie"
echo "Dossier de travail : $travail"

# 1. Les fichiers publiés de la release (API publique de GitHub, sans compte).
api="https://api.github.com/repos/$depot/releases/tags/$etiquette"
entetes=(-H "Accept: application/vnd.github+json")
[ -n "${GH_TOKEN:-}" ] && entetes+=(-H "Authorization: Bearer $GH_TOKEN")
curl -fsSL --retry 5 "${entetes[@]}" "$api" > "$travail/release.json" || { echo "Release $etiquette introuvable dans $depot" >&2; exit 2; }
python3 -I - "$travail/release.json" > "$travail/fichiers.txt" <<'PY'
import json, sys
for a in json.load(open(sys.argv[1])).get("assets", []):
    n = a["name"]
    if n.endswith(".apk") or n.endswith("-reproduction.zip"):
        print(n + "\t" + a["browser_download_url"])
PY
grep -q -- '-reproduction.zip' "$travail/fichiers.txt" || { echo "Cette release n'a pas de kit de reproduction (publiée avant la mise en place des compilations reproductibles)." >&2; exit 2; }
while IFS=$'\t' read -r nom url; do
  case "$nom" in */*|..*) echo "Nom de fichier refusé : $nom" >&2; exit 2 ;; esac
  echo "Téléchargement : $nom"
  curl -fsSL --retry 5 -o "$travail/publie/$nom" "$url"
done < "$travail/fichiers.txt"
mkdir -p "$travail/kit"
unzip -q -o "$travail/publie/"*-reproduction.zip -d "$travail/kit"
lire() { python3 -I -c "import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])" "$travail/kit/manifeste.json" "$1"; }
commit=$(lire commit); build=$(lire build); relais=$(lire relais)
case "$commit" in *[!0-9a-f]*|"") echo "Commit invalide dans le kit" >&2; exit 2 ;; esac
echo "Commit $commit, build $build"

# 2. Le code source de ce commit, avec les fichiers d'entrée du kit.
src="$travail/source"
if [ ! -d "$src/.git" ]; then
  git clone -q --filter=blob:none "https://github.com/$depot.git" "$src"
fi
git -C "$src" fetch -q origin "$commit" 2>/dev/null || true
git -C "$src" checkout -q --force "$commit"
git -C "$src" submodule update --init --recursive -q 2>/dev/null || true
(cd "$travail/kit/fichiers" && find . -type f -print0) | while IFS= read -r -d '' f; do
  case "$f" in *..*) echo "Chemin refusé dans le kit : $f" >&2; exit 2 ;; esac
  mkdir -p "$src/$(dirname "$f")" && cp "$travail/kit/fichiers/$f" "$src/$f"
done

# 3. Recompilation dans l'environnement figé de ce commit (son propre reproductible/Dockerfile).
export GITHUB_RUN_NUMBER=$build PARTAGE_RELAIS_URL=$relais
export PARTAGE_REPRO_SDK=${PARTAGE_REPRO_SDK:-$travail/sdk}
for cible in android-arm64 android-arm android-x86_64; do
  echo "Moteur natif : $cible (long)…"
  "$src/reproductible/compiler.sh" native/build-native.sh "$cible"
done
echo "APK…"
"$src/reproductible/compiler.sh" ./gradlew --no-daemon --no-build-cache :app:assembleDebug :extension-rar:assembleDebug

# 4. Comparaison, APK par APK.
resultat="$travail/resultat.json"
python3 -I -c "import json,sys; json.dump({'mode':'release','tag':sys.argv[1],'build':int(sys.argv[2]),'commit':sys.argv[3],'fichiers':[]}, open(sys.argv[4],'w'))" "$etiquette" "$build" "$commit" "$resultat"
mkdir -p "$src/verification"
statut=0
for pub in "$travail/publie/"*.apk; do
  nom=$(basename "$pub")
  case "$nom" in
    ExtensionRAR-*) fait=$(ls "$src"/extension-rar/build/outputs/apk/debug/*.apk | head -1) ;;
    *-arm64-v8a.apk) fait="$src/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk" ;;
    *-armeabi-v7a.apk) fait="$src/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk" ;;
    *-x86_64.apk) fait="$src/app/build/outputs/apk/debug/app-x86_64-debug.apk" ;;
    *-universal.apk) fait="$src/app/build/outputs/apk/debug/app-universal-debug.apk" ;;
    *) continue ;;
  esac
  echo "== $nom"
  python3 -I "$src/.github/scripts/comparer-apk.py" --json "$resultat" --nom "$nom" "$pub" "$fait" || statut=1
  # Preuve indépendante, au bit près : apksigcopier copie la signature publiée sur l'APK recompilé et
  # apksigner vérifie le résultat (https://github.com/obfusk/apksigcopier).
  # L'APK recompilé porte une clé de débogage jetable : on retire son bloc de signature d'abord.
  cp "$pub" "$src/verification/publie.apk"
  python3 -I "$src/.github/scripts/comparer-apk.py" --sans-signature "$src/verification/recompile.apk" "$fait"
  if "$src/reproductible/compiler.sh" bash -c 'export PATH=$(ls -d /sdk/build-tools/*/ | sort -V | tail -1):$PATH; apksigcopier compare --unsigned verification/publie.apk verification/recompile.apk'; then
    echo "apksigcopier : identique (signature mise à part)"
  else
    echo "apksigcopier : DIFFÉRENT"; statut=1
  fi
done
rm -rf "$src/verification"
[ -n "$json" ] && cp "$resultat" "$json"
if [ $statut = 0 ]; then
  echo "REPRODUCTIBLE : les APK de $etiquette sont identiques au bit près, signature mise à part."
else
  echo "NON REPRODUCTIBLE : voir les différences ci-dessus (diffoscope publie.apk recompile.apk pour le détail)."
  command -v diffoscope >/dev/null && echo "diffoscope est installé : diffoscope $travail/publie/<fichier>.apk <APK recompilé>"
fi
exit $statut
