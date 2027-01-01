#!/usr/bin/env bash
# Vérifie qu'une release de Partage P2P est reproductible (cahier RP-7) : recompile ses APK depuis
# le code source, dans l'environnement figé, et les compare au bit près aux APK publiés, signature
# mise à part. Voir docs/REPRODUCTIBLE.md.
#
#   scripts/verifier-reproductible.sh <étiquette> [--depot propriétaire/nom] [--json résultat.json] [--travail dossier]
#                                     [--mapping-publie mapping.txt]
#   ex. : scripts/verifier-reproductible.sh v1.0.0-alpha1-build.00500
#
# Il faut : Docker, git, curl, python3, unzip, ~25 Go de disque, 1 à 3 heures (le moteur natif est
# recompilé pour les 3 processeurs). Rien n'est installé sur la machine : tout se passe dans Docker.
# Code de sortie : 0 si tout est identique, 1 sinon, 2 en cas d'erreur.
#
# Quand une version optimisée (R8) diffère, .github/scripts/diagnostic-dex.py dit quelles classes des
# dex changent (ticket #366) ; avec --mapping-publie (le mapping.txt de R8 de la compilation publiée),
# il compare aussi les noms raccourcis choisis par R8 des deux côtés. Ce diagnostic ne décide rien.
#
# Ce qui vient de la release (APK, kit) n'est jamais exécuté : les scripts de comparaison sont ceux de
# ce dépôt-ci (à côté de ce script), et le kit ne peut fournir que les 5 fichiers d'entrée connus
# (catalogue des trackers, server.met, nodes.dat, et les 2 fichiers du profil de démarrage).
set -euo pipefail
# Toute commande qui échoue sans être attendue = erreur technique (2), jamais « non reproductible » (1).
trap 'echo "Erreur technique ligne $LINENO" >&2; exit 2' ERR
ici=$(cd "$(dirname "$0")/.." && pwd)
comparer="$ici/.github/scripts/comparer-apk.py"
diagnostic="$ici/.github/scripts/diagnostic-dex.py"
[ -f "$comparer" ] || { echo "comparer-apk.py introuvable à côté de ce script ($comparer)" >&2; exit 2; }
etiquette=${1:?usage : $0 <étiquette> [--depot propriétaire/nom] [--json fichier] [--travail dossier]}
shift
depot=Lillite/Partage-P2P-Android
json=""
travail=""
mapping_publie=""
while [ $# -gt 0 ]; do
  case "$1" in
    --depot) depot=$2; shift 2 ;;
    --json) json=$(realpath -m "$2"); shift 2 ;;
    --travail) travail=$2; shift 2 ;;
    --mapping-publie) mapping_publie=$(realpath -m "$2"); shift 2 ;;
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
# Seuls les fichiers d'entrée connus sont acceptés, et chacun doit avoir l'empreinte notée dans le
# manifeste : un kit ne peut ni remplacer un script de compilation ou de comparaison, ni glisser un fichier.
python3 -I - "$travail/kit" <<'PY' || { echo "Kit de reproduction refusé." >&2; exit 2; }
import hashlib, json, pathlib, sys
kit = pathlib.Path(sys.argv[1])
permis = {"core/src/main/resources/fr/lillite/partage/core/trackers/catalogue.json",
          "app/src/main/assets/server.met", "app/src/main/assets/nodes.dat",
          # PF-A15 : profil de démarrage entré dans la version optimisée publiée
          "app/src/release/generated/baselineProfiles/baseline-prof.txt",
          "app/src/release/generated/baselineProfiles/startup-prof.txt"}
attendus = json.loads((kit / "manifeste.json").read_text(encoding="utf-8")).get("fichiers", {})
racine = kit / "fichiers"
trouves = {str(f.relative_to(racine)) for f in racine.rglob("*") if f.is_file() or f.is_symlink()} if racine.is_dir() else set()
erreurs = [f"fichier non permis : {n}" for n in sorted(trouves - permis)]
erreurs += [f"fichier absent du manifeste : {n}" for n in sorted(trouves) if n not in attendus]
erreurs += [f"fichier du manifeste absent du kit : {n}" for n in sorted(set(attendus) - trouves)]
for n in sorted(trouves & permis & set(attendus)):
    f = racine / n
    if f.is_symlink() or hashlib.sha256(f.read_bytes()).hexdigest() != attendus[n]:
        erreurs.append(f"empreinte différente du manifeste : {n}")
for e in erreurs:
    print(e, file=sys.stderr)
sys.exit(1 if erreurs else 0)
PY
for f in core/src/main/resources/fr/lillite/partage/core/trackers/catalogue.json app/src/main/assets/server.met app/src/main/assets/nodes.dat \
  app/src/release/generated/baselineProfiles/baseline-prof.txt app/src/release/generated/baselineProfiles/startup-prof.txt; do
  if [ -f "$travail/kit/fichiers/$f" ]; then mkdir -p "$(dirname "$src/$f")" && cp "$travail/kit/fichiers/$f" "$src/$f"; fi
done
# PF-A15 : depuis la bascule, les noms habituels sont la version optimisée, le débogage est « -debug.apk ».
# Une release d'avant la bascule (aucun « -release.apk » dans le kit) publiait le débogage sous ces noms.
optimise=$(python3 -I -c "import json,sys; print('oui' if any(n.endswith('-release.apk') for n in json.load(open(sys.argv[1])).get('apk', {})) else 'non')" "$travail/kit/manifeste.json")

# 3. Recompilation dans l'environnement figé de ce commit (son propre reproductible/Dockerfile).
export GITHUB_RUN_NUMBER=$build PARTAGE_RELAIS_URL=$relais
export PARTAGE_REPRO_SDK=${PARTAGE_REPRO_SDK:-$travail/sdk}
for cible in android-arm64 android-arm android-x86_64; do
  echo "Moteur natif : $cible (long)…"
  "$src/reproductible/compiler.sh" native/build-native.sh "$cible"
  echo "Décodeurs FFmpeg et dav1d : $cible…"
  "$src/reproductible/compiler.sh" native/build-decodeurs.sh "$cible"
done
echo "APK…"
"$src/reproductible/compiler.sh" ./gradlew --no-daemon --no-build-cache :app:assembleDebug :extension-rar:assembleDebug :extension-python:assembleDebug
if [ "$optimise" = oui ]; then
  echo "Version optimisée (publiée)…"
  "$src/reproductible/compiler.sh" ./gradlew --no-daemon --no-build-cache :app:assembleRelease
fi

# 4. Comparaison, APK par APK.
resultat="$travail/resultat.json"
python3 -I -c "import json,sys; json.dump({'mode':'release','tag':sys.argv[1],'build':int(sys.argv[2]),'commit':sys.argv[3],'fichiers':[]}, open(sys.argv[4],'w'))" "$etiquette" "$build" "$commit" "$resultat"
mkdir -p "$src/verification"
statut=0
compares=0
diagnostic_fait=non
shopt -s nullglob
for pub in "$travail/publie/"*.apk; do
  nom=$(basename "$pub")
  case "$nom" in
    ExtensionRAR-*) ext=("$src"/extension-rar/build/outputs/apk/debug/*.apk); fait=${ext[0]:-"$src/extension-rar (aucun APK)"} ;;
    ExtensionPython-*) ext=("$src"/extension-python/build/outputs/apk/debug/*.apk); fait=${ext[0]:-"$src/extension-python (aucun APK)"} ;;
    *-arm64-v8a-debug.apk|*-armeabi-v7a-debug.apk|*-x86_64-debug.apk|*-universal-debug.apk)
      abi=${nom%-debug.apk}; for a in arm64-v8a armeabi-v7a x86_64 universal; do case "$abi" in *-"$a") abi=$a ;; esac; done
      fait="$src/app/build/outputs/apk/debug/app-${abi}-debug.apk" ;;
    *-arm64-v8a.apk|*-armeabi-v7a.apk|*-x86_64.apk|*-universal.apk)
      abi=${nom%.apk}; for a in arm64-v8a armeabi-v7a x86_64 universal; do case "$abi" in *-"$a") abi=$a ;; esac; done
      if [ "$optimise" = oui ]; then fait="$src/app/build/outputs/apk/release/app-${abi}-release.apk"
      else fait="$src/app/build/outputs/apk/debug/app-${abi}-debug.apk"; fi ;;
    *) echo "APK publié de nom inattendu : $nom (aucun APK recompilé correspondant)" >&2; exit 2 ;;
  esac
  [ -f "$fait" ] || { echo "APK recompilé absent : $fait" >&2; exit 2; }
  echo "== $nom"
  compares=$((compares + 1))
  code=0
  python3 -I "$comparer" --json "$resultat" --nom "$nom" "$pub" "$fait" || code=$?
  case $code in 0) ;; 1) statut=1 ;; *) echo "Comparaison impossible : $nom" >&2; exit 2 ;; esac
  # Preuve indépendante, au bit près : apksigcopier copie la signature publiée sur l'APK recompilé et
  # apksigner vérifie le résultat (https://github.com/obfusk/apksigcopier).
  # L'APK recompilé porte une clé de débogage jetable : on retire son bloc de signature d'abord.
  cp "$pub" "$src/verification/publie.apk"
  python3 -I "$comparer" --sans-signature "$src/verification/recompile.apk" "$fait"
  if "$src/reproductible/compiler.sh" bash -c 'export PATH=$(ls -d /sdk/build-tools/*/ | sort -V | tail -1):$PATH; apksigcopier compare --unsigned verification/publie.apk verification/recompile.apk'; then
    echo "apksigcopier : identique (signature mise à part)"; avis=oui
  else
    echo "apksigcopier : DIFFÉRENT"; statut=1; avis=non
  fi
  # Le verdict d'apksigcopier compte aussi dans le résultat publié : un fichier n'est « identique » que
  # si les deux comparaisons le disent.
  python3 -I - "$resultat" "$nom" "$avis" <<'PY'
import json, sys
chemin, nom, avis = sys.argv[1], sys.argv[2], sys.argv[3] == "oui"
data = json.load(open(chemin, encoding="utf-8"))
for f in data.get("fichiers", []):
    if f.get("nom") == nom:
        f["apksigcopier"] = avis
        if not avis:
            f["identique"] = False
            f["detail"] = ("apksigcopier : différent ; " + (f.get("detail") or "")).strip(" ;")[:1000]
json.dump(data, open(chemin, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
PY
  # Ticket #366 : une version optimisée différente est décrite classe par classe, une seule fois (les
  # APK des 4 processeurs portent les mêmes dex). Le diagnostic n'échoue jamais et ne change pas le
  # verdict ; il est coupé à 60 000 octets comme dans la double compilation.
  if [ "$avis" = non ] && [ "$diagnostic_fait" = non ] && [ "$optimise" = oui ] && [ -f "$diagnostic" ]; then
    case "$nom" in
      *-debug.apk|ExtensionRAR-*|ExtensionPython-*) ;;
      *)
        diagnostic_fait=oui
        echo "== Diagnostic des dex : $nom (publié, puis recompilé)"
        cartes=()
        recompile_mapping="$src/app/build/outputs/mapping/release/mapping.txt"
        if [ -n "$mapping_publie" ] && [ -f "$mapping_publie" ] && [ -f "$recompile_mapping" ]; then
          cartes=(--mapping "$mapping_publie" "$recompile_mapping")
        else
          echo "(mapping.txt de la compilation publiée non fourni : noms raccourcis de R8 non comparés)"
        fi
        # dexdump : celui de la machine s'il y en a un, sinon celui des outils Android de l'environnement figé.
        { ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-$PARTAGE_REPRO_SDK} timeout 900 python3 -I "$diagnostic" ${cartes[@]+"${cartes[@]}"} "$pub" "$fait" || true; } | head -c 60000 || true
        echo
        echo "(diagnostic coupé à 60 000 octets au plus)"
        ;;
    esac
  fi
done
[ "$compares" -gt 0 ] || { echo "Aucun APK comparé : la release n'a pas d'APK reconnu." >&2; exit 2; }
rm -rf "${src:?}/verification"
[ -n "$json" ] && cp "$resultat" "$json"
if [ $statut = 0 ]; then
  echo "REPRODUCTIBLE : les APK de $etiquette sont identiques au bit près, signature mise à part."
else
  echo "NON REPRODUCTIBLE : voir les différences ci-dessus (diffoscope publie.apk recompile.apk pour le détail)."
  command -v diffoscope >/dev/null && echo "diffoscope est installé : diffoscope $travail/publie/<fichier>.apk <APK recompilé>"
fi
exit $statut
