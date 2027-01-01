#!/usr/bin/env bash
# Essais de la version candidate (cahier « Vérification finale ») sur l'APK publié, optimisé et signé :
# rien n'est compilé. Lancé par candidate.yml une fois l'émulateur démarré.
#   candidate-emulateur.sh essais  : première installation, autorisations refusées, réseau coupé 20 fois,
#                                    appli tuée 20 fois, stockage plein, singe.
#   candidate-emulateur.sh marche  : plusieurs heures d'affilée, tous les réseaux et le routeur I2P allumés.
# Le torrent d'essai est un fichier tiré au hasard, servi par la machine elle-même (10.0.2.2 vu de l'émulateur).
set -u  # sans pipefail : « grep -q » ferme le tuyau avant la fin
pkg=fr.lillite.partage
apk=${APK:?APK de la candidate}
sortie=candidate
reglages=/data/data/$pkg/shared_prefs/reglages.xml
dossier=/sdcard/Android/data/$pkg/files/Download
mkdir -p "$sortie/partage"
echecs=0
# shellcheck disable=SC2046,SC2317  # un numéro par mot ; appelée par trap
ranger() { kill $(jobs -p) 2>/dev/null; adb logcat -d > "$sortie/logcat.txt" 2>/dev/null; }
trap ranger EXIT

echec() {
  echo "::error::$1"
  echecs=$((echecs + 1))
  adb exec-out screencap -p < /dev/null > "$sortie/echec-$echecs.png" 2>/dev/null || true
  echo "À l'écran : $(textes)"
}
ecran() {
  rm -f "$sortie/ecran.xml"
  adb shell "rm -f /sdcard/ecran.xml; uiautomator dump /sdcard/ecran.xml" < /dev/null >/dev/null 2>&1
  adb exec-out "cat /sdcard/ecran.xml 2>/dev/null" < /dev/null > "$sortie/ecran.xml"
  grep -q '</hierarchy>' "$sortie/ecran.xml"
}
textes() { ecran; grep -oE 'text="[^"]+"' "$sortie/ecran.xml" 2>/dev/null | cut -c6- | head -40 | tr '\n' ' '; }
toucher() { # texte exact, nombre d'essais
  local xy
  for _ in $(seq "${2:-8}"); do
    if ecran; then
      xy=$(python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[2]).iter("node"):
    if sys.argv[1] in (n.get("text"), n.get("content-desc")):
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
        print((a + c) // 2, (b + d) // 2)
        break' "$1" "$sortie/ecran.xml")
      # shellcheck disable=SC2086
      [ -n "$xy" ] && { adb shell input tap $xy < /dev/null; sleep 2; return 0; }
    fi
    sleep 2
  done
  return 1
}
processus() { adb shell pidof "$pkg" < /dev/null | tr -d '\r'; }
ouvrir() { adb shell am start -W -n "$pkg/.MainActivity" < /dev/null | grep -E '^(Status|TotalTime)'; sleep 6; }
vivante() { # étape
  local plantages; plantages=$(adb logcat -b crash -d)
  if [[ "$plantages" == *"$pkg"* ]]; then echec "Plantage : $1"; tail -80 <<< "$plantages"; adb logcat -b crash -c; return 1; fi
  if adb shell dumpsys activity activities < /dev/null | grep ResumedActivity | grep -q RescueActivity; then echec "Page de secours : $1"; return 1; fi
  [ -n "$(processus)" ] || { echec "L'appli n'est plus en vie : $1"; return 1; }
  echo "ok : $1"
}
installer() {
  adb uninstall "$pkg" >/dev/null 2>&1
  adb logcat -b crash -c
  timeout -k 10 300 adb install "$apk" < /dev/null || { echec "Installation impossible"; return 1; }
}
accorder() {
  for p in POST_NOTIFICATIONS ACCESS_LOCAL_NETWORK WRITE_EXTERNAL_STORAGE; do
    adb shell pm grant "$pkg" "android.permission.$p" < /dev/null >/dev/null 2>&1 || true
  done
}
regler() { # nom, ancienne valeur, nouvelle valeur ; appli arrêtée
  adb shell "sed 's/&quot;$1&quot;:$2/\&quot;$1\&quot;:$3/' $reglages > /data/local/tmp/r.xml && cat /data/local/tmp/r.xml > $reglages && rm /data/local/tmp/r.xml" < /dev/null
  adb shell cat "$reglages" < /dev/null | grep -q "&quot;$1&quot;:$3" || echec "Réglage $1 impossible à poser"
}

# (Sans --enable-peer-exchange=false : aria2 ne donnerait plus les métadonnées d'un lien magnet.)
# Un petit tracker et un client de partage sur la machine : l'appli retrouve le partageur après chaque coupure.
servir() { # nom, taille en Mo, débit d'envoi, port
  head -c "$2M" /dev/urandom > "$sortie/partage/$1"
  mktorrent -a "http://10.0.2.2:6969/announce" -o "$sortie/$1.torrent" "$sortie/partage/$1" >/dev/null || { echec "Torrent d'essai impossible à créer"; return 1; }
  aria2c --summary-interval=0 --enable-dht=false --enable-dht6=false --bt-enable-lpd=false --bt-exclude-tracker='*' \
    --listen-port="$4" --max-upload-limit="$3" --seed-ratio=0 --check-integrity=true --file-allocation=none -d "$sortie/partage" "$sortie/$1.torrent" > "$sortie/partage-$1.txt" 2>&1 &
}
demarre() { # le premier Mo reçu, ou ce qu'en disent le tracker, le partageur et l'appli
  for _ in $(seq 18); do [ "$(octets)" -gt 1000 ] && return 0; sleep 10; done
  echec "Le transfert d'essai ne démarre pas : la suite ne prouverait rien"
  for f in "$sortie/tracker.txt" "$sortie"/partage-*.txt; do echo "--- $f"; tail -n 6 "$f"; done
  adb shell "ls -lR $dossier; dumpsys package $pkg | grep -E 'LOCAL_NETWORK|INTERNET'" < /dev/null | head -20
  for t in "Plus tard" Torrents Compris; do toucher "$t" 1 && echo "Après « $t » : $(textes)"; done
  adb shell "cat /data/data/$pkg/files/bittorrent/meta.json" < /dev/null | head -c 1500; echo
  return 1
}
demander() { # nom, port
  local h t; for t in "Plus tard" Compris "C'est noté"; do toucher "$t" 1; done  # ce qui couvrirait la fenêtre d'ajout
   h=$(python3 -I -c '
import hashlib, sys
d = open(sys.argv[1], "rb").read(); i = d.index(b"4:info") + 6
def fin(p):
    c = d[p:p + 1]
    if c == b"i": return d.index(b"e", p) + 1
    if c in b"dl":
        p += 1
        while d[p:p + 1] != b"e": p = fin(p)
        return p + 1
    q = d.index(b":", p); return q + 1 + int(d[p:q])
print(hashlib.sha1(d[i:fin(i)]).hexdigest())' "$sortie/$1.torrent")
  adb shell am start -a android.intent.action.VIEW -p "$pkg" -d "'magnet:?xt=urn:btih:$h&dn=$1&tr=http%3A%2F%2F10.0.2.2%3A6969%2Fannounce&x.pe=10.0.2.2:$2'" < /dev/null >/dev/null
  sleep 4
  echo "Fenêtre d'ajout : $(textes)"
  toucher Ajouter || { echec "Ajout de $1 impossible"; return 1; }
}
identique() { # nom : le fichier reçu est-il celui partagé, octet pour octet ?
  local chemin
  chemin=$(adb shell "find $dossier -name '$1' -type f 2>/dev/null | head -1" < /dev/null | tr -d '\r')
  [ -n "$chemin" ] && [ "$(adb shell "sha256sum '$chemin'" < /dev/null | cut -d' ' -f1)" = "$(sha256sum "$sortie/partage/$1" | cut -d' ' -f1)" ]
}
attendre_identique() { # nom, minutes
  for _ in $(seq $(($2 * 4))); do identique "$1" && { echo "ok : $1 reçu et identique"; return 0; }; sleep 15; done
  return 1
}
octets() { adb shell "du -k $dossier 2>/dev/null | tail -1 | cut -f1" < /dev/null | tr -d '\r'; }
reseau() { adb shell svc wifi "$1" < /dev/null; adb shell svc data "$1" < /dev/null; }

premier_lancement() { # VE-1 et VE-32 : aucune autorisation donnée, l'accueil suivi jusqu'au bout
  installer || return 1
  ouvrir
  for _ in $(seq 15); do
    toucher Commencer 1 && break
    toucher Suivant 2 || toucher "Ne pas autoriser" 1 || toucher "Don’t allow" 1 || adb shell input keyevent BACK < /dev/null
  done
  sleep 5
  adb shell cat "$reglages" < /dev/null | grep -q 'onboardingDone&quot;:true' || { echec "L'accueil guidé ne va pas au bout"; }
  vivante "accueil guidé jusqu'au bout, sans autorisation"
  accorder; ouvrir; vivante "autorisations données"
  for p in POST_NOTIFICATIONS ACCESS_LOCAL_NETWORK WRITE_EXTERNAL_STORAGE; do
    adb shell pm revoke "$pkg" "android.permission.$p" < /dev/null >/dev/null 2>&1 || true
  done
  ouvrir; vivante "autorisations retirées"
  accorder
}

essais() {
  servir essai-coupures.bin 200 700K 51501; servir essai-stockage.bin 300 3M 51502
  premier_lancement || return
  ouvrir
  demander essai-coupures.bin 51501 || return
  demarre || return
  for i in $(seq 20); do reseau disable; sleep 5; reseau enable; sleep 12; done  # VE-21
  vivante "réseau coupé puis rétabli 20 fois"
  for i in $(seq 20); do  # VE-23
    adb shell "kill -9 \$(pidof $pkg)" < /dev/null; sleep 1; adb shell am start -n "$pkg/.MainActivity" < /dev/null >/dev/null; sleep $((4 + i % 5))
  done
  adb logcat -b crash -d | grep -q "$pkg" && vivante "appli tuée 20 fois"
  # Tuée 20 fois de suite, l'appli peut proposer le démarrage de secours : ce n'est pas un plantage.
  adb shell am force-stop "$pkg" < /dev/null; ouvrir; vivante "relance après 20 arrêts brutaux"
  attendre_identique essai-coupures.bin 20 || echec "Après les coupures et les arrêts, le transfert n'est pas fini ou le fichier est abîmé ($(octets) Ko)"
  # VE-19, VE-20 : le stockage réellement rempli sous 512 Mo libres pendant un transfert.
  demander essai-stockage.bin 51502 || return
  sleep 10
  local libre; libre=$(adb shell df -k /data < /dev/null | tail -1 | awk '{print $4}')
  adb shell "fallocate -l $(( (libre - 300000) ))K /data/local/tmp/plein || dd if=/dev/zero of=/data/local/tmp/plein bs=1048576 count=$(( (libre - 300000) / 1024 ))" < /dev/null >/dev/null 2>&1
  echo "Espace libre : $(adb shell df -k /data < /dev/null | tail -1 | awk '{print $4}') Ko"
  sleep 90
  vivante "stockage presque plein"
  identique essai-stockage.bin && echo "::warning::Transfert déjà fini avant la pause : VE-19 non prouvé."
  adb shell dumpsys notification --noredact < /dev/null | grep -q "Stockage presque plein" && echo "ok : pause annoncée" || echec "Stockage presque plein non annoncé"
  adb shell rm -f /data/local/tmp/plein < /dev/null
  attendre_identique essai-stockage.bin 15 || echec "Pas de reprise après libération de la place"
  identique essai-coupures.bin || echec "Le premier fichier a changé pendant le stockage plein"
  # Singe : 3000 gestes au hasard, sans réseau.
  reseau disable
  adb logcat -b crash -c
  adb shell monkey -p "$pkg" -s "$((API * 100 + 7))" --throttle 50 --pct-syskeys 0 --pct-appswitch 0 --ignore-security-exceptions -v 3000 < /dev/null > "$sortie/singe.txt" 2>&1
  case "$(.github/scripts/singe-verdict.sh "$sortie/singe.txt" "$pkg")" in
    ok) echo "ok : singe, 3000 gestes" ;;
    appli) echec "Le singe a fait planter ou geler l'appli"; grep -A40 -m1 -E '// (CRASH|NOT RESPONDING)' "$sortie/singe.txt" ;;
    *) echo "::warning::Singe arrêté par l'émulateur, pas par l'appli."; tail -3 "$sortie/singe.txt" ;;
  esac
}

marche() {
  local minutes=${MINUTES:-300} pid
  servir marche-a.bin 900 50K 51501; servir marche-b.bin 500 30K 51502
  installer || return; accorder; ouvrir
  toucher Passer || { echec "Assistant introuvable"; return; }
  sleep 20; adb shell am force-stop "$pkg" < /dev/null; sleep 2
  regler i2pBuiltIn false true; regler detailedLog false true
  adb shell dumpsys deviceidle whitelist "+$pkg" < /dev/null >/dev/null  # « Garder l'appli active »
  ouvrir
  demander marche-a.bin 51501 || return; demander marche-b.bin 51502 || return
  demarre || return
  pid=$(processus); echo "Processus : $pid"
  adb shell dumpsys battery unplug < /dev/null; adb shell input keyevent SLEEP < /dev/null
  echo "minute java_Ko natif_Ko total_Ko fils fichiers recu_Ko" | tee "$sortie/memoire.txt"
  for m in $(seq 0 5 "$minutes"); do
    if [ "$(processus)" != "$pid" ]; then echec "L'appli s'est arrêtée vers la minute $m (processus $pid, puis $(processus))"; adb logcat -b crash -d | tail -80; adb shell dumpsys activity exit-info "$pkg" < /dev/null | head -30; return; fi
    adb shell dumpsys meminfo "$pid" < /dev/null | tr -d '\r' > "$sortie/meminfo.txt"
    echo "$m $(awk '/Java Heap:/{j=$3} /Native Heap:/{n=$3} /TOTAL PSS:/{t=$3} /^ *TOTAL:/{if(!t)t=$2} END{print j+0, n+0, t+0}' "$sortie/meminfo.txt") $(adb shell "ls /proc/$pid/task | wc -l; ls /proc/$pid/fd | wc -l" < /dev/null | tr -d '\r' | tr '\n' ' ')$(octets)" | tee -a "$sortie/memoire.txt"
    [ "$m" = 30 ] && { adb logcat -d | grep -iE "i2pd|routeur I2P" | tail -5; }
    sleep 290
  done
  vivante "marche de $minutes minutes"
  python3 -I - "$sortie/memoire.txt" "$minutes" <<'P' || echec "Hausse continue pendant la marche (voir les relevés)"
import sys
L = [list(map(int, l.split())) for l in open(sys.argv[1]).read().splitlines()[1:]]
fin = int(sys.argv[2]); mauvais = 0
def moy(a, b, c): v = [l[c] for l in L if a <= l[0] <= b]; return sum(v) / max(len(v), 1)
for c, nom, marge in ((1, "tas Java (Ko)", 20000), (2, "mémoire native (Ko)", 40000), (4, "fils", 20), (5, "fichiers ouverts", 60)):
    a, b = moy(60, 120, c), moy(fin - 60, fin, c)
    trop = b > a * 1.2 + marge
    mauvais |= trop
    print(f"{nom} : {a:.0f} entre 1 h et 2 h, {b:.0f} dans la dernière heure{' : TROP' if trop else ''}")
recu = L[-1][6] - L[0][6]
print(f"Reçu pendant la marche : {recu // 1024} Mo")
sys.exit(1 if mauvais or recu < 100000 else 0)
P
}

.github/scripts/attendre-android.sh || exit 1
adb root >/dev/null 2>&1; adb wait-for-device; sleep 5
[ "$(adb shell id -u < /dev/null | tr -d '\r')" = 0 ] || { echo "::error::adb root refusé."; exit 1; }
adb shell wm size 720x1600 < /dev/null; adb shell wm density 280 < /dev/null
adb logcat -G 16M >/dev/null 2>&1
reseau enable; sleep 10
python3 -I .github/scripts/candidate-tracker.py 51501 51502 > "$sortie/tracker.txt" 2>&1 &
case "${1:-}" in essais) essais ;; marche) marche ;; *) echo "essais ou marche ?"; exit 2 ;; esac
[ "$echecs" -eq 0 ] && echo "Candidate, $1 : tout est réussi." || echo "Candidate, $1 : $echecs échec(s)."
exit $((echecs > 0))
