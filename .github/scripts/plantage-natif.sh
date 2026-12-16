#!/usr/bin/env bash
# Rend lisible un plantage natif de la JVM des tests (tickets #110, #114) : pour chaque rapport
# hs_err_pid*.log, écrit le début du rapport (signal, fil fautif, piles natives et Java), puis
# traduit chaque adresse « libtorrent4j.so+0x… » en fonction, fichier et ligne de libtorrent
# quand les symboles du moteur (native/out/*/libtorrent4j.so.debug, artefact
# « symboles-linux-x86_64 ») sont là. Lecture seule ; ne fait jamais échouer l'étape.
# Usage : .github/scripts/plantage-natif.sh [dossier racine, défaut .]
set -uo pipefail
racine=${1:-.}
# Les tests JVM tournent avec le moteur linux-x86_64 : ses symboles d'abord (jamais ceux d'un ABI
# Android par hasard de l'ordre de find).
symboles=$racine/native/out/linux-x86_64/libtorrent4j.so.debug
[ -f "$symboles" ] || symboles=$(find "$racine/native/out" -path '*linux-x86_64*' -name 'libtorrent4j.so.debug' -type f 2>/dev/null | head -1)
trouve=0
while IFS= read -r -d '' rapport; do
  trouve=1
  echo "::group::Plantage natif : $rapport"
  head -200 "$rapport"
  echo "::endgroup::"
  adresses=$(grep -oE 'libtorrent4j\.so\+0x[0-9a-f]+' "$rapport" | sed 's/.*+//' | awk '!vu[$0]++')
  [ -n "$adresses" ] || continue
  if [ -z "$symboles" ] || ! command -v addr2line >/dev/null; then
    echo "Adresses dans libtorrent4j.so (symboles absents, à traduire à la main) : $(echo $adresses)"
    continue
  fi
  echo "Adresses de libtorrent4j.so traduites avec $symboles (dans l'ordre du rapport ; hors"
  echo "premier cadre, ce sont des adresses de retour : la ligne indiquée peut suivre l'appel) :"
  # Un seul appel : addr2line ne charge qu'une fois les symboles (gros fichier).
  # shellcheck disable=SC2086
  timeout 300 addr2line -a -f -C -i -e "$symboles" $adresses 2>/dev/null | sed 's/^/  /' \
    || echo "  (traduction impossible : $(echo $adresses))"
done < <(find "$racine" -name 'hs_err_pid*.log' -not -path '*/.gradle/*' -print0 2>/dev/null)
[ "$trouve" = 1 ] || echo "Aucun rapport de plantage natif (hs_err_pid*.log)."
exit 0
