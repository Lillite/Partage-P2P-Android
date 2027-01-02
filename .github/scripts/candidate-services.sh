# shellcheck shell=bash disable=SC2154  # chargé par candidate-emulateur.sh, qui fournit les fonctions et les variables
# VE-18 télécommande, VE-17 réseaux arrêtés puis relancés 20 fois, VE-24 redémarrage du téléphone, VE-8 sauvegarde
# complète puis restauration sur un appareil vierge, et VE-31 limite de mémoire d'Android 17.
web=http://127.0.0.1:18080
passe=Essai-1234
temoins="$sortie/temoins"

preparer() { # accueil passé, télécommande, I2P et journal détaillé allumés
  installer || return 1
  accorder; ouvrir
  toucher Passer || { echec "Assistant introuvable"; return 1; }
  sleep 20; adb shell am force-stop "$pkg" < /dev/null; sleep 2
  regler webUi false true; regler detailedLog false true; regler i2pBuiltIn false true
  adb shell "sed 's/&quot;webUiPassword&quot;:&quot;&quot;/\&quot;webUiPassword\&quot;:\&quot;$passe\&quot;/' $reglages > /data/local/tmp/r.xml && cat /data/local/tmp/r.xml > $reglages && rm /data/local/tmp/r.xml" < /dev/null
  adb shell dumpsys deviceidle whitelist "+$pkg" < /dev/null >/dev/null
  adb shell 'for i in $(ime list -s); do ime disable $i; done' < /dev/null >/dev/null 2>&1
  ouvrir
}
api() { curl -s -m 20 -b "$temoins" -c "$temoins" "$web/api/v2/$1" "${@:2}"; }
connecter() { # secondes au plus
  adb forward tcp:18080 tcp:8080 >/dev/null
  for _ in $(seq $(($1 / 3))); do
    rm -f "$temoins"
    [ "$(api auth/login --data-urlencode "password=$passe")" = Ok. ] && return 0
    sleep 3
  done
  return 1
}
etat() { # nom : état et Ko reçus
  api torrents/info | python3 -I -c '
import json, sys
try:
    print(next((t["state"] + " " + str(t["completed"] // 1024) for t in json.load(sys.stdin) if t["name"] == sys.argv[1]), "absent 0"))
except ValueError:
    print("illisible 0")' "$1"
}
attendre_etat() { # nom, expression, secondes
  for _ in $(seq $(($3 / 3))); do [[ "$(etat "$1")" =~ $2 ]] && return 0; sleep 3; done
  return 1
}
ajouter_web() { api torrents/add --form-string "urls=$(cat "$sortie/partage/$1.magnet")"; echo; }
empreinte() { api torrents/info | python3 -I -c 'import json, sys; print(next(t["hash"] for t in json.load(sys.stdin) if t["name"] == sys.argv[1]))' "$1"; }
ecoutes() { # ports ouverts par l'appli : TCP en écoute, et UDP
  local uid; uid=$(adb shell stat -c %u "/data/data/$pkg" < /dev/null | tr -d '\r')
  adb shell "cat /proc/net/tcp /proc/net/tcp6; echo udp; cat /proc/net/udp /proc/net/udp6" < /dev/null | tr -d '\r' |
    awk -v u="$uid" '/^udp/{d=1} $8==u && (d || $4=="0A") {n++} END {print n+0}'
}
service() { adb shell dumpsys activity services "$pkg" < /dev/null | grep -q 'ServiceRecord.*TransferService'; }
memoire() { adb shell dumpsys meminfo "$(processus)" < /dev/null | tr -d '\r' | awk '/TOTAL PSS:/{print $3; exit} /^ *TOTAL:/{print $2; exit}'; }

detail() { # mémoire Java et native, en Ko, le ramasse-miettes passé (SIGUSR1)
  adb shell "kill -10 $(processus)" < /dev/null; sleep 5
  adb shell dumpsys meminfo "$(processus)" < /dev/null | tr -d '\r' | awk '/Java Heap:/{j=$3} /Native Heap:/{n=$3} /TOTAL PSS:/{t=$3} /^ *TOTAL:/{if(!t)t=$2} END{print "Java " j+0 ", natif " n+0 ", total " t+0}'
}

profil_natif() { # mémoire native demandée et pas encore rendue, par bibliothèque (heapprofd)
  adb shell "cat > /data/local/tmp/profil.txt; cat /data/local/tmp/profil.txt | perfetto --background --txt -c - -o /data/misc/perfetto-traces/natif" <<P
buffers { size_kb: 131072 }
data_sources { config { name: "android.heapprofd" heapprofd_config {
  sampling_interval_bytes: 16384 process_cmdline: "$pkg" shmem_size_bytes: 33554432 block_client: true } } }
data_sources { config { name: "android.packages_list" } }
duration_ms: 3600000
data_source_stop_timeout_ms: 60000
P
}
fin_du_profil() { # les réseaux d'abord arrêtés : ce qui reste est ce qu'un arrêt ne rend pas
  adb shell am startservice -n "$pkg/.TransferService" -a arreter < /dev/null >/dev/null; sleep 45
  echo "Réseaux arrêtés : $(detail)"
  adb shell 'kill -TERM $(pidof perfetto)' < /dev/null; sleep 40
  adb pull /data/misc/perfetto-traces/natif "$sortie/natif.pftrace" < /dev/null | tail -1
}

telecommande() { # VE-18
  connecter 90 || { echec "Télécommande : connexion impossible"; api auth/login --data-urlencode "password=$passe" -i | head -5; return 1; }
  echo "ok : connexion à la télécommande, $(api app/version)"
  [ "$(curl -s -m 20 -o /dev/null -w '%{http_code}' "$web/api/v2/torrents/info")" = 403 ] || echec "La liste se lit sans mot de passe"
  [ "$(curl -s -m 20 -o /dev/null -w '%{http_code}' --data-urlencode 'password=mauvais-mot' "$web/api/v2/auth/login")" = 401 ] || echec "Un mauvais mot de passe n'est pas refusé"
  curl -s -m 20 "$web/" | grep -qi '<html' || echec "La page de la télécommande ne s'ouvre pas"
  ajouter_web service-a.bin; ajouter_web service-b.bin
  attendre_etat service-a.bin '(DL|UP) [1-9][0-9]{3,}' 180 || { echec "Torrent ajouté par la télécommande : rien reçu ($(etat service-a.bin))"; return 1; }
  local h; h=$(empreinte service-b.bin)
  api torrents/stop --data "hashes=$h" >/dev/null; attendre_etat service-b.bin '^(stopped|paused)' 30 || echec "Pause par la télécommande sans effet ($(etat service-b.bin))"
  local avant; avant=$(etat service-b.bin); sleep 15
  [ "$avant" = "$(etat service-b.bin)" ] || echec "Le torrent en pause avance encore : $avant puis $(etat service-b.bin)"
  api torrents/start --data "hashes=$h" >/dev/null; attendre_etat service-b.bin '^(downloading|forcedDL|stalledDL|metaDL)' 60 || echec "Reprise par la télécommande sans effet ($(etat service-b.bin))"
  attendre_identique service-a.bin 10 || echec "Fichier ajouté par la télécommande non reçu"
  vivante "télécommande"
}

vingt_arrets() { # VE-17 : tout arrêter, tout relancer, 20 fois
  local i avant apres debut
  debut=$(processus)
  for i in $(seq 20); do
    adb shell am startservice -n "$pkg/.TransferService" -a arreter < /dev/null >/dev/null
    for _ in $(seq 30); do [ "$(ecoutes)" = 0 ] && ! service && break; sleep 2; done
    [ "$(ecoutes)" = 0 ] || { echec "Arrêt $i : $(ecoutes) ports restent ouverts après une minute"; return 1; }
    adb shell am start-foreground-service -n "$pkg/.TransferService" < /dev/null >/dev/null
    connecter 90 || { echec "Relance $i : la télécommande ne répond plus"; return 1; }
    attendre_etat service-b.bin '^(downloading|forcedDL|stalledDL|checking|queuedDL)' 60 || { echec "Relance $i : transfert absent ou arrêté ($(etat service-b.bin))"; return 1; }
    sleep 10
    echo "relance $i : $(ecoutes) ports, $(detail), $(etat service-b.bin)"
    [ "$i" = 3 ] && { avant=$(memoire); [ "$VOIE" = arrets ] && profil_natif; }
  done
  sleep 30; detail; apres=$(memoire)
  echo "Mémoire : $avant Ko après 3 relances, $apres Ko après 20"
  [ "$apres" -gt $((avant * 13 / 10 + 20000)) ] && echec "La mémoire ne revient pas après 20 arrêts"
  [ "$(processus)" = "$debut" ] || echec "L'appli s'est arrêtée pendant les 20 relances"
  vivante "20 arrêts et relances de tous les réseaux"
  [ "$VOIE" = arrets ] && fin_du_profil
}

redemarrer() {
  adb shell sync < /dev/null; timeout 60 adb reboot; sleep 15
  timeout 300 adb wait-for-device
  .github/scripts/attendre-android.sh || return 1
  adb root >/dev/null 2>&1; adb wait-for-device; sleep 45
  adb shell wm size 720x1600 < /dev/null; adb shell wm density 280 < /dev/null  # oubliés par certains Android au redémarrage
}
telephone_redemarre() { # VE-24 : selon « Démarrer au démarrage du téléphone »
  local avant
  avant=$(etat service-b.bin); echo "Avant le redémarrage : $avant"
  [[ "$avant" == *DL* || "$avant" == downloading* ]] || echo "::warning::Le transfert n'était plus en cours au redémarrage."
  redemarrer || { echec "L'émulateur ne redémarre pas"; return 1; }
  service || echec "Après le redémarrage du téléphone, les transferts ne reprennent pas seuls"
  connecter 120 || { echec "Après le redémarrage, la télécommande ne répond pas"; return 1; }
  echo "Après le redémarrage, appli jamais ouverte : $(etat service-b.bin)"
  attendre_identique service-b.bin 30 || echec "Le transfert ne se termine pas après le redémarrage ($(etat service-b.bin))"
  vivante "téléphone redémarré pendant un transfert"
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; regler startOnBoot true false; ouvrir; sleep 10
  redemarrer || { echec "L'émulateur ne redémarre pas"; return 1; }
  service && echec "Les transferts démarrent seuls alors que le réglage est coupé"
  echo "ok : réglage de démarrage coupé, rien ne part seul"
}

page_sauvegarde() { adb shell am start -n "$pkg/.MainActivity" --ez sauvegarde true < /dev/null >/dev/null; sleep 4; for t in "Plus tard" Compris "C'est noté"; do toucher "$t" 1; done; }
ecrire() { adb shell input text "$1" < /dev/null; sleep 1; }
toucher_motif() { # expression, essais : premier élément dont le texte ou la description y répond
  local texte
  for _ in $(seq "${2:-8}"); do
    ecran && texte=$(python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
print(next((t for n in ET.parse(sys.argv[2]).iter("node") for t in (n.get("text"), n.get("content-desc")) if t and re.search(sys.argv[1], t)), ""))' "$1" "$sortie/ecran.xml")
    [ -n "${texte:-}" ] && { toucher "$texte" 2; return; }
    sleep 2
  done
  return 1
}
toucher_vraiment() { # expression : l'écran tactile de l'émulateur, en pixels de l'écran d'origine (« wm size » le change)
  local x y
  read -r x y <<< "$(python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
n = next(n for n in ET.parse(sys.argv[2]).iter("node") if re.search(sys.argv[1], n.get("text") or ""))
a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
t = [tuple(map(int, m)) for m in re.findall(r"(\d+)x(\d+)", sys.argv[3])]
(pl, ph), (l, h) = t[0], t[-1]
e = min(pl / l, ph / h)
print(round((pl - l * e) / 2 + (a + c) / 2 * e), round((ph - h * e) / 2 + (b + d) / 2 * e))' "$1" "$sortie/ecran.xml" "$(adb shell wm size < /dev/null)")"
  echo "Toucher matériel en $x $y ($(adb shell wm size < /dev/null | tr -d '\r' | tr '\n' ' '))"
  adb emu event mouse "$x" "$y" 0 1 >/dev/null; sleep 0.1; adb emu event mouse "$x" "$y" 0 0 >/dev/null; sleep 2
}
choisir_au_clavier() { # expression : flèches jusqu'à l'élément, puis Entrée
  local t
  for t in TAB DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_RIGHT DPAD_DOWN DPAD_RIGHT DPAD_DOWN DPAD_RIGHT TAB DPAD_DOWN DPAD_RIGHT; do
    adb shell input keyevent "$t" < /dev/null; sleep 1; ecran || continue
    if python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
N = list(ET.parse(sys.argv[2]).iter("node"))
n = next(n for n in N if re.search(sys.argv[1], n.get("text") or ""))
v = lambda n: list(map(int, re.findall(r"\d+", n.get("bounds"))))
a, b, c, d = v(n)
sys.exit(not any(f.get("focused") == "true" and v(f)[2] - v(f)[0] < 500 and v(f)[0] <= a and v(f)[1] <= b and v(f)[2] >= c and v(f)[3] >= d for f in N))' "$1" "$sortie/ecran.xml"; then
      echo "Élément atteint au clavier ($t)"; adb shell input keyevent ENTER < /dev/null; sleep 2; return 0
    fi
  done
  echo "Élément pas atteint au clavier"; return 1
}
identite() { adb shell "sha256sum /data/data/$pkg/files/ed2k/userhash" < /dev/null | cut -d' ' -f1; }

sauvegarde_restauree() { # VE-8
  ouvrir
  local avant apres essai
  avant=$(identite); echo "Identité eMule : ${avant:0:12}…"
  page_sauvegarde
  toucher "Mot de passe (8 caractères min.)" || { echec "Page de sauvegarde introuvable"; return 1; }
  ecrire "$passe"; toucher "Le même, encore une fois"; ecrire "$passe"
  toucher "Exporter…" || { echec "Bouton Exporter introuvable"; return 1; }
  toucher_motif '^(SAVE|Save|ENREGISTRER|Enregistrer)$' 10 || { echec "Fenêtre d'enregistrement d'Android introuvable"; return 1; }
  sleep 10
  [[ "$(textes)" == *"Sauvegarde écrite"* ]] || echec "La sauvegarde ne se dit pas écrite"
  adb shell "ls -l /sdcard/Download/*.ppsav" < /dev/null || { echec "Fichier de sauvegarde absent"; return 1; }
  installer || return 1  # appareil vierge : tout est effacé, clés du coffre d'Android comprises
  accorder; ouvrir; toucher Passer || { echec "Assistant introuvable"; return 1; }
  sleep 10
  [ "$(identite)" != "$avant" ] || echec "L'appareil n'est pas vierge : même identité eMule"
  page_sauvegarde
  toucher "Restaurer…" || { echec "Bouton Restaurer introuvable"; return 1; }
  toucher_motif 'ppsav$' 10 || { echec "Sauvegarde introuvable dans la fenêtre d'Android"; return 1; }
  # Android 11 : sa fenêtre de fichiers ne réagit pas à « input tap », sans doute parce qu'il ne se dit pas venir d'un
  # doigt. Le choix passe alors par l'écran tactile de l'émulateur, puis par le clavier.
  for essai in $(seq 6); do
    sleep 2; [[ "$(textes)" == *"Mot de passe de la sauvegarde"* ]] && break
    grep -q 'package="com[^"]*documentsui"' "$sortie/ecran.xml" || continue
    if [ "$essai" -le 3 ]; then toucher_vraiment 'ppsav$'; else choisir_au_clavier 'ppsav$'; fi
  done
  python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
n = next(n for n in ET.parse(sys.argv[1]).iter("node") if n.get("class", "").endswith("EditText"))
a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2)' "$sortie/ecran.xml" > "$sortie/xy" || { echec "Champ du mot de passe introuvable"; return 1; }
  # shellcheck disable=SC2046
  adb shell input tap $(cat "$sortie/xy") < /dev/null; sleep 1; ecrire "$passe"
  toucher Ouvrir || { echec "Bouton Ouvrir introuvable"; return 1; }
  toucher Restaurer 15 || { echec "Confirmation de la restauration introuvable"; return 1; }
  sleep 40; ouvrir
  vivante "restauration sur un appareil vierge"
  [[ "$(textes)" == *incomplète* ]] && echec "Restauration incomplète annoncée"
  apres=$(identite); [ "$apres" = "$avant" ] || echec "L'identité eMule n'est pas revenue"
  connecter 120 || { echec "Le mot de passe de la télécommande n'est pas revenu"; return 1; }
  for f in service-a.bin service-b.bin; do [[ "$(etat "$f")" == absent* ]] && echec "$f n'est pas revenu dans la liste"; done
  adb shell cat "$reglages" < /dev/null | grep -q 'detailedLog&quot;:true' || echec "Un réglage changé n'est pas revenu"
  echo "ok : identité, torrents, réglages et mot de passe revenus"
}

limite_memoire() { # VE-31 : Android 17 tient l'appli sous une limite plus basse que celle qu'il choisit
  [ "$API" -ge 37 ] || return 0
  local pid; pid=$(processus)
  adb shell am memory-limiter status < /dev/null 2>&1 | head -20
  echo "Mémoire avant la limite : $(memoire) Ko"
  adb shell am memory-limiter manual "$pid" 512MB < /dev/null 2>&1 | head -3
  adb shell "cat /proc/$pid/cgroup; cat /sys/fs/cgroup\$(cut -d: -f3 /proc/$pid/cgroup | tail -1)/memory.max /sys/fs/cgroup\$(cut -d: -f3 /proc/$pid/cgroup | tail -1)/memory.high" < /dev/null 2>&1 | tail -4
  for t in "Plus tard" Torrents eMule Flux Accueil Torrents eMule Flux Accueil; do toucher "$t" 1; sleep 5; done
  sleep 120
  echo "Mémoire sous la limite : $(memoire) Ko"
  adb logcat -d | grep "onLimitExceeded.*$pkg" | tail -3
  [ "$(processus)" = "$pid" ] || { echec "Android a arrêté l'appli sous une limite de 512 Mo"; adb shell dumpsys activity exit-info "$pkg" < /dev/null | head -25; }
  vivante "limite de mémoire de 512 Mo"
}

services() { # « sauvegarde » : sans arrêts ni redémarrages ; « arrets » : les 20 arrêts seuls, objets gardés relevés
  partager service-a.bin:40:3000 service-b.bin:400:250 || return
  preparer || return
  telecommande || return
  [ "$VOIE" = arrets ] && { vingt_arrets; return; }
  [ "$VOIE" = sauvegarde ] || { vingt_arrets; telephone_redemarre; }
  sauvegarde_restauree
  limite_memoire
}

pages() { # français, anglais ou grand : VE-9 à VE-12
  preparer || return
  reseau disable
  case "$VOIE" in
    anglais) adb shell cmd locale set-app-locales "$pkg" --locales en < /dev/null; adb shell cmd uimode night yes < /dev/null ;;
    # Le plus petit écran courant (320 points de large) et la plus grande taille de texte d'Android.
    grand) adb shell wm size 720x1280 < /dev/null; adb shell wm density 360 < /dev/null; adb shell settings put system font_scale 2.0 < /dev/null ;;
  esac
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; ouvrir
  # shellcheck disable=SC2046
  python3 -I .github/scripts/candidate-pages.py "$sortie/pages" $([ "$VOIE" = francais ] && echo saisie) || echec "Des pages sont en défaut ($VOIE)"
}
edition() { # un .torrent ouvert, l'écran tourné, un autre ouvert puis enregistré
  preparer || return
  python3 -I .github/scripts/candidate-edition.py "$sortie/pages" || echec "Page « Modifier un .torrent » en défaut"
}
