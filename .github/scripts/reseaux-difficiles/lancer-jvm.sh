#!/usr/bin/env bash
# Job JVM du robot « réseaux difficiles » (cahier RD) : monte le laboratoire, y lance le DNS
# menteur, le DNS chiffré simulé et le portail, puis les tests RD de l'appli DANS l'espace de
# noms rd-appli (seul réseau visible : le laboratoire). Échoue si un test RD est ignoré ou absent.
#   lancer-jvm.sh <tâche gradle> <motif des classes> <dossier des résultats JUnit>
set -euo pipefail
tache=${1:?tâche}; motif=${2:?motif}; resultats=${3:?dossier des résultats}
ici=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
etat=$(mktemp -d)
mode="$etat/mode-dns"
echo normal > "$mode"
chmod 666 "$mode"

nettoyer() {
  for p in "$etat"/*.pid; do [ -f "$p" ] && sudo kill "$(cat "$p")" 2>/dev/null || true; done
  "$ici/labo.sh" descendre || true
  sudo rm -rf "/etc/netns/rd-appli"
  rm -rf "${etat:?}/"
}
trap nettoyer EXIT

"$ici/labo.sh" monter
# ip netns exec monte ce fichier sur /etc/resolv.conf de l'espace de noms : le système de l'appli
# interroge le DNS menteur, et rien d'autre.
sudo mkdir -p /etc/netns/rd-appli
printf 'nameserver 203.0.113.53\noptions timeout:1 attempts:1\n' | sudo tee /etc/netns/rd-appli/resolv.conf >/dev/null

demarrer() {  # nom, commande…
  local nom=$1; shift
  # shellcheck disable=SC2024  # journal écrit par le robot lui-même, voulu
  sudo ip netns exec rd-monde "$@" > "$etat/$nom.log" 2>&1 &
  echo $! > "$etat/$nom.pid"
}
demarrer dns python3 -I "$ici/dns_menteur.py" --adresse 203.0.113.53 --port 53 --mode-fichier "$mode"
demarrer doh python3 -I "$ici/doh.py" --adresse 203.0.113.53 --port 8053
# Autorité du laboratoire, lue par les seuls tests RD (PARTAGE_LABO_CA) ; rien n'est installé.
"$ici/certificats.sh" "$etat/certs"
chmod 644 "$etat/certs/ca.pem"
demarrer portail python3 -I "$ici/portail.py" --adresse 203.0.113.10 --port 80 --port-tls 443 \
  --cert-site "$etat/certs/site.pem" --cert-portail "$etat/certs/portail.pem"
# RD-2 : le serveur où le fournisseur envoie les noms bloqués ; un portail jamais ouvert, avec un
# certificat qui n'est pas celui du site.
demarrer blocage python3 -I "$ici/portail.py" --adresse 203.0.113.66 --port 80 --port-tls 443 \
  --cert-site "$etat/certs/portail.pem" --cert-portail "$etat/certs/portail.pem"
sleep 2

# Contrôle inverse : le laboratoire ment vraiment avant de lancer les tests.
echo boucle > "$mode"
r=$(sudo ip netns exec rd-appli getent ahostsv4 controle.exemple | awk 'NR==1{print $1}')
[ "$r" = 127.0.0.1 ] || { echo "::error::le DNS menteur ne ment pas (« $r ») : laboratoire invalide"; exit 1; }
echo normal > "$mode"

# Dépendances déjà en cache (étape précédente du robot) : rien n'est téléchargé d'ici. --rerun :
# la variable du laboratoire n'est pas une entrée de Gradle, un résultat ancien (tests ignorés) ne
# doit jamais resservir.
sudo --preserve-env=JAVA_HOME,GRADLE_USER_HOME ip netns exec rd-appli \
  sudo -u "$USER" --preserve-env=JAVA_HOME,GRADLE_USER_HOME env PARTAGE_LABO_MODE="$mode" PARTAGE_LABO_CA="$etat/certs/ca.pem" PARTAGE_LABO_COMMANDE="$ici/labo.sh" \
  ./gradlew --offline --no-daemon "$tache" --rerun --tests "$motif"

python3 -I "$ici/../verifier-tests-joues.py" "$resultats" "$motif"
