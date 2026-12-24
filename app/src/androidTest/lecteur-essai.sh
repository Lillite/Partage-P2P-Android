#!/bin/sh
# LG-1 à LG-9 : fabrique le petit MKV d'essai du test LecteurTest (assets/lecteur/essai.mkv) :
# 6 s de vidéo H.264 320×180, deux pistes audio AAC (fre « VF », eng « VO »), deux sous-titres SRT
# (fre, eng) et trois chapitres (Début, Milieu, Fin). Rejouable : ffmpeg avec les drapeaux bitexact.
set -eu
cd "$(dirname "$0")/assets/lecteur"
t=$(mktemp -d)
printf '1\n00:00:00,500 --> 00:00:05,500\nBonjour, sous-titre français\n\n' > "$t/fr.srt"
printf '1\n00:00:00,500 --> 00:00:05,500\nHello, English subtitle\n\n' > "$t/en.srt"
printf ';FFMETADATA1\ntitle=Essai lecteur\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=2000\ntitle=Début\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=2000\nEND=4000\ntitle=Milieu\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=4000\nEND=6000\ntitle=Fin\n' > "$t/chap.txt"
ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "testsrc2=size=320x180:rate=24:duration=6" -f lavfi -i "sine=frequency=440:duration=6" -f lavfi -i "sine=frequency=660:duration=6" \
  -i "$t/fr.srt" -i "$t/en.srt" -i "$t/chap.txt" \
  -map 0:v -map 1:a -map 2:a -map 3 -map 4 -map_metadata 5 -map_chapters 5 \
  -c:v libx264 -preset veryslow -crf 35 -pix_fmt yuv420p -profile:v baseline -c:a aac -b:a 32k -ac 2 -c:s srt \
  -metadata:s:a:0 language=fre -metadata:s:a:0 title=VF -metadata:s:a:1 language=eng -metadata:s:a:1 title=VO \
  -metadata:s:s:0 language=fre -metadata:s:s:1 language=eng \
  -fflags +bitexact -flags:v +bitexact -flags:a +bitexact essai.mkv
cp "$t/fr.srt" essai.fr.srt
rm -r "$t"
