#!/usr/bin/env bash
# Lance une commande sans que sa sortie puisse créer d'annotation GitHub ni changer l'exécution.
#
# Les tests des scripts appellent des fonctions qui impriment « ::warning:: » ou « ::error:: »
# (vitrine, site, comparaisons). Lancés tels quels dans un job, ces messages de test devenaient de
# vraies annotations : une fausse erreur « Aucune capture de vitrine » sur un job vert, et des
# avertissements qui comptent dans la limite de 10 par étape (voir tests-instables.py). Ici, la
# commande tourne entre « ::stop-commands:: » et sa reprise, avec un jeton tiré au hasard
# qu'aucune sortie ne peut deviner. Le code de sortie est celui de la commande.
# Usage : sans-commandes.sh <commande> [arguments…]
set -u
[ "$#" -gt 0 ] || { echo "::error::sans-commandes.sh : aucune commande à lancer." >&2; exit 2; }
jeton="sans-commandes-$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
echo "::stop-commands::$jeton"
# stderr rejoint stdout : le runner lit les deux à part, et une ligne d'erreur lue en retard
# pourrait passer après la reprise et redevenir une annotation.
"$@" 2>&1
code=$?
echo "::$jeton::"
exit "$code"
