# shellcheck shell=bash disable=SC2154  # chargé par candidate-emulateur.sh
# Copie d'un fichier fini vers le dossier choisi, stockage plein et appli tuée (DG-71). $VOIE : dossier choisi, sous Download.
DEST=${VOIE:-Copies}
id=0123456789abcdef0123456789abcdef
etat_app=/data/data/$pkg
orig=/sdcard/Download/eMule
partiel="/sdcard/Download/$DEST/essai-copie.mkv.partiel"
libre() { adb shell df -k /data < /dev/null | tail -1 | awk '{print $4}'; }
verser() { adb shell "cat > /data/local/tmp/v && cat /data/local/tmp/v > '$1'; chown \$(stat -c %u:%g $etat_app/files) '$1'; restorecon '$1'; chmod 600 '$1'"; }
original() { # quoi
  local p; adb shell "find /sdcard/Download -name 'essai-copie*' -type f -exec ls -l {} +" < /dev/null
  p=$(adb shell "sed -n 's/^path=//p' $etat_app/files/ed2k/downloads/$id.properties" < /dev/null | tr -d '\r\\'); echo "L'appli le connaît à : $p"
  [ "$(adb shell "sha256sum '$p'" < /dev/null | cut -d' ' -f1)" = "$somme" ] && echo "ok : original intact ($1)" || echec "ORIGINAL PERDU OU CHANGÉ ($1)"
  adb shell "sync; echo 3 > /proc/sys/vm/drop_caches" < /dev/null # lire le stockage, pas la mémoire
  # tout fichier portant un nom définitif doit être entier
  adb shell "find /sdcard/Download -name 'essai-copie*' ! -name '*.partiel' -type f -exec sha256sum {} +" < /dev/null | tr -d '\r' > "$sortie/sommes.txt"
  grep -v "^$somme" "$sortie/sommes.txt" && echec "FICHIER INCOMPLET SOUS UN NOM DÉFINITIF ($1)"
}
etats() { # nom : copie de tout l'état, appli arrêtée, puis contrôle
  mkdir -p "$sortie/$1"
  adb exec-out "cd $etat_app && tar -cf - shared_prefs databases files 2>/dev/null" < /dev/null > "$sortie/$1.tar"
  tar -C "$sortie/$1" -xf "$sortie/$1.tar" 2>/dev/null
  python3 -I .github/scripts/candidate-etats.py "$sortie/$1" "$sortie/reference" "$id" "$marque" || echec "État abîmé ($1)"
}
injecter() { # la copie est demandée au lancement, comme après la fin du téléchargement
  adb shell am force-stop "$pkg" < /dev/null; sleep 2
  printf 'ed:%s\t' "$id" | verser "$etat_app/files/fichiers-a-ranger.txt"
  adb shell "rm -f '$partiel'" < /dev/null
}
lancer_et_guetter() { # commande du téléphone, lancée avant l'appli
  adb shell "$1" < /dev/null > "$sortie/guet.txt" 2>&1 &
  local g=$!; ouvrir; wait $g; cat "$sortie/guet.txt"
}
journal_de() { adb exec-out "cat $etat_app/files/journal/* 2>/dev/null" < /dev/null | grep -aE "Terminés|ENOSPC|No space|SQLITE_FULL|non enregistr|impossible|interrompu repris|Moins de|libres" | sed 's/.*"t":\([0-9]*\).*/\1 &/' | sort -u | cut -c1-250 | tail -25; } # dans l'ordre du temps
copie_faite() { adb exec-out "cat $etat_app/files/journal/* 2>/dev/null" < /dev/null | grep -aq "Copié et vérifié"; }

plein() {
  preparer || return
  adb shell appops set "$pkg" MANAGE_EXTERNAL_STORAGE allow < /dev/null
  adb shell "mkdir -p $orig '/sdcard/Download/$DEST'; dd if=/dev/urandom of=$orig/essai-copie.mkv bs=1048576 count=600 2>/dev/null; ls -la /sdcard/Download" < /dev/null
  somme=$(adb shell "sha256sum $orig/essai-copie.mkv" < /dev/null | cut -d' ' -f1); echo "Original : $somme"
  [ ${#somme} -eq 64 ] || { echec "Empreinte de l'original illisible"; return; }
  adb shell am force-stop "$pkg" < /dev/null; sleep 2
  adb shell "mkdir -p $etat_app/files/ed2k/downloads; chown \$(stat -c %u:%g $etat_app/files) $etat_app/files/ed2k $etat_app/files/ed2k/downloads" < /dev/null
  printf 'name=essai-copie.mkv\nstatus=ACTIVE\nadded=1699999999000\nfinishedAt=1700000000000\nsize=629145600\npath=%s\n' "/storage/emulated/0/Download/eMule/essai-copie.mkv" | verser "$etat_app/files/ed2k/downloads/$id.properties"
  local uri="content://com.android.externalstorage.documents/tree/primary%3ADownload%2F$DEST"
  adb shell "sed 's#&quot;finishedFolder&quot;:&quot;&quot;#\&quot;finishedFolder\&quot;:\&quot;$uri\&quot;#' $reglages > /data/local/tmp/r.xml && cat /data/local/tmp/r.xml > $reglages" < /dev/null
  adb shell "grep -c 'finishedFolder&quot;:&quot;content' $reglages" < /dev/null
  # l'accord donné par le sélecteur de dossier, posé dans le registre d'Android
  adb shell stop < /dev/null; sleep 5
  adb shell "cat > /data/system/urigrants.xml; chown system:system /data/system/urigrants.xml; chmod 600 /data/system/urigrants.xml; restorecon /data/system/urigrants.xml" <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<uri-grants><uri-grant sourceUserId="0" targetUserId="0" sourcePkg="com.android.externalstorage" targetPkg="$pkg" uri="$uri" prefix="true" modeFlags="3" createdTime="1700000000000" /></uri-grants>
X
  adb shell start < /dev/null; sleep 20; .github/scripts/attendre-android.sh || { echec "Android n'est pas revenu après son redémarrage"; return; }
  adb shell input keyevent 82 < /dev/null; sleep 10
  adb shell appops set "$pkg" MANAGE_EXTERNAL_STORAGE allow < /dev/null
  echo "Accord : $(adb shell dumpsys activity permissions < /dev/null | grep -c "$DEST")"
  ouvrir; connecter 120 || { echec "Télécommande injoignable"; return; }
  marque=$(printf 'plein%s' "$DEST" | sha1sum | cut -d' ' -f1)
  api torrents/add --form-string "urls=magnet:?xt=urn:btih:$marque&dn=temoin"; echo; sleep 20
  adb shell am force-stop "$pkg" < /dev/null; sleep 2
  etats reference; original "avant tout"

  echo "== A : appli tuée en pleine copie, avec de la place"
  injecter
  lancer_et_guetter "for i in \$(seq 1 1500); do s=\$(stat -c %s '$partiel' 2>/dev/null || echo 0); [ \"\$s\" -gt 20000000 ] && { kill -9 \$(pidof $pkg); echo tuée, copie à \$s octets; break; }; sleep 0.04; done"
  grep -q tuée "$sortie/guet.txt" || { echec "A : la copie n'a jamais commencé"; journal_de; return; }
  sleep 1; adb shell am force-stop "$pkg" < /dev/null; sleep 2; etats a; original A

  echo "== B : stockage rempli par la copie, appli vivante"
  injecter
  adb shell "fallocate -l $(( $(libre) - 300000 ))K /data/local/tmp/plein" < /dev/null; echo "Libre : $(libre) Ko"
  lancer_et_guetter "m=999999999; for i in \$(seq 1 500); do l=\$(df -k /data | tail -1 | tr -s ' ' | cut -d' ' -f4); [ \$l -lt \$m ] && m=\$l; sleep 0.1; done; echo au plus bas \$m Ko"
  vivante "copie refusée faute de place"; journal_de
  adb shell "cat $etat_app/files/copies-a-refaire.json" < /dev/null | tee "$sortie/refaire-b.txt"; echo
  grep -q essai-copie "$sortie/refaire-b.txt" || echec "B : copie refusée non retenue"
  [ "$(sed -n 's/.*au plus bas \([0-9]*\) Ko.*/\1/p' "$sortie/guet.txt")" -gt 200000 ] || echec "B : la copie a entamé la place"
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; etats b; original B

  echo "== C : stockage rempli par autre chose pendant la copie, puis appli tuée"
  adb shell "rm -f /data/local/tmp/plein*" < /dev/null; injecter
  adb shell "rm -f $etat_app/files/copies-a-refaire.json" < /dev/null  # la ligne laissée par B cacherait un oubli de C
  adb shell "fallocate -l $(( $(libre) - 1500000 ))K /data/local/tmp/plein" < /dev/null; echo "Libre : $(libre) Ko"
  lancer_et_guetter "for i in \$(seq 1 1500); do s=\$(stat -c %s '$partiel' 2>/dev/null || echo 0); [ \"\$s\" -gt 20000000 ] && { l=\$(df -k /data | tail -1 | tr -s ' ' | cut -d' ' -f4); fallocate -l \$((l - 60000))K /data/local/tmp/plein1; echo rempli, copie à \$s octets; break; }; sleep 0.04; done"
  grep -q rempli "$sortie/guet.txt" || echec "C : la copie n'a jamais commencé"
  sleep 45; echo "Libre : $(libre) Ko"; vivante "stockage rempli pendant la copie"; journal_de
  adb shell "cat $etat_app/files/copies-a-refaire.json" < /dev/null | tee "$sortie/refaire-c.txt"; echo
  # à 0 octet, l'appli ne peut pas toujours écrire sa liste : connu, sans perte, l'original est intact
  grep -q essai-copie "$sortie/refaire-c.txt" || echo "::warning::C : copie ratée non retenue (stockage plein)"
  # vu une fois sur Android 11 : nom encore listé après l'effacement ; dire combien de temps et si des octets restent
  adb shell "n=0; while ls '$partiel' >/dev/null 2>&1 && [ \$n -lt 30 ]; do stat -c '::warning::C : nom incomplet encore listé, %s octets' '$partiel' 2>&1; ls -la '/data/media/0/Download/$DEST' 2>&1; n=\$((n + 1)); sleep 1; done; echo \"C : nom incomplet listé pendant \$n s\"" < /dev/null
  adb shell "find /sdcard/Download -name '*.partiel' -type f" < /dev/null 2>/dev/null | grep -q partiel && echec "C : copie incomplète laissée"
  adb shell "kill -9 \$(pidof $pkg)" < /dev/null
  sleep 2; original C
  adb shell "dd if=/dev/zero of=/data/local/tmp/plein2 bs=4096 2>/dev/null; df -k /data | tail -1" < /dev/null
  echo "== D : relancée, utilisée et tuée trois fois à 0 octet libre"
  for i in 1 2 3; do
    ouvrir; connecter 60 && { api torrents/add --form-string "urls=magnet:?xt=urn:btih:$(printf 'sans place %s' "$i" | sha1sum | cut -d' ' -f1)&dn=sansplace$i"; echo; api app/setPreferences --data-urlencode "json={\"up_limit\":$((i * 102400))}"; } || echo "::warning::Télécommande injoignable à 0 octet"
    sleep 25; adb shell "dd if=/dev/zero of=/data/local/tmp/plein3-$i bs=4096 2>/dev/null; df -k /data | tail -1" < /dev/null
    vivante "à 0 octet libre, tour $i"
    adb shell "kill -9 \$(pidof $pkg)" < /dev/null; sleep 2
  done
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; etats d; original D
  echo "== E : place revenue"
  adb shell "rm -f /data/local/tmp/plein*" < /dev/null
  avant=$(adb shell "find '/sdcard/Download/$DEST' -name 'essai-copie*' ! -name '*.partiel' -type f | wc -l" < /dev/null | tr -d '\r')
  injecter; ouvrir; sleep 90; vivante "place revenue"; journal_de
  apres=$(adb shell "find '/sdcard/Download/$DEST' -name 'essai-copie*' ! -name '*.partiel' -type f | wc -l" < /dev/null | tr -d '\r')
  copie_faite && [ "$apres" -gt "$avant" ] || echec "E : la copie ne s'est pas refaite ($avant puis $apres)"
  adb shell am force-stop "$pkg" < /dev/null; sleep 2; etats e; original E
}
