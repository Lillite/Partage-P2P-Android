#!/usr/bin/env bash
# Lance une commande de compilation dans l'environnement figé (reproductible/Dockerfile).
#   reproductible/compiler.sh <commande…>        ex. : reproductible/compiler.sh ./gradlew :app:assembleDebug
# Le dépôt est toujours monté sur /src (le chemin de la machine ne compte donc jamais) ; la commande
# tourne sous l'utilisateur courant. Variables transmises si présentes : GITHUB_RUN_NUMBER,
# PARTAGE_RELAIS_URL, SOURCE_DATE_EPOCH, JOBS, PARTAGE_KEYSTORE (fichier monté en lecture seule),
# PARTAGE_KEYSTORE_PASSWORD, PARTAGE_KEY_ALIAS.
# Caches (hors du dépôt) : PARTAGE_REPRO_SDK (composants Android, défaut ~/.cache/partage-repro/sdk),
# PARTAGE_REPRO_GRADLE (défaut : dossier neuf à chaque appel, donc sans cache).
set -euo pipefail
ici=$(cd "$(dirname "$0")" && pwd)
depot=$(dirname "$ici")
[ $# -gt 0 ] || { echo "usage : $0 <commande…>" >&2; exit 2; }
command -v docker >/dev/null || { echo "Docker est nécessaire (https://docs.docker.com/engine/install/)." >&2; exit 2; }

# Image construite depuis le Dockerfile ; son nom porte l'empreinte du Dockerfile et des fichiers
# qu'il copie (tri-dossiers.c, #332).
etiquette=$(cat "$ici/Dockerfile" "$ici/tri-dossiers.c" | sha256sum | cut -c1-16)
image="partage-repro:$etiquette"
# PARTAGE_REPRO_IMAGES (facultatif) : dossier où l'image construite est gardée (docker save) ;
# la CI le met en cache, ce qui évite de redemander les paquets figés à snapshot.ubuntu.com
# (parfois indisponible quelques minutes) tant que le Dockerfile ne change pas.
archive=${PARTAGE_REPRO_IMAGES:+$PARTAGE_REPRO_IMAGES/partage-repro-$etiquette.tar.gz}
if ! docker image inspect "$image" >/dev/null 2>&1 && [ -n "$archive" ] && [ -s "$archive" ]; then
  echo "Environnement figé repris du cache ($archive)."
  gunzip -c "$archive" | docker load >/dev/null || rm -f "$archive"
fi
if ! docker image inspect "$image" >/dev/null 2>&1; then
  echo "Construction de l'environnement figé ($image)…"
  for essai in 1 2 3 4 5; do
    docker build -t "$image" -f "$ici/Dockerfile" "$ici" && break
    [ "$essai" = 5 ] && { echo "Construction impossible après 5 essais." >&2; exit 1; }
    sleep $((essai * 60))
  done
  if [ -n "$archive" ]; then
    mkdir -p "$PARTAGE_REPRO_IMAGES"
    rm -f "$PARTAGE_REPRO_IMAGES"/partage-repro-*.tar.gz
    docker save "$image" | gzip -1 > "$archive.part" && mv "$archive.part" "$archive"
  fi
fi

sdk=${PARTAGE_REPRO_SDK:-$HOME/.cache/partage-repro/sdk}
mkdir -p "$sdk/licenses"
# Licences du SDK Android (texte : https://developer.android.com/studio/terms) acceptées par
# l'utilisateur de ce script, comme le fait l'installation d'Android Studio.
printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\nd56f5187479451eabf01fb78af6dfcb131a6481e\n' > "$sdk/licenses/android-sdk-license"
gradle_home=${PARTAGE_REPRO_GRADLE:-$(mktemp -d "${RUNNER_TEMP:-/tmp}/gradle-repro.XXXXXX")}
mkdir -p "$gradle_home"
travail=$(mktemp -d "${RUNNER_TEMP:-/tmp}/repro-home.XXXXXX")

args=(--rm -i --network host --user "$(id -u):$(id -g)" -w /src
  -v "$depot:/src" -v "$sdk:/sdk" -v "$gradle_home:/gradle" -v "$travail:/home/compil"
  -e HOME=/home/compil -e GRADLE_USER_HOME=/gradle -e ANDROID_HOME=/sdk -e ANDROID_SDK_ROOT=/sdk
  -e TZ=UTC -e LANG=C.UTF-8 -e LC_ALL=C.UTF-8 -e CI=true)
for v in GITHUB_RUN_NUMBER PARTAGE_RELAIS_URL SOURCE_DATE_EPOCH JOBS PARTAGE_KEYSTORE_PASSWORD PARTAGE_KEY_ALIAS; do
  [ -n "${!v:-}" ] && args+=(-e "$v")
done
if [ -n "${PARTAGE_KEYSTORE:-}" ] && [ -f "$PARTAGE_KEYSTORE" ]; then
  args+=(-v "$PARTAGE_KEYSTORE:/cle/partage.p12:ro" -e PARTAGE_KEYSTORE=/cle/partage.p12)
fi
# Composants Android aux versions exactes du projet, installés une fois dans le cache (3 essais :
# un téléchargement coupé de Google arrive parfois).
ndk=$(sed -n 's/^ *ndkVersion *= *"\([0-9.]*\)".*/\1/p' "$depot/extension-rar/build.gradle.kts")
cmake=$(sed -n 's/^ *version *= *"\([0-9.]*\)".*/\1/p' "$depot/extension-rar/build.gradle.kts" | head -1)
preparer="set -e; for p in ${ndk:+\"ndk;$ndk\"} ${cmake:+\"cmake;$cmake\"}; do
  n=\$(echo \"\$p\" | tr ';' '/'); [ -f /sdk/\$n/source.properties ] && continue
  for e in 1 2 3; do yes 2>/dev/null | sdkmanager --sdk_root=/sdk --install \"\$p\" >/tmp/sdk.log 2>&1 && [ -f /sdk/\$n/source.properties ] && break
    tail -5 /tmp/sdk.log; rm -rf /sdk/\$n; sleep \$((e*20)); done
  [ -f /sdk/\$n/source.properties ] || { echo \"Composant \$p impossible à installer\" >&2; exit 1; }
done"
docker run "${args[@]}" "$image" bash -c "$preparer"
status=0
# PARTAGE_REPRO_UMASK (passe 2 de la double compilation) : masque de droits appliqué dans le conteneur.
if [ -n "${PARTAGE_REPRO_UMASK:-}" ]; then
  case "$PARTAGE_REPRO_UMASK" in *[!0-7]*) echo "PARTAGE_REPRO_UMASK invalide : $PARTAGE_REPRO_UMASK" >&2; exit 2 ;; esac
  docker run "${args[@]}" "$image" bash -c 'umask "$0"; exec "$@"' "$PARTAGE_REPRO_UMASK" "$@" || status=$?
else
  docker run "${args[@]}" "$image" "$@" || status=$?
fi
rm -rf "$travail"
[ -n "${PARTAGE_REPRO_GRADLE:-}" ] || rm -rf "$gradle_home"
exit $status
