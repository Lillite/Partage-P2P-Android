# shellcheck shell=bash disable=SC2154  # chargé par candidate-emulateur.sh
# Fichier eMule reçu d'un vrai aMule : écritures ratées (0 octet libre), appli tuée, place libérée, reprise.
# Le fichier annoncé terminé doit être celui d'aMule, octet pour octet.
amule_partage() { # fichier de $sortie/partage ; écrit le lien eMule, avec l'adresse de la machine comme source
  local conf="$sortie/amule" h="" mdp ec=14712 port=14662
  mkdir -p "$conf" "$sortie/amule-temp"; mdp=$(printf essai | md5sum | cut -d' ' -f1)
  cat > "$conf/amule.conf" <<A
[eMule]
Nick=essai
Port=$port
UDPPort=14672
UDPEnable=1
NewVersionCheck=0
SeeShare=2
GeoIPEnabled=0
Ed2kServersUrl=
KadNodesUrl=
Autoconnect=0
Reconnect=0
ConnectToED2K=1
ConnectToKad=0
TempDir=$PWD/$sortie/amule-temp
IncomingDir=$PWD/$sortie/partage
FilterLanIPs=0
IPFilterClients=0
IPFilterServers=0
ParanoidFiltering=0
IPFilterAutoLoad=0
UPnPEnabled=0
MaxUpload=2500
MaxDownload=0
UploadCapacity=100000
DownloadCapacity=100000
SlotAllocation=2500
[ExternalConnect]
AcceptExternalConnections=1
ECAddress=127.0.0.1
ECPort=$ec
ECPassword=$mdp
[WebServer]
Enabled=0
A
  amuled -c "$PWD/$conf" -o > "$sortie/amuled.txt" 2>&1 &
  for _ in $(seq 60); do
    h=$(amulecmd -h 127.0.0.1 -p $ec -P essai -c "show shared" 2>/dev/null | grep -F "$1" | grep -oiE '[0-9a-f]{32}' | head -1 | tr 'A-F' 'a-f')
    [ -n "$h" ] && break; sleep 2
  done
  [ -n "$h" ] || { echec "aMule n'a pas partagé $1"; tail -20 "$sortie/amuled.txt"; return 1; }
  md4=$h
  printf 'ed2k://|file|%s|%s|%s|/|sources,%s:%s|/' "$1" "$(stat -c %s "$sortie/partage/$1")" "$h" "$(hostname -I | cut -d' ' -f1)" "$port" > "$sortie/partage/$1.magnet"
  echo "Partagé par aMule : $(cat "$sortie/partage/$1.magnet")"
}
fini() { adb shell "cat /data/data/$pkg/files/ed2k/downloads/$md4.properties 2>/dev/null" < /dev/null | tr -d '\r' | grep -qE '^finishedAt=[1-9]'; }
verdict() { # étape ; 1 tant que le fichier n'est pas annoncé terminé
  fini || return 1
  adb shell "sync; echo 3 > /proc/sys/vm/drop_caches" < /dev/null
  identique "$recu" && echo "ok : annoncé terminé, identique à l'original ($1)" || echec "FICHIER ABÎMÉ ANNONCÉ TERMINÉ ($1)"
}
ratees() { { adb logcat -d; adb exec-out "cat /data/data/$pkg/files/journal/* 2>/dev/null" < /dev/null; } | grep -a "Erreur d'écriture pour" | sort -u | wc -l; }

reception() {
  recu=essai-emule.bin
  head -c 400M /dev/urandom > "$sortie/partage/$recu"
  amule_partage "$recu" || return
  preparer || return
  demander "$recu" || return
  local tour but avant vues=0
  for tour in 1 2 3 4; do
    but=$((tour * 50000)); avant=$(ratees)
    for _ in $(seq 300); do [ "$(octets)" -ge $but ] && break; sleep 1; done
    echo "== Tour $tour : $(octets) Ko reçus"
    [ "$(octets)" -ge $but ] || { echec "Le transfert eMule n'avance pas (tour $tour)"; adb logcat -d | grep -i "emule" | tail -20; return; }
    # d'un coup, pour que les écritures échouent avant la pause « stockage presque plein »
    adb shell "l=\$(df -k /data | tail -1 | tr -s ' ' | cut -d' ' -f4); fallocate -l \$((l - 2000))K /data/local/tmp/plein; dd if=/dev/zero of=/data/local/tmp/plein1 bs=4096 2>/dev/null; df -k /data | tail -1" < /dev/null
    sleep $((tour * 6)); vivante "écritures refusées, tour $tour"
    [ "$(ratees)" -gt "$avant" ] && { vues=$((vues + 1)); echo "ok : écriture ratée vue"; }
    verdict "stockage plein, tour $tour" && echec "Terminé avant la fin du transfert"
    # tour 3 : la place revient sans que l'appli s'arrête
    [ $tour = 3 ] || { adb shell "kill -9 \$(pidof $pkg)" < /dev/null; sleep 2; }
    adb shell "rm -f /data/local/tmp/plein*" < /dev/null
    [ $tour = 3 ] || ouvrir
  done
  [ $vues -gt 0 ] || echec "Aucune écriture n'a échoué : l'essai ne prouve rien"
  for _ in $(seq 180); do verdict "à la fin" && break; sleep 5; done
  fini || { echec "Le téléchargement eMule ne reprend pas ($(octets) Ko)"; adb shell "cat /data/data/$pkg/files/ed2k/downloads/$md4.properties" < /dev/null; adb logcat -d | grep -a "Ed2k\|eMule" | tail -40; }
  vivante "reprise eMule"
  # une fois encore après une relance : rien ne doit avoir changé
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; ouvrir; sleep 20; verdict "après une relance"
}
