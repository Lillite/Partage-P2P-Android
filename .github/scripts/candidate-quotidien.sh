# shellcheck shell=bash disable=SC2154  # chargé par candidate-emulateur.sh, qui fournit les fonctions et les variables
# VE-16 (WebTorrent), VE-28 (boutons des réglages rapides) et VE-30 (long film) sur l'APK publié.
# Non prouvés ici : les widgets posés sur l'écran d'accueil, l'image et le son réellement vus et entendus, les sous-titres.
webtorrent() { # le seul tracker du lien est un WebSocket : rien ne peut arriver autrement qu'en WebRTC
  local nom=web.bin
  head -c 41943040 /dev/urandom > "$sortie/partage/$nom"
  node .github/scripts/candidate-webrtc/partageur.mjs "$sortie/partage/$nom" "$MACHINE" > "$sortie/partageur-webrtc.txt" 2>&1 &
  for _ in $(seq 30); do [ -s "$sortie/partage/$nom.magnet" ] && break; sleep 1; done
  [ -s "$sortie/partage/$nom.magnet" ] || { echec "Le partageur WebTorrent n'a pas démarré"; cat "$sortie/partageur-webrtc.txt"; return; }
  ajouter_web "$nom"
  if attendre_identique "$nom" 10; then echo "ok : WebTorrent, $nom reçu et identique"; else echec "WebTorrent : $nom non reçu ($(etat "$nom"))"; fi
  tail -n 4 "$sortie/partageur-webrtc.txt"
  grep -q '^pair webrtc' "$sortie/partageur-webrtc.txt" || echec "Aucun pair WebRTC vu par le partageur"
}

lecteur() { adb shell dumpsys media_session < /dev/null | tr -d '\r' | grep -A25 "package=$pkg" | grep -m1 -oE 'PlaybackState \{state=[^,]+, position=[0-9]+'; }
joue() { [[ "$(lecteur)" =~ state=(PLAYING|3) ]]; }
place() { lecteur | grep -oE '[0-9]+$'; } # millisecondes, à jour juste après une pause
commande() { # la touche d'un casque ; jamais « cmd media_session dispatch », qui ne dit pas d'où il vient sur Android 11 et y ferme l'appli
  local touche=MEDIA_PLAY; [ "$1" = pause ] && touche=MEDIA_PAUSE; [ "$1" = stop ] && touche=MEDIA_STOP
  adb shell input keyevent "KEYCODE_$touche" < /dev/null; sleep 4
}
attendre_lecture() { for _ in $(seq 15); do joue && return 0; sleep 2; done; return 1; }

long_film() { # VE-30 : 25 minutes de lecture, écran éteint, image dans l'image
  local pid avant apres m
  ajouter_web film.mkv
  attendre_identique film.mkv 20 || { echec "Film non reçu"; return; }
  adb shell input keyevent HOME < /dev/null; sleep 2
  adb shell am start -W -n "$pkg/.MainActivity" --es onglet files < /dev/null | grep -E "Status"; sleep 5
  for t in "Plus tard" Compris "C'est noté"; do toucher "$t" 1; done
  [[ "$(textes)" == *film.mkv* ]] || {
    echec "« Mes fichiers » ne montre pas le film terminé"
    # ce que l'appli a noté du torrent, et la date du fichier : pour savoir ce qui l'a écarté
    adb shell "find /data/data/$pkg/files -name meta.json -exec cat {} +" < /dev/null | tr -d '\r' | cut -c1-3000; echo
    adb shell "find /sdcard/Download -name film.mkv -exec stat -c '%y %s %n' {} +; date" < /dev/null
  }
  adb shell am start -W -n "$pkg/.MainActivity" --es onglet torrents < /dev/null | grep -E "Status"; sleep 4
  toucher_motif '^film\.mkv$' 8 || { echec "Film introuvable dans les torrents"; return; }
  toucher Fichiers || { echec "Liste des fichiers du torrent introuvable"; return; }
  toucher_motif 'actions.*film\.mkv' 8 || { echec "Menu du film introuvable"; return; }
  descendre_et_toucher Lire || { echec "Bouton Lire introuvable"; return; }
  attendre_lecture || { echec "Le film ne démarre pas ($(lecteur))"; return; }
  pid=$(processus); commande pause; avant=$(place); commande play; attendre_lecture || { echec "Pas de reprise après une pause"; return; }
  for m in $(seq 25); do
    sleep 60
    [ "$(processus)" = "$pid" ] || { echec "L'appli s'est fermée à la minute $m"; return; }
    joue || { echec "Lecture arrêtée à la minute $m ($(lecteur))"; return; }
  done
  commande pause; apres=$(place); echo "Lecture : de $((avant / 1000)) s à $((apres / 1000)) s, mémoire $(memoire) Ko"
  [ $((apres - avant)) -ge 1425000 ] || echec "Lecture trop lente : $(((apres - avant) / 1000)) s de film en 25 minutes"
  commande play; attendre_lecture || echec "Pas de reprise après la 25e minute"

  adb shell input keyevent POWER < /dev/null; sleep 20
  echo "Écran éteint : $(lecteur)"; [ "$(processus)" = "$pid" ] || echec "Appli fermée, écran éteint"
  adb shell input keyevent WAKEUP < /dev/null; adb shell wm dismiss-keyguard < /dev/null; sleep 4
  joue || commande play; attendre_lecture || echec "Pas de lecture après l'écran rallumé ($(lecteur))"

  adb shell input keyevent HOME < /dev/null; sleep 6
  adb shell dumpsys activity activities < /dev/null | grep -qiE 'windowingmode=(pinned|2)\b' || echec "Pas d'image dans l'image en quittant le lecteur"
  joue || echec "Lecture arrêtée dans l'image dans l'image ($(lecteur))"
  [ "$(processus)" = "$pid" ] && echo "ok : long film, écran éteint, image dans l'image"
  commande stop; vivante "long film"
}

reglage() { adb shell cat "$reglages" < /dev/null | grep -oE "&quot;$1&quot;:(true|false)" | head -1 | cut -d: -f2; }
volet() { adb shell dumpsys activity service com.android.systemui/.SystemUIService < /dev/null | grep -o "P2P en pause" | head -1; } # ce que dit le volet, bouton affiché ou non
poser_tuile() { # seule des nôtres, donc sur la première page du volet : Android n'écoute pas un bouton hors de l'écran
  local t
  for t in PauseTile AltRatesTile EmuleTile BittorrentTile ClipboardTile; do adb shell cmd statusbar remove-tile "$pkg/.$t" < /dev/null; done
  adb shell cmd statusbar collapse < /dev/null; sleep 1
  adb shell cmd statusbar add-tile "$pkg/.$1" < /dev/null; sleep 2
  adb shell cmd statusbar expand-settings < /dev/null; sleep 4
}
tuiles() { # VE-28 : chaque bouton posé, touché deux fois, et son effet lu dans l'appli
  local tuile cle avant milieu fin
  adb shell input keyevent HOME < /dev/null
  for cle in AltRatesTile:altRates EmuleTile:ed2k BittorrentTile:bittorrent; do
    tuile=${cle%:*}; cle=${cle#*:}; avant=$(reglage "$cle"); poser_tuile "$tuile"
    adb shell cmd statusbar click-tile "$pkg/.$tuile" < /dev/null; sleep 12; milieu=$(reglage "$cle")
    adb shell cmd statusbar click-tile "$pkg/.$tuile" < /dev/null; sleep 12; fin=$(reglage "$cle")
    if [ -n "$avant" ] && [ "$avant" != "$milieu" ] && [ "$avant" = "$fin" ]; then echo "ok : bouton $tuile ($avant, $milieu, $fin)"; else echec "Bouton $tuile sans effet ($avant, $milieu, $fin)"; fi
  done
  poser_tuile PauseTile
  adb shell cmd statusbar click-tile "$pkg/.PauseTile" < /dev/null; sleep 8
  if [[ "$(textes)$(volet)" == *"P2P en pause"* ]]; then echo "ok : bouton PauseTile, pause"; else echec "Le bouton de pause ne dit pas « P2P en pause »"; fi
  adb shell cmd statusbar click-tile "$pkg/.PauseTile" < /dev/null; sleep 8
  [[ "$(textes)$(volet)" == *"P2P en pause"* ]] && echec "Le bouton de pause ne reprend pas"
  adb shell cmd statusbar collapse < /dev/null; adb shell input keyevent HOME < /dev/null; sleep 3
  poser_tuile ClipboardTile
  adb shell cmd statusbar click-tile "$pkg/.ClipboardTile" < /dev/null; sleep 8
  if adb shell dumpsys activity activities < /dev/null | grep -iE 'ResumedActivity' | grep -q "$pkg/.MainActivity"; then echo "ok : bouton ClipboardTile"; else echec "« Ajouter le lien copié » n'ouvre pas l'appli"; fi
  vivante "boutons des réglages rapides"
}

quotidien() {
  mkdir -p "$sortie/partage"
  # 32 minutes de film, image qui bouge, son et sous-titres.
  printf '1\n00:00:01,000 --> 00:31:00,000\nSous-titre\n' > "$sortie/st.srt"
  ffmpeg -v error -y -f lavfi -i testsrc2=s=854x480:r=25 -f lavfi -i sine=f=300 -i "$sortie/st.srt" -t 1920 \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -b:v 900k -c:a aac -c:s srt "$sortie/partage/film.mkv" || { echec "Film d'essai non fabriqué"; return; }
  partager film.mkv:0:20000 || return
  preparer || return
  connecter 120 || { echec "Télécommande injoignable"; return; }
  webtorrent
  tuiles
  ouvrir; connecter 90 || { echec "Télécommande injoignable après les boutons rapides"; return; }
  long_film
}
