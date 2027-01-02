#!/usr/bin/env bash
# Laboratoire « réseaux difficiles » (cahier RD) : deux espaces de noms réseau,
# « rd-appli » (l'appli sous test) et « rd-monde » (DNS, portail, sites),
# reliés par deux liens virtuels : wifi0 (10.66.1.0/24) et mobile0 (10.66.2.0/24).
# Ne crée et ne supprime que ce qui porte le préfixe rd- : rien d'autre n'est touché.
#   labo.sh monter | descendre | profil <nom> | couper <s> | trou-noir on|off
#   labo.sh bascule mobile|wifi | ipv6-sans-issue on|off | dans-appli <cmd…>
set -euo pipefail
A=rd-appli
M=rd-monde
PROFILS="$(dirname "$0")/../../../config/reseaux-difficiles.txt"

ns() { sudo ip netns exec "$@"; }

monter() {
  descendre
  # Sans veth ni netem (certains conteneurs), le laboratoire ne peut pas exister :
  # échouer clairement plutôt que de laisser passer des tests vides.
  sudo modprobe -q veth 2>/dev/null || true
  sudo modprobe -q sch_netem 2>/dev/null || true
  sudo ip netns add "$A"
  sudo ip netns add "$M"
  for l in wifi0:1 mobile0:2; do
    n=${l%%:*}; i=${l##*:}
    sudo ip link add "rd-$n" type veth peer name "rd-$n-m"
    sudo ip link set "rd-$n" netns "$A"
    sudo ip link set "rd-$n-m" netns "$M"
    ns "$A" ip addr add "10.66.$i.2/24" dev "rd-$n"
    ns "$A" ip -6 addr add "fd66:$i::2/64" dev "rd-$n" nodad
    ns "$M" ip addr add "10.66.$i.1/24" dev "rd-$n-m"
    ns "$M" ip -6 addr add "fd66:$i::1/64" dev "rd-$n-m" nodad
    ns "$A" ip link set "rd-$n" up
    ns "$M" ip link set "rd-$n-m" up
  done
  ns "$A" ip link set lo up
  ns "$M" ip link set lo up
  # Adresses « publiques » des services simulés, portées par le monde.
  ns "$M" ip addr add 203.0.113.10/32 dev lo
  ns "$M" ip addr add 203.0.113.53/32 dev lo
  ns "$M" ip addr add 203.0.113.66/32 dev lo   # serveur de blocage du fournisseur (RD-2)
  ns "$M" ip -6 addr add 2001:db8::10/128 dev lo
  ns "$A" ip route add default via 10.66.1.1 dev rd-wifi0
  ns "$A" ip -6 route add default via fd66:1::1 dev rd-wifi0
  ns "$M" sysctl -qw net.ipv4.ip_forward=1
  # Le mobile est derrière un NAT symétrique, comme chez les opérateurs.
  ns "$M" iptables -t nat -A POSTROUTING -s 10.66.2.0/24 -j MASQUERADE --random-fully 2>/dev/null || true
  echo "laboratoire monté"
}

descendre() {
  for n in "$A" "$M"; do
    if sudo ip netns list | grep -qx "$n\( (id: [0-9]*)\)\?"; then
      sudo ip netns del "$n"
    fi
  done
}

profil() {
  local nom=$1 ligne
  ligne=$(grep -E "^${nom}([[:space:]]|$)" "$PROFILS" | head -1) || { echo "::error::profil inconnu : $nom"; exit 2; }
  for d in rd-wifi0 rd-mobile0; do
    ns "$A" tc qdisc del dev "$d" root 2>/dev/null || true
    # shellcheck disable=SC2086  # les options netem sont des mots séparés voulus
    [ "$nom" = normal ] || ns "$A" tc qdisc add dev "$d" root netem ${ligne#"$nom"}
  done
  echo "profil $nom"
}

couper() {
  ns "$A" ip link set rd-wifi0 down
  sleep "$1"
  ns "$A" ip link set rd-wifi0 up
  ns "$A" ip route replace default via 10.66.1.1 dev rd-wifi0
}

trou_noir() {
  if [ "$1" = on ]; then ns "$M" iptables -I FORWARD -s 10.66.0.0/16 -j DROP; ns "$M" iptables -I INPUT -s 10.66.0.0/16 -j DROP
  else ns "$M" iptables -D FORWARD -s 10.66.0.0/16 -j DROP; ns "$M" iptables -D INPUT -s 10.66.0.0/16 -j DROP; fi
}

bascule() {
  if [ "$1" = mobile ]; then
    ns "$A" ip link set rd-wifi0 down
    ns "$A" ip route replace default via 10.66.2.1 dev rd-mobile0
    ns "$A" ip -6 route replace default via fd66:2::1 dev rd-mobile0
  else
    ns "$A" ip link set rd-wifi0 up
    ns "$A" ip route replace default via 10.66.1.1 dev rd-wifi0
    ns "$A" ip -6 route replace default via fd66:1::1 dev rd-wifi0
  fi
}

ipv6_sans_issue() {
  if [ "$1" = on ]; then ns "$M" ip6tables -I INPUT -s fd66::/16 -j DROP
  else ns "$M" ip6tables -D INPUT -s fd66::/16 -j DROP; fi
}

case "${1:-}" in
  monter) monter ;;
  descendre) descendre; echo "laboratoire démonté" ;;
  profil) profil "$2" ;;
  couper) couper "$2" ;;
  trou-noir) trou_noir "$2" ;;
  bascule) bascule "$2" ;;
  ipv6-sans-issue) ipv6_sans_issue "$2" ;;
  dans-appli) shift; ns "$A" "$@" ;;
  dans-monde) shift; ns "$M" "$@" ;;
  *) echo "usage : $0 monter|descendre|profil|couper|trou-noir|bascule|ipv6-sans-issue|dans-appli|dans-monde"; exit 2 ;;
esac
