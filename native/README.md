# Moteur natif (libtorrent)

L'appli compile elle-même libtorrent et ses liaisons Java au lieu d'utiliser les paquets
libtorrent4j de Maven Central, restés sur un instantané de libtorrent antérieur à la 2.1.0
(pas de disque pread multi-fils, pas les correctifs de sécurité des 2.1.1 à 2.1.3).

- `versions.properties` : versions épinglées (libtorrent, Boost, OpenSSL, NDK, SWIG). Un robot
  hebdomadaire (`veille-natif.yml`) ouvre un ticket quand une version plus récente sort.
- `build-native.sh <cible>` : compile `libtorrent4j.so` pour `android-arm64`, `android-arm`,
  `android-x86_64` (APK) ou `linux-x86_64` (tests JVM). Sortie : `native/out/<cible>/`.
  `SANITIZER=address build-native.sh linux-x86_64` : `libtorrent4j.so` et `libi2pd4j.so` seules,
  instrumentées par AddressSanitizer, avec leurs symboles, dans `native/out-address/linux-x86_64/` (robot `asan.yml`,
  jamais dans l'APK).
- `patches/libtorrent/` : nos correctifs de libtorrent, appliqués par le script après le
  téléchargement des sources (de même `patches/i2pd/`). Une empreinte de la série appliquée est
  gardée dans le `.git` des sources : si elle change (correctif ajouté ou modifié, sources
  corrigées par une version plus ancienne du script), les sources suivies sont remises comme au
  clonage (`git checkout`, `git clean` sans `-x` : les sorties de compilation ignorées restent)
  puis toute la série est réappliquée ; un dossier de travail existant se relance donc sans
  erreur. Chacun n'entre qu'avec un gain mesuré ou une fonction vérifiée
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
  comme avant (I2pDhtSamTest, I2psnarkInteropTest). Le même correctif ouvre trois sous-sessions
  de plus pour les trackers UDP sur I2P (Datagram2 pour la connexion, Datagram3 pour l'annonce,
  réponses brutes, sur un port à part) et `add_i2p_tracker_peer` ; libtorrent refuse toujours
  lui-même les adresses udp://nom.i2p, c'est `I2pUdpTracker.kt` qui leur annonce
  (I2pUdpTrackerTest, I2pDhtSamTest.torrentFindsPeersThroughAnI2pUdpTracker).
  `0005-no-holepunch-on-private-torrents.patch` : pas de perçage de NAT (ut_holepunch) pour un
  torrent privé, ni pour un torrent que l'appli a reconnu privé par son tracker (elle le marque
  disable_dht + disable_pex) : l'extension n'est pas proposée, ses messages sont ignorés et
  aucun rendez-vous n'est demandé (PrivateTorrentTest).
  `0006-remove-one-tracker.patch` : `lt::remove_tracker(handle, url)` (en-tête
  `remove_tracker.hpp`, hors de la vue de SWIG ; liaison `remove_tracker_ex` dans libtorrent.hpp) retire un seul tracker ;
  les autres gardent leur état (prochaine annonce, échecs, délai « retry in » du correctif 0003)
  et rien n'est réannoncé, alors que `replace_trackers` remet tout à zéro et réannonce partout.
  Sert à la mise au repos par torrent des trackers publics (TrackerRest). Test :
  `test_tracker_list.cpp` (test_remove), passé sur libtorrent 2.1.3 + correctifs 0001 à 0005.
  `0007-bep28-tracker-exchange.patch` : échange de trackers entre pairs (BEP 28, extension
  `lt_tex` de libtorrent 0.16 à 1.1, retirée depuis), greffon par défaut. Envoie les trackers du
  .torrent et ceux qui ont répondu (au plus 100 par message, premier envoi 5 s après la poignée de
  main, puis les ajouts chaque minute). Jamais pour un torrent privé, ni avec disable_pex, ni pour
  un torrent I2P sans mode mixte. Les adresses reçues sont contrôlées (udp/http/https, port, pas
  d'identifiants, 300 caractères) et mises en file (`pop_tex_trackers()`, liaison
  `pop_tex_trackers_ex`) : jamais ajoutées au torrent, l'appli les teste avant tout usage.
  `0008-websocket-close-on-shutdown.patch` : à l'arrêt, une connexion à un tracker WebSocket
  en cours d'établissement est fermée net, et sa fermeture polie est bornée à 2 s ; sans cela un
  tracker wss muet bloquait la fermeture de la session sans fin (ticket #112). Test :
  `FermetureWebSocketTest`.
  `0009-websocket-tracker-no-restart-after-close.patch` : une connexion à un tracker WebTorrent
  fermée ne se reconnecte plus jamais. Une réponse WebRTC prête après sa fermeture la relançait
  hors de la liste du tracker_manager, et cette connexion orpheline bloquait la fermeture de la
  session (ticket #112, second chemin). La réponse passe par la connexion suivie du même tracker
  s'il y en a une démarrée. Test : `FermetureWebRtcTest`.
  `0010-webrtc-handshake-swarm-info-hash.patch` : la poignée de main d'une connexion WebRTC met
  l'empreinte (v1 ou v2 tronquée) de l'essaim où l'autre pair nous a trouvés. Avant, un torrent
  hybride envoyait souvent la mauvaise, et la première connexion échouait (« invalid info-hash »,
  ticket #166). Test : `FermetureWebRtcTest.unPairWebRtcDUnTorrentHybrideSeConnecteDesLaPremiereOffre`.
  `0011-request-allowed-fast-after-files-checked.patch` : à la fin de la vérification des
  fichiers, les pièces « allowed fast » reçues pendant celle-ci sont demandées à un pair qui nous
  étouffe encore. Avant, rien ne partait jusqu'à son déblocage optimiste, jusqu'à 30 s plus tard
  (ticket #166, seconde cause). Test :
  `FermetureWebRtcTest.desPiecesAllowedFastRecuesPendantLaVerificationSontDemandeesEnsuite`.
  `0012-pin-v2-rehash-buffers.patch` : dans le cache disque pread, le SHA-256 d'un bloc recalculé
  depuis le cache (empreinte v2 pas encore rangée) est lu dans un tampon gardé vivant. Avant, ce
  tampon pouvait être libéré par l'écriture sur disque pendant la lecture et réutilisé par un
  autre bloc : SHA-256 faux, torrent hybride arrêté sur « v1 and v2 hashes do not describe the
  same data » (ticket #199). Test : banc C++ `tests/banc-hachage-v2.sh`.
  `0013-webrtc-after-torrent-abort.patch` : reprise de correctifs de libtorrent RC_2_1 : une
  entrée de pair est effacée par pointeur (avant, par adresse et port, celle d'une autre connexion
  WebRTC de même adresse pouvait être libérée), plus aucune signalisation, offre ni connexion
  WebRTC sur un torrent fermé, et les pairs effacés pour faire de la place sont oubliés par le
  sélecteur de pièces (tickets #110 et #114). Tests de non-régression : `FermetureWebRtcTest`,
  `SignalisationWebRtcFermeeTest`.
  `0014` à `0016` (RS-48) : reprises de libtorrent RC_2_1 sur les filtres d'IP et de ports de la
  liste des pairs : tous les pairs bloqués sont coupés avant d'en effacer un seul (avant, une
  coupure pouvait toucher une entrée déjà libérée), les pairs I2P (sans adresse IP ni port) et les
  pairs WebRTC (sans port d'écoute) ne sont plus effacés par les filtres. Tests : C++
  `tests/tests-libtorrent.sh` (`test_peer_list`), `FiltresWebRtcTest`.
  `0017-ca-certificates-from-the-app.patch` : `lt::set_ca_certificates(pem)` (en-tête
  `ca_certificates.hpp`, hors de la vue de SWIG ; liaison `set_ca_certificates_ex`) donne à chaque
  session les autorités de certification du téléphone. libtorrent ne les cherche que dans des
  fichiers de Linux de bureau, absents d'Android : tous les trackers et sources web HTTPS ou WSS
  étaient refusés. Test : `TrackerHttpsTest`.
  `0018` (OPT-14) : les négociations WebRTC en cours (offres WebTorrent) sont bornées pour toute
  l'appli, un socket chacune. Test : OffresWebRtcTest.
  `0019` (VP-1) : les sockets WebRTC suivent `listen_interfaces`, comme TCP et uTP. Test :
  AdressesAnnonceesTest.
  `0024` (TM-11) : port d'écoute partagé avec nos connexions STUN, port public annoncé en IPv4 aux
  trackers, aux pairs et à la DHT. Test : PortSansBoxBtTest.
  `0025` (VT-T15) : `second_path`, une part des connexions TCP sortantes par un second réseau. Test : SecondReseauTest.
  `0026` (CX-65) : `network_change`, pairs perdus avec l'ancien réseau rappelés aussitôt. Test : RepriseReseauTest.
  Note : `announce_entry::verified` n'est jamais mis à vrai par libtorrent 2.1 ; « a répondu »
  = un point d'annonce sans échec qui a reçu une réponse. Tests : PublicTrackersEngineTest.
  Proposer un correctif à libtorrent : seulement avec l'accord du mainteneur, un par un.
  `0020` (OPT-17) : un pair qui refuse µTP est rappelé aussitôt en TCP ;
  `0021` (OPT-16) : les pairs sont interrogés pour la DHT peu à peu (50, puis 10 par seconde) ;
  `0022` (OPT-17) : `half_open_limit`, les pairs qui n'ont pas répondu comptés à part ;
  `0023` (OPT-16) : les torrents qui démarrent ensemble partagent une rafale. Test des quatre :
  `DemarrageRapideTest`.
  `0027` (DG-71) : une copie vers un autre stockage est vidée sur ce stockage avant que son original
  soit effacé. Test : C++ `tests/tests-libtorrent.sh` (`test_copy_file`).
- `tests/` : bancs C++ des correctifs qu'un test JVM ne sait pas déclencher, compilés contre les
  bibliothèques statiques de `build-native.sh linux-x86_64` (`$WORK/bin/linux-x86_64`) et lancés
  par `moteur-natif.yml` à chaque compilation du moteur Linux. `banc-hachage-v2.sh [passages]
  [copies]` : correctif 0012, 4 copies de 300 passages par défaut en CI ; échoue sur une seule
  incohérence v1/v2, ou si plus d'un passage sur 10 échoue pour une autre raison (banc qui ne
  teste plus rien).
  `tests-libtorrent.sh [test_...]` : compile et lance des tests C++ de libtorrent avec leur cadre
  de test (par défaut `test_peer_list`, `test_dht`, `test_dht_storage`, `test_ip_filter`,
  `test_webtorrent_transfer` : correctifs 0013 à 0016, filtre d'IP en DHT et en WebRTC,
  anti-inondation IPv6 de la DHT) ; échoue sur un seul test en échec, ou arrêté après 10 min
  (`timeout 600`, fin de sa sortie affichée).
- `tunnels/` : moteur des tunnels anonymes de Tribler (LH-13), ipv8-rust-tunnels (GPL-3) au commit de
  `versions.properties` avec les correctifs `patches/ipv8-rust-tunnels/` (0001 : sans Python ;
  0002 : sans console-subscriber ; 0003 : communauté arrêtée rendue à la mémoire), notre `bencode/` (0.1.16 sans rustc-serialize, avec une limite
  d'imbrication, voir docs/CORRECTIFS.md) et sa façade JNI, compilés par `build-tunnels.sh` en `libpartagetunnels.so`
  (appelé à la fin de `build-native.sh`, même NDK). Rust : version exacte de
  `tunnels/rust-toolchain.toml`, toutes les caisses figées par `tunnels/Cargo.lock`. Côté Kotlin :
  `net-tribler`, paquet `tunnels`.
- `i2pd/` : routeur I2P intégré (i2pd, BSD-3, PurpleI2P) et son pont JNI `jni.cpp`, compilés par
  le même script en `libi2pd4j.so` avec les mêmes Boost et OpenSSL. Côté Kotlin : module `:net-i2p`.
  Correctif `patches/i2pd/0001-sam-subsession-datagram-version.patch` : dans une session MASTER,
  i2pd 3.0 envoie tous les datagrammes au format de la première sous-session créée (Datagram1) ;
  il envoie désormais chaque datagramme au format de la sous-session qui l'émet (Datagram2,
  Datagram3), ce qu'exigent les trackers UDP sur I2P. Non testable hors du réseau I2P (pas de
  tunnels sans réseau) : vérifié par relecture du code d'i2pd ; à proposer à i2pd avec l'accord
  du mainteneur.
  Correctif `patches/i2pd/0002-reseed-answer-timeout.patch` : un serveur de reseed muet ne bloque
  plus le démarrage (chien de garde de 60 s par serveur, qui ferme la connexion) ; testé par
  `I2pReseedTimeoutTest`.
  Correctif `patches/i2pd/0003-sam-datagrams-in-destination-thread.patch` : les datagrammes SAM
  partent sur le fil de leur destination (le routeur s'arrêtait d'un coup, mémoire abîmée) ; testé
  par `tests/fils-i2pd.sh [passages]` (ThreadSanitizer, 5 passages par défaut).
  Correctif `patches/i2pd/0004-sam-stop-after-its-thread.patch` : à l'arrêt du routeur, le pont SAM
  arrête son fil avant de fermer les connexions de ses clients (deux fils fermaient la même) ; testé
  par le même script.
- `../third-party/libtorrent4j` : liaisons Java (MIT, issues de aldenml/libtorrent4j) et
  fichiers SWIG. Après une montée de libtorrent, régénérer avec `swig/run-swig.sh`
  (qui lance aussi `swig/garder-parent.py` : un objet lu dans un autre garde cet autre en mémoire) ;
  le job « Liaisons » de la CI échoue si elles ne correspondent plus.
- `build-decodeurs.sh <cible>` (lot 6c, LG-18) : décodeurs logiciels du lecteur pour les trois
  cibles Android. FFmpeg (libavcodec, libavutil, libswresample, liste exacte des décodeurs dans
  `decodeurs/versions.properties`, LGPL sans partie GPL) et dav1d (AV1), en statique, puis les
  enveloppes JNI de Media3 (`decodeurs/ffmpeg`, `decodeurs/av1`, copiées de androidx/media) en
  `libffmpegJNI.so` et `libdav1dJNI.so` dans `out/decodeurs/jniLibs/<abi>/` (symboles à part dans
  `out/decodeurs/symboles/`). Le module `:third-party:media3-decodeurs` les embarque. Le script
  vérifie que chaque décodeur demandé est bien compilé. Après une montée de Media3, recopier
  `decoder_ffmpeg` et `decoder_av1` du même commit (Java et JNI).
- `.github/workflows/moteur-natif.yml` compile les quatre cibles (mises en cache selon ces
  fichiers) ; `build.yml` les récupère avant les tests et l'APK.
