#!/usr/bin/env bash
# Rend lisible un plantage natif de la JVM des tests (tickets #110, #114) : pour chaque rapport
# hs_err_pid*.log, écrit le début du rapport (signal, fil fautif, piles natives et Java), puis
# traduit chaque adresse « libtorrent4j.so+0x… » en fonction, fichier et ligne de libtorrent
# quand les symboles du moteur (native/out/*/libtorrent4j.so.debug, artefact
# « symboles-linux-x86_64 ») sont là. Lecture seule ; ne fait jamais échouer l'étape.
# Usage : .github/scripts/plantage-natif.sh [dossier racine, défaut .]
set -uo pipefail
racine=${1:-.}
symboles=$(find "$racine/native/out" -name 'libtorrent4j.so.debug' -type f 2>/dev/null | head -1)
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
  echo "Adresses de libtorrent4j.so traduites avec $(basename "$symboles") (dans l'ordre du rapport) :"
  for a in $adresses; do
    echo "  $a :"
    timeout 60 addr2line -f -C -i -e "$symboles" "$a" 2>/dev/null | sed 's/^/    /' || echo "    (non traduite)"
  done
done < <(find "$racine" -name 'hs_err_pid*.log' -not -path '*/.gradle/*' -print0 2>/dev/null)
[ "$trouve" = 1 ] || echo "Aucun rapport de plantage natif (hs_err_pid*.log)."
exit 0
