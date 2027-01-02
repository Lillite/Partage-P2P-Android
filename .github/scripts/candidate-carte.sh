# shellcheck shell=bash disable=SC2154  # chargé par candidate-emulateur.sh, qui fournit les fonctions et les variables
# VE-25 : la carte SD qui reçoit les téléchargements est retirée pendant un transfert, puis remise.
carte() {
  partager carte.bin:250:1000 || return
  preparer || return
  adb shell appops set "$pkg" MANAGE_EXTERNAL_STORAGE allow < /dev/null
  adb shell sm set-virtual-disk true < /dev/null; sleep 8
  local disque volume nom dossier chemin
  disque=$(adb shell sm list-disks < /dev/null | tr -d '\r' | head -1)
  adb shell sm partition "$disque" public < /dev/null; sleep 12
  read -r volume _ nom <<< "$(adb shell sm list-volumes public < /dev/null | tr -d '\r' | head -1)"
  [ -n "$nom" ] && [ "$nom" != null ] || { echo "::warning::Pas de carte SD simulée sur cet émulateur : VE-25 non prouvé."; adb shell sm list-volumes < /dev/null; return; }
  dossier=/storage/$nom/Partage; echo "Carte : $disque $volume $dossier"
  adb shell mkdir -p "$dossier" < /dev/null
  adb shell am force-stop "$pkg" < /dev/null; sleep 2
  adb shell "sed 's#&quot;btFolder&quot;:&quot;&quot;#\&quot;btFolder\&quot;:\&quot;$dossier\&quot;#' $reglages > /data/local/tmp/r.xml && cat /data/local/tmp/r.xml > $reglages && rm /data/local/tmp/r.xml" < /dev/null
  # La carte simulée fait 512 Mo, soit la place que l'appli garde toujours libre : sans ce réglage elle attend, à raison.
  adb shell "sed 's#&quot;bt&quot;:null#\&quot;bt\&quot;:{\&quot;minFreeSpaceMiB\&quot;:50}#; s#&quot;minFreeSpaceMiB&quot;:512#\&quot;minFreeSpaceMiB\&quot;:50#' $reglages > /data/local/tmp/r.xml && cat /data/local/tmp/r.xml > $reglages && rm /data/local/tmp/r.xml" < /dev/null
  adb shell cat "$reglages" < /dev/null | grep -q 'minFreeSpaceMiB&quot;:50[,}]' || { echec "Réserve d'espace libre impossible à abaisser"; return; }
  ouvrir; connecter 90 || { echec "Télécommande injoignable"; return; }
  ajouter_web carte.bin
  attendre_etat carte.bin '(DL|UP) [0-9]{5,}|^downloading [0-9]{5,}' 180 || { echec "Rien reçu sur la carte ($(etat carte.bin))"; return; }
  adb shell "ls -lR $dossier" < /dev/null | head; echo "Avant le retrait : $(etat carte.bin)"

  adb shell sm unmount "$volume" < /dev/null; sleep 60
  echo "Carte retirée : $(connecter 60; etat carte.bin)"
  adb shell dumpsys notification --noredact < /dev/null | grep -E "android.title|android.text=" | sort -u | cut -c1-260 | head -12
  ouvrir; vivante "carte retirée pendant un transfert"
  echo "À l'écran : $(textes | cut -c1-500)"
  adb shell "find /sdcard -name 'carte.bin*' -size +0" < /dev/null | grep . && echec "Le transfert a recommencé ailleurs sans le dire"

  adb shell sm mount "$volume" < /dev/null; sleep 20
  ouvrir; connecter 90 || { echec "Télécommande injoignable après le retour de la carte"; return; }
  echo "Carte remise : $(etat carte.bin)"
  for _ in $(seq 40); do
    chemin=$(adb shell "find $dossier /sdcard -name carte.bin -type f 2>/dev/null | head -1" < /dev/null | tr -d '\r')
    [ -n "$chemin" ] && [ "$(adb shell "sha256sum '$chemin'" < /dev/null | cut -d' ' -f1)" = "$(sha256sum "$sortie/partage/carte.bin" | cut -d' ' -f1)" ] && { echo "ok : reçu et identique, $chemin"; vivante "carte retirée puis remise"; return; }
    sleep 15
  done
  echec "Pas de reprise seule après le retour de la carte ($(etat carte.bin))"
}
