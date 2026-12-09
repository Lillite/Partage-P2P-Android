# Moteur natif (libtorrent)

L'appli compile elle-même libtorrent et ses liaisons Java au lieu d'utiliser les paquets
libtorrent4j de Maven Central, restés sur un instantané de libtorrent antérieur à la 2.1.0
(pas de disque pread multi-fils, pas les correctifs de sécurité des 2.1.1 à 2.1.3).

- `versions.properties` : versions épinglées (libtorrent, Boost, OpenSSL, NDK, SWIG). Un robot
  hebdomadaire (`veille-natif.yml`) ouvre un ticket quand une version plus récente sort.
- `build-native.sh <cible>` : compile `libtorrent4j.so` pour `android-arm64`, `android-arm`,
  `android-x86_64` (APK) ou `linux-x86_64` (tests JVM). Sortie : `native/out/<cible>/`.
- `patches/libtorrent/` : nos correctifs de libtorrent, appliqués par le script après le
  téléchargement des sources. Chacun n'entre qu'avec un gain mesuré ou une fonction vérifiée
  par un test :
  `0001-udp-receive-buffer-floor.patch` donne au socket UDP (tout l'uTP et la DHT) au moins
  2 Mo de tampon de réception quand aucune taille n'est réglée : uTP passe de 89 Mbit/s
  (médiane, pertes de paquets) à 800 Mbit/s stables entre deux sessions (PerformanceTest).
  Le système plafonne ce tampon (rmem_max ; 256 Ko par défaut dans Android, souvent relevé
  par le fabricant) : même à 256 Ko, la médiane mesurée reste 800 Mbit/s, avec 2 essais sur 5
  plus lents.
  `0002-peer-info-webrtc-flag.patch` marque les pairs joints par WebRTC (bit 21 de
  `peer_info::flags`) pour afficher « WebTorrent » dans l'onglet Pairs (PeerFlagsTest).
  `0003-bep31-tracker-retry-in.patch` lit la clé « retry in » (BEP 31) d'une réponse d'échec
  d'un tracker : nombre de minutes, ou « never » (7 jours) ; sans elle, l'attente habituelle
  reste. Le plancher de 5 min (min_announce_interval) s'applique toujours (TrackerRetryTest).
  `0004-i2p-datagram-subsessions-and-i2p-dht.patch` : avec un routeur SAM 3.3 (i2pd, I2P
  Java), la session I2P devient une session MASTER avec la sous-session de flux habituelle et
  deux sous-sessions de datagrammes (signés sur le port de requêtes, bruts sur le port + 1)
  renvoyées vers des ports locaux de l'appli ; ajoute l'extension « i2p_dht » d'i2psnark (les
  pairs I2P s'échangent les ports de leur DHT) et `add_i2p_dht_peer`. La DHT I2P elle-même est
  en Kotlin (`net-bittorrent/.../i2p/I2pDht.kt`). Routeur plus ancien : session de flux simple,
  comme avant (I2pDhtSamTest, I2psnarkInteropTest).
  Proposer un correctif à libtorrent : seulement avec l'accord d'Idriss, un par un.
- `i2pd/` : routeur I2P intégré (i2pd, BSD-3, PurpleI2P) et son pont JNI `jni.cpp`, compilés par
  le même script en `libi2pd4j.so` avec les mêmes Boost et OpenSSL. Côté Kotlin : module `:net-i2p`.
- `../third-party/libtorrent4j` : liaisons Java (MIT, issues de aldenml/libtorrent4j) et
  fichiers SWIG. Après une montée de libtorrent, régénérer avec `swig/run-swig.sh` ;
  le job « Liaisons » de la CI échoue si elles ne correspondent plus.
- `.github/workflows/moteur-natif.yml` compile les quatre cibles (mises en cache selon ces
  fichiers) ; `build.yml` les récupère avant les tests et l'APK.
