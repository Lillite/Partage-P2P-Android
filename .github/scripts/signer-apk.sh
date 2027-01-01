#!/usr/bin/env bash
# Signe des APK déjà compilés avec la clé de l'appli, dans un job qui n'exécute aucun outil de compilation
# (build.yml, job « signature ») : ni Gradle, ni plugin, ni bibliothèque n'y tourne à côté de la clé.
#   signer-apk.sh <dossier des APK> <dossier de sortie>
# Même arborescence en sortie. Variables : KEYSTORE_B64 et KEYSTORE_PASSWORD (secrets). Sans elles, les APK
# sont copiés tels quels (clé jetable de la compilation) et un avertissement le dit.
# Contrôles, chacun bloquant : signature valable, même certificat partout, contenu inchangé au bit près.
set -euo pipefail
ici=$(cd "$(dirname "$0")" && pwd)
[ $# -eq 2 ] || { echo "usage : $0 <dossier des APK> <dossier de sortie>" >&2; exit 2; }
entree=$1 sortie=$2
mkdir -p "$sortie"
mapfile -d '' -t apks < <(find "$entree" -type f -name '*.apk' -print0 | sort -z)
[ ${#apks[@]} -gt 0 ] || { echo "::error::Aucun APK à signer dans $entree"; exit 1; }
if [ -z "${KEYSTORE_B64:-}" ] || [ -z "${KEYSTORE_PASSWORD:-}" ]; then
  echo "::warning::Secrets PARTAGE_KEYSTORE_B64 / PARTAGE_KEYSTORE_PASSWORD absents : APK signés avec une clé jetable (ne s'installeront pas par-dessus les Releases)."
  cp -R "$entree/." "$sortie/"
  exit 0
fi
apksigner=${APKSIGNER:-$(find "${ANDROID_HOME:?}/build-tools" -mindepth 2 -maxdepth 2 -name apksigner | sort -V | tail -1)}
[ -x "$apksigner" ] || { echo "::error::apksigner introuvable"; exit 1; }
umask 077
prive=$(mktemp -d)
trap 'rm -rf "$prive"' EXIT
printf '%s' "$KEYSTORE_B64" | base64 -d > "$prive/cle.p12"
unset KEYSTORE_B64
certificat=
for apk in "${apks[@]}"; do
  signe="$sortie/${apk#"$entree"/}"
  mkdir -p "$(dirname "$signe")"
  # v2 seule, comme le plugin Android ; l'alignement est gardé, donc tout le contenu aussi
  "$apksigner" sign --ks "$prive/cle.p12" --ks-type PKCS12 --ks-key-alias partage --ks-pass env:KEYSTORE_PASSWORD \
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled false --v4-signing-enabled false \
    --alignment-preserved true --out "$signe" "$apk"
  python3 -I "$ici/comparer-apk.py" "$apk" "$signe" || { echo "::error::$(basename "$apk") : le contenu a changé à la signature"; exit 1; }
  lu=$("$apksigner" verify --print-certs "$signe" | sed -n 's/^.*Signer.*certificate SHA-256 digest: //p' | head -1)
  [ -n "$lu" ] || { echo "::error::$(basename "$apk") : signature illisible"; exit 1; }
  [ -z "$certificat" ] || [ "$certificat" = "$lu" ] || { echo "::error::$(basename "$apk") : autre certificat que les précédents"; exit 1; }
  certificat=$lu
  chmod 644 "$signe"
  echo "Signé : ${apk#"$entree"/}"
done
echo "${#apks[@]} APK signés, certificat SHA-256 $certificat"
