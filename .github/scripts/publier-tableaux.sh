#!/usr/bin/env bash
# Ajoute une exécution à un tableau public (branche de données « tableaux ») et la pousse.
#   publier-tableaux.sh <interop|performances|reproductible> [arguments de tableaux.py…]
#   publier-tableaux.sh vitrine <dossier préparé et vérifié par vitrine.py> (captures et vidéo du site)
# Sans GH_TOKEN ou avec TABLEAUX_LECTURE_SEULE=1 (PR) : calcule et affiche seulement, n'écrit rien.
# Poussée sans jamais forcer : en cas de course avec un autre robot, on repart de la dernière
# version de la branche et on refait l'ajout (5 essais). L'historique n'est jamais réécrit.
# Sortie : résumé dans $GITHUB_STEP_SUMMARY, régression éventuelle dans $RUNNER_TEMP/regression-<tableau>.txt.
set -euo pipefail
tableau=${1:?tableau : interop, performances ou reproductible}
shift
case "$tableau" in interop|performances|reproductible|vitrine) ;; *) echo "tableau inconnu : $tableau" >&2; exit 2 ;; esac
ici=$(cd "$(dirname "$0")" && pwd)
tmp=${RUNNER_TEMP:-/tmp}
dossier=$(mktemp -d "$tmp/tableaux.XXXXXX")
depot=${GITHUB_REPOSITORY:?GITHUB_REPOSITORY manquant}
url="${GITHUB_SERVER_URL:-https://github.com}/$depot.git"
resume="$tmp/resume-$tableau.md"
rm -f "$tmp/regression-$tableau.txt"

git_() { # git avec le jeton en en-tête (jamais dans l'URL ni dans la config du disque)
  if [ -n "${GH_TOKEN:-}" ]; then
    git -c "http.extraheader=AUTHORIZATION: basic $(printf 'x-access-token:%s' "$GH_TOKEN" | base64 -w0)" -C "$dossier" "$@"
  else
    git -C "$dossier" "$@"
  fi
}

preparer() {
  rm -rf "$dossier" && mkdir -p "$dossier"
  git -C "$dossier" init -q
  git -C "$dossier" config user.name "github-actions[bot]"
  git -C "$dossier" config user.email "41898282+github-actions[bot]@users.noreply.github.com"
  if git_ fetch -q --depth 1 "$url" tableaux 2>/dev/null; then
    git -C "$dossier" checkout -q -B tableaux FETCH_HEAD
  else
    echo "Branche « tableaux » absente : elle sera créée (sans historique de code)."
    git -C "$dossier" checkout -q --orphan tableaux
  fi
  # regression.txt sert au robot, il n'est jamais publié.
  grep -qx 'regression.txt' "$dossier/.gitignore" 2>/dev/null || echo 'regression.txt' >> "$dossier/.gitignore"
}

mettre_a_jour() {
  if [ "$tableau" = vitrine ]; then
    # Le dossier vitrine/ est remplacé en entier (les anciennes captures ne s'accumulent pas dans
    # l'arbre ; l'historique de la branche, lui, n'est jamais réécrit).
    local source=${1:?dossier de la vitrine}
    python3 -I "$ici/vitrine.py" verifier --dossier "$source" > "$resume"
    if [ "${TABLEAUX_LECTURE_SEULE:-0}" != 1 ]; then
      rm -rf "${dossier:?}/vitrine"
      cp -R "$source" "$dossier/vitrine"
    fi
    return
  fi
  local ecrire=()
  [ "${TABLEAUX_LECTURE_SEULE:-0}" = 1 ] || ecrire=(--ecrire)
  python3 -I "$ici/tableaux.py" "$tableau" --donnees "$dossier" "${ecrire[@]}" "$@" > "$resume"
  python3 -I "$ici/tableaux.py" site --donnees "$dossier" --sortie "$tmp/site-$tableau" >/dev/null
}

preparer
if [ "${TABLEAUX_LECTURE_SEULE:-0}" = 1 ] || [ -z "${GH_TOKEN:-}" ]; then
  TABLEAUX_LECTURE_SEULE=1 mettre_a_jour "$@"
  cat "$resume"
  [ -n "${GITHUB_STEP_SUMMARY:-}" ] && { cat "$resume"; echo; echo "_Lecture seule : rien n'est publié depuis une PR._"; } >> "$GITHUB_STEP_SUMMARY"
  exit 0
fi

for essai in 1 2 3 4 5; do
  [ "$essai" = 1 ] || preparer
  mettre_a_jour "$@"
  git -C "$dossier" add -A
  if git -C "$dossier" diff --cached --quiet; then
    echo "Rien de nouveau à publier."
    break
  fi
  git -C "$dossier" commit -q -m "Tableau $tableau : ${GITHUB_RUN_ID:-local} (${GITHUB_SHA:0:10})"
  if git_ push -q "$url" HEAD:refs/heads/tableaux; then
    echo "Publié dans la branche tableaux (essai $essai)."
    break
  fi
  [ "$essai" = 5 ] && { echo "::error::Impossible de pousser la branche tableaux après 5 essais."; exit 1; }
  echo "Course avec un autre robot : nouvel essai depuis la dernière version ($essai/5)."
  sleep $((essai * 7))
done
cat "$resume"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$resume" >> "$GITHUB_STEP_SUMMARY"
if [ -f "$dossier/$tableau/regression.txt" ]; then
  cp "$dossier/$tableau/regression.txt" "$tmp/regression-$tableau.txt"
fi
exit 0
