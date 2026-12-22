#!/usr/bin/env bash
# Case « Exécution du test » en échec pour un job d'interopérabilité tombé sans aucun résultat
# (installation, image, JVM), pour que ses cases ne disparaissent pas du tableau en silence.
#
#   interop-sans-resultat.sh <dossier> <job> <résultat du job> <réseau> <client>
#
# Un résultat, c'est une case écrite (*.case.json) ou un rapport JUnit (*.xml sous un dossier junit/),
# cherchés à toute profondeur : upload-artifact range les fichiers sous l'ancêtre commun de ses
# chemins, donc un artefact à plusieurs chemins (résultats + journaux) les met dans resultats/junit/.
# Les chercher seulement dans <dossier>/junit faisait ajouter chaque nuit une fausse case en échec
# à eMuleAI alors que son test réussissait (#165).
set -euo pipefail

d=$1 job=$2 resultat=$3 reseau=$4 client=$5
if [ -d "$d" ] && find "$d" \( -name '*.case.json' -o \( -path '*/junit/*' -name '*.xml' \) \) -type f -print -quit | grep -q .; then
  exit 0
fi
mkdir -p "$d"
python3 -I -c 'import json,sys; json.dump({"reseau": sys.argv[1], "client": sys.argv[2], "scenario": "execution", "libelle": "Exécution du test", "statut": "echec", "message": "Le job " + sys.argv[3] + " terminé (" + sys.argv[4] + ") sans aucun résultat."}, open(sys.argv[5], "w"), ensure_ascii=False)' \
  "$reseau" "$client" "$job" "$resultat" "$d/execution.case.json"
echo "::warning::Aucun résultat pour $job ($resultat) : case « Exécution du test » en échec."
