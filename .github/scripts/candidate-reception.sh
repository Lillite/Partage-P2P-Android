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
MaxUpload=1200
MaxDownload=0
UploadCapacity=100000
DownloadCapacity=100000
SlotAllocation=1200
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
ratees() { { adb logcat -d; adb exec-out "cat /data/data/$pkg/files/journal/* 2>/dev/null" < /dev/null; } | grep -aE "Erreur d'écriture pour|pas encore écrit sur le stockage" | sort -u | wc -l; }

etat_emule() { adb shell "stat -c %Y.%s /data/data/$pkg/files/ed2k/resume/$md4.atp 2>/dev/null" < /dev/null | tr -d '\r'; }
rendre_source() { # appli arrêtée : aMule comme source gardée ; ni serveur ni Kad ne connaissent ce fichier
  local d=/data/data/$pkg/files/ed2k/sources
  adb shell "mkdir -p $d; chown \$(stat -c %u:%g /data/data/$pkg/files) $d; restorecon $d" < /dev/null
  printf '%s %s - 0 %s000 0 0\n' "$(hostname -I | cut -d' ' -f1)" 14662 "$(date +%s)" | verser "$d/$md4.src"
}

reception() {
  recu=essai-emule.bin
  head -c 400M /dev/urandom > "$sortie/partage/$recu"
  amule_partage "$recu" || return
  preparer || return
  adb shell am force-stop "$pkg" < /dev/null; regler partMetMinutes 5 1; regler minFreeMb 2048 0; ouvrir
  demander "$recu" || return
  local tour but etat
  for tour in 1 2 3 4; do
    but=$(($(octets) + 25000)); etat=$(etat_emule)
    # 25 Mo de plus, et l'état du téléchargement enregistré par l'appli (chaque minute). Long après un arrêt : aMule garde
    # une minute la place de l'ancienne connexion, puis renvoie ce qui n'était pas encore dans l'état.
    for _ in $(seq 300); do [ "$(octets)" -ge $but ] && [ "$(etat_emule)" != "$etat" ] && break; sleep 3; done
    echo "== Tour $tour : $(octets) Ko reçus, état $(etat_emule)"
    [ "$(octets)" -ge $but ] || { echec "Le transfert eMule n'avance pas (tour $tour)"; return; }
    # presque tout d'un coup, pour que les écritures échouent ; la pause « stockage presque plein » est éteinte
    adb shell "l=\$(df -k /data | tail -1 | tr -s ' ' | cut -d' ' -f4); fallocate -l \$((l - 40000))K /data/local/tmp/plein; dd if=/dev/zero of=/data/local/tmp/plein1 bs=65536 2>/dev/null; df -k /data | tail -1" < /dev/null
    # tours impairs : l'appli a le temps d'enregistrer son état, stockage plein ; tours pairs : tuée aussitôt
    if [ $((tour % 2)) = 1 ]; then sleep 80; else sleep 5; fi
    vivante "stockage plein, tour $tour"; echo "État : $(etat_emule)"
    verdict "stockage plein, tour $tour" && echec "Terminé avant la fin du transfert"
    # tour 3 : la place revient sans que l'appli s'arrête
    # (arrêt forcé ensuite : Android relançait l'appli aussitôt, avant que sa source lui soit rendue)
    [ $tour = 3 ] || { adb shell "kill -9 \$(pidof $pkg); am force-stop $pkg" < /dev/null; sleep 2; }
    adb shell "rm -f /data/local/tmp/plein*" < /dev/null
    [ $tour = 3 ] || { rendre_source; ouvrir; }
  done
  # comptées à la fin : stockage plein, l'appli ne peut pas l'écrire dans son journal avant d'être relancée
  echo "Écritures ratées dans les journaux : $(ratees)"
  [ "$(ratees)" -gt 0 ] || echec "Aucune écriture n'a échoué : l'essai ne prouve rien"
  for _ in $(seq 240); do verdict "à la fin" && break; sleep 5; done
  fini || { echec "Le téléchargement eMule ne reprend pas ($(octets) Ko)"; adb shell "cat /data/data/$pkg/files/ed2k/downloads/$md4.properties" < /dev/null; adb logcat -d | grep -a "Ed2k\|eMule" | tail -40; }
  vivante "reprise eMule"
  # une fois encore après une relance : rien ne doit avoir changé
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; ouvrir; sleep 20
  verdict "après une relance" || echec "Le fichier terminé ne l'est plus après une relance"
  echo "Fichier contrôlé puis reçu de nouveau en partie : $(adb exec-out "cat /data/data/$pkg/files/journal/* 2>/dev/null" < /dev/null | grep -ac "pas entier sur le stockage") fois"
  vivante "après une relance"
}
