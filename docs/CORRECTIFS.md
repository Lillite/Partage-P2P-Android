# Correctifs maison des moteurs natifs

*English version: [CORRECTIFS.en.md](CORRECTIFS.en.md).*

Partage P2P compile lui-même libtorrent 2.1.3 et i2pd 3.0.0.1 (`native/build-native.sh`,
versions et empreintes dans `native/versions.properties`) et leur applique les correctifs de
`native/patches/`. Ce document donne, pour chacun, le problème, ce que fait le correctif, ce qui
le justifie (mesure ou test) et l'état de sa remontée en amont.

Règles :

- un correctif n'entre qu'avec un **gain mesuré** ou une **fonction vérifiée par un test** ;
- il est appliqué une seule fois, dans l'ordre des numéros, après le téléchargement vérifié des
  sources ; la compilation échoue s'il ne s'applique plus (montée de version) ;
- les liaisons Java (`third-party/libtorrent4j`, SWIG) sont régénérées quand un correctif ajoute
  une fonction ; le job « Liaisons SWIG à jour » de `moteur-natif.yml` échoue sinon ;
- **remontée en amont** : aucun correctif n'a encore été proposé à libtorrent ou à i2pd. Chacun
  ne le sera qu'avec l'accord du mainteneur, un par un.

Le contrôle `verifier-origines.py` exige une section ici pour chaque fichier de `native/patches/`.

## Vue d'ensemble

| Correctif | Lignes (+/−) | Fichiers touchés | Justification |
|---|---|---|---|
| libtorrent 0001-udp-receive-buffer-floor | +16 / −0 | `aux_/set_socket_buffer.hpp`, `session_impl.cpp` | mesure : uTP de 89 à 800 Mbit/s (médianes) |
| libtorrent 0002-peer-info-webrtc-flag | +5 / −0 | `peer_info.hpp`, `bt_peer_connection.cpp` | fonction : `PeerFlagsTest` |
| libtorrent 0003-bep31-tracker-retry-in | +20 / −2 | `announce_entry.cpp`, `http_tracker_connection.cpp` | fonction : `TrackerRetryTest` |
| libtorrent 0004-i2p-datagram-subsessions-and-i2p-dht | +450 / −9 | `i2p_stream.*`, `extensions/i2p_dht.*`, `session_params.cpp`, CMake, Jamfile | fonction : `I2pDhtSamTest`, `I2psnarkInteropTest`, `I2pUdpTrackerTest` |
| libtorrent 0005-no-holepunch-on-private-torrents | +20 / −2 | `aux_/torrent.hpp`, `bt_peer_connection.cpp`, `peer_connection.cpp` | protection des torrents privés : `PrivateTorrentTest` |
| libtorrent 0006-remove-one-tracker | +94 / −0 | `remove_tracker.hpp`, `aux_/torrent.hpp`, `aux_/tracker_list.hpp`, `tracker_list.cpp`, `torrent.cpp`, `test_tracker_list.cpp` | fonction : test C++ `test_remove`, `ActionsTest` |
| libtorrent 0007-bep28-tracker-exchange | +298 / −0 | `extensions/lt_tex.*`, `session_params.cpp`, CMake, Jamfile | fonction : `PublicTrackersEngineTest` |
| libtorrent 0008-websocket-close-on-shutdown | +36 / −1 | `websocket_stream.cpp` | fonction : `FermetureWebSocketTest` |
| libtorrent 0009-websocket-tracker-no-restart-after-close | +47 / −1 | `aux_/websocket_tracker_connection.hpp`, `aux_/tracker_manager.hpp`, `websocket_tracker_connection.cpp`, `tracker_manager.cpp`, `websocket_stream.cpp` | fonction : `FermetureWebRtcTest` |
| libtorrent 0010-webrtc-handshake-swarm-info-hash | +33 / −1 | `aux_/rtc_signaling.hpp`, `aux_/rtc_stream.hpp`, `rtc_signaling.cpp`, `websocket_tracker_connection.cpp`, `torrent.cpp` | fonction : `FermetureWebRtcTest.unPairWebRtcDUnTorrentHybrideSeConnecteDesLaPremiereOffre` |
| libtorrent 0011-request-allowed-fast-after-files-checked | +7 / −1 | `torrent.cpp` | fonction : `FermetureWebRtcTest.desPiecesAllowedFastRecuesPendantLaVerificationSontDemandeesEnsuite` |
| libtorrent 0012-pin-v2-rehash-buffers | +43 / −7 | `aux_/disk_cache.hpp`, `disk_cache.cpp`, `pread_disk_io.cpp` | intégrité : banc C++ `native/tests/banc-hachage-v2.sh` (CI du moteur Linux) |
| libtorrent 0013-webrtc-after-torrent-abort | +86 / −29 | `aux_/rtc_signaling.hpp`, `rtc_signaling.cpp`, `torrent.cpp`, `peer_list.cpp`, `tracker_manager.cpp` | reprise de libtorrent RC_2_1 ; non-régression : `FermetureWebRtcTest.deuxConnexionsWebRtcEntreLesMemesSessionsSeFermentSansErreur`, `SignalisationWebRtcFermeeTest` |
| libtorrent 0014-ip-filter-disconnect-before-erase | +149 / −99 | `aux_/peer_list.hpp`, `peer_list.cpp`, `torrent.cpp`, `test_peer_list.cpp` | reprise de libtorrent RC_2_1 (RS-48) ; tests C++ `test_peer_list` (`native/tests/tests-libtorrent.sh`) |
| libtorrent 0015-ip-port-filter-skip-i2p-peers | +122 / −12 | `peer_list.cpp`, `session_impl.cpp`, `torrent.cpp`, `test_peer_list.cpp` | reprise de libtorrent RC_2_1 (RS-48) ; tests C++ `test_peer_list` (`native/tests/tests-libtorrent.sh`) |
| libtorrent 0016-port-filter-skip-webrtc-peers | +63 / −0 | `peer_list.cpp`, `test_peer_list.cpp` | reprise de libtorrent RC_2_1 (RS-48) ; tests C++ `test_peer_list`, `FiltresWebRtcTest.ignorerLesPortsPrivilegiesNeCoupePasUnPairWebRtc` |
| libtorrent 0017-ca-certificates-from-the-app | +67 / −0 | `ca_certificates.hpp`, `session_impl.cpp` | `TrackerHttpsTest` (DG-39) |
| libtorrent 0018-bound-webrtc-negotiations | +71 / −1 | `rtc_signaling.cpp`, `rtc_signaling.hpp` | mesure : 60 torrents et 4 trackers WebTorrent, 4 808 sockets à la fois → 776 ; `OffresWebRtcTest` |
| libtorrent 0020-retry-over-tcp-after-utp | +39 / −10 | `peer_list.hpp`, `torrent.hpp`, `peer_connection.cpp`, `peer_list.cpp`, `torrent.cpp` | `DemarrageRapideTest.aPeerWithoutUtpIsCalledOverTcpAtOnce` (OPT-17) |
| libtorrent 0021-pace-dht-pings-to-peers | +33 / −1 | `session_impl.hpp`, `session_interface.hpp`, `session_impl.cpp`, `torrent.cpp` | `DemarrageRapideTest.peersAreAskedForTheDhtLittleByLittle` (OPT-16) |
| libtorrent 0022-unanswered-connections-apart | +48 / −12 | `torrent.hpp`, `peer_connection.cpp`, `settings_pack.cpp`, `torrent.cpp` | `DemarrageRapideTest.silentPeersNoLongerHoldEveryPlace`, `theMaximumPerTorrentStillHolds`, `theMaximumHoldsWhenPeersCallUsToo` (OPT-17) |
| libtorrent 0023-one-connect-boost-for-all-torrents | +16 / −1 | `session_impl.hpp`, `session_interface.hpp`, `torrent.cpp` | `DemarrageRapideTest.torrentsStartedTogetherShareTheBurst` (OPT-16) |
| libtorrent 0025-second-path-over-another-network | +545 / −15 | `second_path.cpp`, `torrent.cpp`, `peer_connection.cpp`, `session_impl.cpp`, `settings_pack.cpp`, `session_stats.cpp` | `SecondReseauTest` (VT-T15) |
| libtorrent 0019-webrtc-follows-listen-interfaces | +42 / −0 | `rtc_signaling.cpp` | `AdressesAnnonceesTest` (VP-1) |
| libtorrent 0024-shared-listen-port-and-announce-port | +82 / −5 | `session_impl.cpp`, `bt_peer_connection.cpp`, `kademlia/node.cpp` | `PortSansBoxBtTest` (TM-11) |
| libtorrent 0026-call-peers-again-after-a-network-change | +97 / −1 | `session_impl.cpp`, `torrent.cpp`, `peer_list.cpp`, `settings_pack.cpp` | `RepriseReseauTest`, `NetworkChangeSettingTest` (CX-65) |
| libtorrent 0027-flush-a-copied-file-before-its-original-goes | +76 / −0 | `copy_file.cpp`, `test_copy_file.cpp` | données : tests C++ `test_copy_file` (`native/tests/tests-libtorrent.sh`, CI du moteur Linux) (DG-71) |
| i2pd 0001-sam-subsession-datagram-version | +21 / −3 | `Datagram.cpp`, `Datagram.h`, `SAM.cpp` | conformité SAM 3.3 : relecture du code d'i2pd (non testable sans réseau I2P) |
| i2pd 0002-reseed-answer-timeout | +48 / −0 | `Reseed.cpp`, `Reseed.h` | démarrage jamais bloqué : `I2pReseedTimeoutTest` |
| i2pd 0003-sam-datagrams-in-destination-thread | +22 / −7 | `SAM.cpp`, `Datagram.cpp` | plantage natif : `native/tests/fils-i2pd.sh` (ThreadSanitizer, CI du moteur Linux) |
| i2pd 0004-sam-stop-after-its-thread | +3 / −2 | `SAM.cpp` | plantage natif : `native/tests/fils-i2pd.sh` (ThreadSanitizer, CI du moteur Linux) |
| ipv8-rust-tunnels 0002-console-subscriber-retire | +0 / −1 | `Cargo.toml` | sécurité et poids : 49 caisses en moins, dont humantime (abandonnée) ; 9 tests du moteur |
| ipv8-rust-tunnels 0003-communaute-arretee-liberee | +26 / −17 | `engine.rs`, `hiddenservices.rs`, `tasks.rs`, `tunnels.rs`, `tests/common.rs` | mémoire : une communauté arrêtée est rendue ; `cargo test -p partage-tunnels` (`a_stopped_community_is_freed`) |
| bencode sans rustc-serialize (`native/bencode`) | +96 / −1373 | `src/lib.rs`, `src/util.rs`, `src/streaming.rs` | sécurité : un paquet DHT ne peut plus arrêter l'appli (imbrication, entrée tronquée, longueur ou nombre énorme) ; `cargo test -p bencode` |

Les tests cités sont dans `net-bittorrent/src/test/kotlin/fr/lillite/partage/bittorrent/` (et
`…/bittorrent/i2p/` pour I2P) ; ils tournent à chaque pull request contre la bibliothèque native
compilée pour `linux-x86_64`.

## libtorrent

### 0001-udp-receive-buffer-floor

- **Problème.** Un seul socket UDP porte toutes les connexions uTP et la DHT. Le tampon de
  réception par défaut du système (environ 200 Ko) déborde sous charge ; uTP (LEDBAT) prend ces
  pertes pour de la congestion et réduit son débit.
- **Correctif.** Quand aucune taille n'est réglée (`recv_socket_buffer_size = 0`), demander au
  moins 2 Mo de tampon de réception pour ce socket ; le noyau plafonne la valeur (`rmem_max`).
- **Mesure** (`PerformanceTest`, deux sessions locales) : uTP passe de 89 Mbit/s en médiane, avec
  pertes, à 800 Mbit/s stables. Avec un plafond système de 256 Ko (valeur d'Android d'origine,
  souvent relevée par les fabricants), la médiane reste 800 Mbit/s, avec 2 essais sur 5 plus lents.
- **Amont.** Non proposé.

### 0002-peer-info-webrtc-flag

- **Problème.** `peer_info` ne permet pas de savoir qu'un pair est joint par WebRTC (WebTorrent).
- **Correctif.** Nouveau drapeau `peer_info::rtc_socket` (bit 21), posé quand la connexion est un
  canal de données WebRTC (si libtorrent est compilé avec `TORRENT_USE_RTC`).
- **Vérification.** `PeerFlagsTest` ; l'onglet Pairs affiche « WebTorrent ».
- **Amont.** Non proposé.

### 0003-bep31-tracker-retry-in

- **Problème.** Un tracker en échec peut demander lui-même un délai avant la prochaine tentative
  (clé `retry in` du BEP 31, en minutes, ou `never`). libtorrent 2.1 l'ignore et réessaie selon son
  propre calendrier, ce qui revient à insister auprès d'un tracker qui demande d'attendre.
- **Correctif.** Lecture de `retry in` dans une réponse d'échec : nombre de minutes, ou `never`
  traité comme 7 jours. Sans la clé, l'attente habituelle reste. Le plancher de 5 minutes
  (`min_announce_interval`) s'applique toujours. Les assertions de bornes sont adaptées.
- **Vérification.** `TrackerRetryTest`.
- **Amont.** Non proposé.

### 0004-i2p-datagram-subsessions-and-i2p-dht

- **Problème.** libtorrent ne parle à I2P qu'en flux (SAM `STREAM`) : pas de DHT I2P, pas de
  trackers UDP sur I2P, donc des essaims I2P réduits aux trackers HTTP et aux échanges de pairs.
- **Correctif.** Avec un routeur SAM 3.3 (i2pd, I2P Java), la session I2P devient une session
  `MASTER` qui porte la sous-session de flux habituelle et deux sous-sessions de datagrammes
  (signés sur le port de requêtes, bruts sur le port + 1), renvoyées vers des ports locaux de
  l'appli. Ajoute l'extension `i2p_dht` d'i2psnark (les pairs I2P s'échangent les ports de leur
  DHT) et `add_i2p_dht_peer`. La DHT I2P elle-même est écrite en Kotlin
  (`net-bittorrent/…/i2p/`). Trois sous-sessions de plus servent aux trackers UDP sur I2P
  (Datagram2 pour la connexion, Datagram3 pour l'annonce, réponses brutes, port à part) avec
  `add_i2p_tracker_peer`. libtorrent refuse toujours lui-même les adresses `udp://….i2p` ; c'est
  le code Kotlin qui leur annonce. Un routeur plus ancien garde la session de flux simple.
- **Vérification.** `I2pDhtSamTest` (pont SAM simulé, y compris
  `torrentFindsPeersThroughAnI2pUdpTracker`), `I2psnarkInteropTest` (contre le code d'i2psnark,
  client BitTorrent du projet I2P), `I2pUdpTrackerTest` (tracker simulé) ; le vrai routeur i2pd
  est démarré par `I2pRouterTest`.
- **Amont.** Non proposé ; c'est le plus gros correctif.

### 0005-no-holepunch-on-private-torrents

- **Problème.** Le perçage de NAT (`ut_holepunch`) fait passer des rendez-vous par des pairs
  tiers. Sur un torrent privé, toute découverte de pairs hors du tracker est proscrite (BEP 27).
  L'appli reconnaît aussi comme privés des torrents sans drapeau mais dont le tracker est connu
  comme privé ; elle les marque `disable_dht` et `disable_pex`.
- **Correctif.** `holepunch_disabled()` vrai pour un torrent au drapeau privé ou marqué à la fois
  `disable_dht` et `disable_pex` : l'extension n'est pas proposée, ses messages sont ignorés et
  aucun rendez-vous n'est demandé.
- **Vérification.** `PrivateTorrentTest`.
- **Amont.** Non proposé.

### 0006-remove-one-tracker

- **Problème.** libtorrent ne sait que remplacer toute la liste de trackers (`replace_trackers`),
  ce qui remet à zéro l'état de chacun (prochaine annonce, échecs, délai `retry in` du correctif
  0003) et réannonce partout. La mise au repos par torrent des trackers publics défaillants a
  besoin d'en retirer un seul.
- **Correctif.** `lt::remove_tracker(handle, url)` (en-tête `remove_tracker.hpp`, hors de la vue
  de SWIG ; liaison `remove_tracker_ex`) retire un tracker ; les autres gardent leur état et rien
  n'est réannoncé.
- **Vérification.** Test C++ `test_tracker_list.cpp` (`test_remove`), passé sur libtorrent 2.1.3
  avec les correctifs 0001 à 0005 ; côté appli, `ActionsTest` (retrait d'un tracker, les
  autres restent).
- **Amont.** Non proposé.

### 0007-bep28-tracker-exchange

- **Problème.** L'échange de trackers entre pairs (BEP 28, extension `lt_tex` de libtorrent 0.16
  à 1.1) a été retiré de libtorrent. Il aide un torrent public à trouver des trackers vivants.
- **Correctif.** Greffon `lt_tex` par défaut : envoie les trackers du .torrent et ceux qui ont
  répondu (au plus 100 par message, premier envoi 5 s après la poignée de main, puis les ajouts
  chaque minute). Jamais pour un torrent privé, ni avec `disable_pex`, ni pour un torrent I2P sans
  mode mixte. Les adresses reçues sont contrôlées (udp, http ou https, port, pas d'identifiants,
  300 caractères au plus) et mises en file (`pop_tex_trackers()`, liaison `pop_tex_trackers_ex`) :
  jamais ajoutées directement au torrent, l'appli les teste avant tout usage.
- **Note.** `announce_entry::verified` n'est jamais mis à vrai par libtorrent 2.1 ; « a répondu »
  signifie ici un point d'annonce sans échec qui a reçu une réponse.
- **Vérification.** `PublicTrackersEngineTest`.
- **Amont.** Non proposé. L'extension avait été retirée en amont pour des abus : la validation des
  adresses reçues et la file de test sont la réponse à ce risque.

### 0008-websocket-close-on-shutdown

- **Problème** (ticket #112). À l'arrêt de la session, `websocket_stream::close()` (connexions aux
  trackers WebSocket, WebTorrent) laissait en suspens, sans limite de temps, soit la connexion en
  cours (résolution, TCP, TLS ou poignée de main WebSocket : un tracker qui accepte la connexion et
  ne répond pas), soit la fermeture polie (un tracker connecté qui ne renvoie jamais la trame de
  fermeture). Le fil réseau de la session ne s'arrêtait alors jamais : `delete_session` ne rendait
  pas la main et l'arrêt de l'appli se figeait. En CI, cela dépendait des trackers wss publics
  ajoutés aux torrents des tests (environ 30 % des exécutions de certains tests).
- **Correctif.** Pendant la connexion (TCP, TLS ou poignée de main WebSocket), `close()` ferme la
  socket sous-jacente, ce qui termine l'opération en cours ; une résolution de nom en cours n'est
  pas annulée ici (la session arrête son résolveur), mais l'étape suivante ne démarre plus après
  `close()`. Une fois connecté, la fermeture polie reste, bornée à 2 secondes.
- **Vérification.** `FermetureWebSocketTest`, deux trackers ws:// locaux (l'un muet dès la
  connexion, l'autre muet après la poignée de main) : fermeture bloquée plus de 60 s sans le
  correctif ; 0,8 s et 2 s avec. Trois cas ajoutés ensuite, verts avec le correctif (2 à 2,6 s) :
  tracker wss:// (TLS, certificat de test auto-signé) muet après la poignée de main, tracker
  wss:// qui renvoie sa trame de fermeture sans jamais fermer TLS, et tracker ws:// qui renvoie sa
  trame de fermeture sans fermer TCP.
- **Amont.** Non proposé (à proposer avec l'accord du mainteneur).

### 0009-websocket-tracker-no-restart-after-close

- **Problème** (ticket #112, second chemin, vu en CI dans `PerformanceTest` le 15 déc.). Quand un
  tracker WebTorrent relaie une offre WebRTC, libtorrent prépare la réponse en arrière-plan puis
  appelle `start()` sur la connexion au tracker pour l'envoyer. Si cette connexion a été fermée
  entre-temps (tracker qui coupe, erreur de lecture ou d'écriture), `start()` ouvrait une nouvelle
  connexion WebSocket que le `tracker_manager` ne connaissait plus (elle avait quitté sa liste à la
  fermeture). Personne ne la fermait jamais, pas même l'arrêt de la session : son ping de maintien
  toutes les 10 s et sa lecture en attente gardaient le fil réseau vivant, et `delete_session` ne
  rendait jamais la main. Le relevé Asio de la CI montrait exactement cela : une lecture TLS et une
  minuterie de maintien `websocket_stream` en attente, liste `m_websocket_conns` vide.
- **Correctif.**
  - `websocket_tracker_connection::close()` marque la connexion fermée pour de bon (`m_closed`) ;
    ensuite `start()` et `queue_answer()` ne font plus rien (une connexion fermée ne se reconnecte
    jamais). `queue_request()` vérifie en débogage qu'on ne lui confie rien après fermeture.
  - Une réponse prête après la fermeture n'est pas perdue quand c'est possible : elle est confiée
    au `tracker_manager` (`forward_rtc_answer`), qui l'envoie par la connexion qu'il suit pour la
    même adresse de tracker si elle est démarrée. Il n'ouvre jamais de connexion pour cela et ne
    fait rien pendant l'arrêt. Sans connexion suivie, la réponse est abandonnée : l'offre du pair
    distant expire chez lui et la prochaine annonce apporte de nouvelles offres. Avant, cette
    réponse partait par la connexion orpheline, qui fuyait et bloquait l'arrêt.
  - `websocket_stream::arm_keepalive()` ne réarme plus la minuterie de maintien après la
    fermeture (une écriture ou un ping terminés après `close()` la réarmaient : jusqu'à 10 s
    d'attente en plus à l'arrêt).
- **Vérification.**
  `FermetureWebRtcTest.uneReponseWebRtcPreteApresLaCoupureDuTrackerNeBloquePasLaFermeture` : un
  tracker WebTorrent local relaie au seeder l'offre du leecher puis ferme son émission vers lui. Le
  seeder répond parfois avant de voir la coupure (sa réponse passe alors par la connexion coupée) :
  le test enchaîne les essais jusqu'à deux où la fenêtre est atteinte (aucune réponse par la
  connexion coupée, ce qui est une déduction : une réponse abandonnée et une réponse jamais
  produite ne se distinguent pas de l'extérieur), et échoue s'il n'en voit aucun. Sans le correctif, la réponse arrive par une
  connexion ouverte après la coupure dès le premier essai et la fermeture du seeder reste bloquée
  plus de 60 s ; avec, aucune réponse orpheline et fermeture en 0,8 s. Les trois autres tests de
  la classe et les cinq de `FermetureWebSocketTest` restent verts. La transmission par
  `forward_rtc_answer` n'a pas de test dédié (il faudrait qu'une nouvelle connexion au même
  tracker soit déjà démarrée dans la fraction de seconde où la réponse se prépare) : elle est
  couverte par la relecture.
- **Amont.** Non proposé (à proposer avec l'accord du mainteneur).

### 0010-webrtc-handshake-swarm-info-hash

- **Problème** (ticket #166, test `FermetureWebRtcTest` intermittent en CI le 16 déc.). Un torrent
  hybride (v1 + v2) est annoncé sous ses deux empreintes : la v1 et la v2 tronquée. Deux pairs qui
  se trouvent par un tracker WebTorrent se relient en WebRTC, puis envoient tous deux leur poignée
  de main BitTorrent au même moment. Aucun ne peut donc reprendre l'empreinte choisie par l'autre,
  comme le fait le côté qui reçoit une connexion TCP. Chacun mettait l'empreinte tirée de la fiche
  du pair (`protocol_v2`). Pour une connexion WebRTC, cette fiche ne dit pas dans quel essaim
  l'autre pair nous a trouvés : elle vaut faux à la création et peut garder la valeur d'une
  connexion précédente au même pair. Un seeder hybride envoyait ainsi l'empreinte v1 à un leecher
  venu d'un magnet à l'empreinte v2 tronquée, qui ne connaît qu'elle : « invalid info-hash ». La
  première connexion échouait à chaque fois, et seule l'offre suivante, 30 s plus tard, passait.
  En CI, il arrivait qu'aucune offre ne passe dans le délai de 120 s du test. Relevé du journal de
  libtorrent en local : `received invalid info_hash` sur la première connexion, puis une connexion
  réussie à l'annonce suivante.
- **Correctif.** L'empreinte de l'annonce par laquelle l'offre ou la réponse est arrivée est gardée
  avec elle (`rtc_offer::info_hash`, `rtc_answer::info_hash`, posées par
  `websocket_tracker_connection`). Elle est conservée dans la connexion de `rtc_signaling` et
  transmise dans `rtc_stream_init`. `torrent::on_rtc_stream()` règle ensuite `protocol_v2` du pair
  selon cet essaim (vrai seulement si le torrent a une v2 et que l'empreinte est sa v2 tronquée),
  avant de créer la connexion. Une empreinte inconnue (tout à zéro) laisse le comportement
  d'avant.
- **Vérification.** `FermetureWebRtcTest.unPairWebRtcDUnTorrentHybrideSeConnecteDesLaPremiereOffre` :
  seeder d'un torrent hybride et leecher venu d'un magnet, une fois à l'empreinte v1 et une fois à
  la v2 tronquée. Le fichier doit arriver en moins de 20 s, donc avant la deuxième annonce. En
  local : 30,1 s à chaque fois sans le correctif (cas v2 tronquée), 1,0 s avec, sur 51 échanges.
  Le tracker du test garde désormais toutes les empreintes annoncées sur une même connexion, comme
  un vrai tracker. En cas d'échec, le test donne un relevé daté de la signalisation : offres,
  réponses et candidats ICE.
- **Amont.** Non proposé (à proposer avec l'accord du mainteneur).

### 0011-request-allowed-fast-after-files-checked

- **Problème** (ticket #166 rouvert le 22 déc. : le test du torrent hybride restait lent une fois
  sur huit environ avec 0010, 10 fois sur 82 en local). La connexion WebRTC s'ouvrait et les
  poignées de main passaient, puis plus rien pendant 29 s. Journal complet de libtorrent : le
  seeder étouffe encore le leecher (choke) et lui envoie ses pièces « allowed fast », celles qu'un
  pair étouffé peut demander quand même. Quand elles arrivent pendant que le leecher vérifie ses
  fichiers (juste après les métadonnées), elles sont gardées mais ne peuvent pas être demandées.
  À la fin de la vérification, `torrent::files_checked()` ne demande des blocs qu'aux pairs qui ne
  nous étouffent plus. Rien ne partait donc, et le seeder ne libérait pas de place : avec le choker
  « rate based », une seule place, réservée au déblocage optimiste, qui revient toutes les 30 s.
  Quand les pièces arrivaient après la vérification, `peer_is_interesting()` les demandait tout de
  suite (cas normal, 1,0 s). Le défaut ne dépend ni de WebRTC ni des torrents hybrides : il touche
  tout pair, et surtout un fichier déjà présent (vérification plus longue). Toujours présent dans
  libtorrent RC_2_1 et master (vérifié le 22 déc.).
- **Correctif.** Dans `torrent::files_checked()`, un pair intéressant qui nous étouffe encore mais
  a des pièces « allowed fast » reçoit aussi ses demandes, même règle que `peer_is_interesting()`.
  `request_a_block()` ne choisit alors que parmi ces pièces.
- **Vérification.** `FermetureWebRtcTest.desPiecesAllowedFastRecuesPendantLaVerificationSontDemandeesEnsuite` : le leecher a déjà un fichier de 64 Mo du même nom, abîmé, vérifié en
  entier après les métadonnées, donc les pièces « allowed fast » arrivent toujours pendant la
  vérification. Les premiers blocs doivent arriver en moins de 10 s (sans le correctif, ils
  attendent le déblocage optimiste du seeder, compté toutes les 30 s depuis le démarrage de sa
  session). En local : 30,0 s sans le
  correctif (30,0 et 30,1 s, 2 fois sur 2), 1,0 s avec (5 fois sur 5, métadonnées et vérification comprises).
  Le test hybride de 0010 passe 30 fois sur 30 avec 0011 (10 lents sur 82 avant).
- **Amont.** Non proposé (à proposer avec l'accord du mainteneur).

### 0012-pin-v2-rehash-buffers

- **Problème** (ticket #199 : `StartTest.firstDataComesQuicklyDespiteDeadPeers` tombait environ
  une fois sur cent en CI, torrent arrêté sur « v1 and v2 hashes do not describe the same data »).
  Reproduit hors de la JVM par un banc C++ (seeder et leecher pread, torrent hybride de 4 Mio par
  magnet, fichier renommé à la réception des métadonnées) : environ 2 passages sur 100 sous charge.
  Relevé de chaque empreinte : le SHA-1 de chaque pièce et les données sur le disque sont justes,
  mais un SHA-256 de bloc est faux (le bloc 205 reçoit celui du bloc 222, un autre bloc une
  empreinte inconnue). Le leecher n'a reçu aucune couche de l'arbre v2 du seeder (téléchargement
  trop rapide) : il vérifie tout le fichier d'un coup au dernier bloc, et l'échec retombe sur
  cette dernière pièce. L'arbre de Merkle lui-même est hors de cause (2 000 ordres de pose des
  bonnes empreintes testés à part, tous justes).
- **Cause.** Dans le cache disque pread, le SHA-256 de chaque bloc est calculé à part (file
  `m_v2_hash_queue`). Quand une tâche de hachage arrive et que le SHA-256 d'un bloc n'est pas
  encore rangé, `do_job(hash)` le recalcule depuis le tampon du cache (`hash_piece()`). Or
  `hash_piece()` ne protège les tampons qu'à partir du curseur SHA-1 (`hasher_cursor`), et dans un
  torrent hybride ce bloc est souvent déjà haché en SHA-1. L'écriture sur disque
  (`flush_piece_impl`) libère donc son tampon pendant la lecture, et la réserve de tampons le donne
  à un autre bloc reçu entre-temps. Un renommage (barrière disque qui retient les écritures puis
  les insère d'un coup) ou une forte charge élargissent la fenêtre. AddressSanitizer ne le voit
  pas : la lecture se fait dans l'assembleur SHA-256 d'OpenSSL, non instrumenté. Toujours présent
  dans libtorrent RC_2_1 (vérifié le 23 déc.).
- **Correctif.** `hash_piece()` reçoit le premier bloc que la tâche relira (le premier SHA-256
  manquant) et le garde dans `read_cursor` tant qu'elle tient le drapeau de hachage. L'écriture sur
  disque et la file v2 gardent vivants les tampons à partir de `min(hasher_cursor, read_cursor)`
  au lieu de `hasher_cursor`. Le compte des blocs non hachés en SHA-1 ne change pas.
- **Vérification.** `native/tests/banc-hachage-v2.sh` (source `native/tests/hachage-v2.cpp`),
  lancé par `moteur-natif.yml` à chaque compilation du moteur Linux : 4 copies en parallèle,
  300 passages chacune, aucune incohérence admise. En local : 1 incohérence sur 600 sans le
  correctif avec ce banc, 26 sur 1 200 avec le banc instrumenté du ticket ; 0 sur 1 200 avec le
  correctif, et 0 sur 1 200 avec le banc instrumenté. Un test Kotlin passant par le moteur de l'appli
  ne déclenche pas la course (0 sur 150 sans le correctif) : le banc est donc en C++.
- **Amont.** Non proposé (à proposer avec l'accord du mainteneur).

### 0013-webrtc-after-torrent-abort

- **Problème** (tickets #110 et #114 : plantages natifs SIGSEGV en CI, dans des tests où des
  sessions se croisent en WebRTC par les trackers WebTorrent publics). Le relevé lisible du 22 déc.
  montre une écriture dans une entrée de pair WebRTC déjà libérée (`prev_amount_download`, écrit
  par `torrent::remove_peer`, aux mêmes octets que le pointeur de la liste libre de boost::pool),
  puis une liste libre du pool `rtc_peer` corrompue (`torrent_peer_allocator::allocate_peer_entry`).
  Le test nommé dans ce relevé n'annonce à aucun tracker WebSocket : la session abîmée est sans
  doute celle d'un autre test encore ouvert dans la même JVM. Chemin le plus probable : avec
  plusieurs connexions par IP (le préréglage de l'appli), deux connexions WebRTC entre les mêmes
  sessions ont deux entrées de même adresse et de même port (0 pour un pair WebRTC) ; quand l'une
  est fermée (même peer id), `peer_list::erase_peer(torrent_peer*)` cherche l'entrée par adresse et
  port et peut libérer celle de la connexion restante, qui écrit ensuite dedans à sa fermeture.
  Autres défauts du même chemin dans libtorrent 2.1.3 : `torrent::abort()` ferme la signalisation
  mais la garde ; une offre, une réponse ou un canal de données arrivés ensuite sont encore traités
  (le dernier crée une entrée de pair et une connexion sur le torrent en cours de fermeture) ; une
  demande d'offres recrée la signalisation ; une offre générée après `close()` lit `m_torrent`
  (pointeur brut, détruit si le torrent l'est déjà) et compte dans le premier lot d'offres en
  attente, pas forcément le sien ; `torrent::on_rtc_stream()` n'appelle pas `peers_erased()` quand
  `add_rtc_peer()` a effacé des pairs pour faire de la place, et le sélecteur de pièces et le module
  smart ban gardent alors des pointeurs vers des entrées libérées.
- **Correctif.** Reprise des correctifs de la branche RC_2_1 de libtorrent (vérifiée le 23 déc.) :
  `erase_peer(torrent_peer*)` cherche l'entrée par pointeur ; `abort()` ferme puis libère la
  signalisation ; `generate_rtc_offers()`, `on_rtc_offer()`, `on_rtc_answer()` et `on_rtc_stream()`
  ne font plus rien après `abort()` ; `peers_erased()` après `add_rtc_peer()` ; chaque connexion
  sortante porte son lot d'offres (`offer_batch` partagé), une offre arrivée après la fermeture de
  sa connexion est ignorée, `close()` prévient les lots en attente (`operation_aborted`), le
  destructeur n'appelle plus `close()`, une connexion fermée avant que son offre soit prête compte
  comme échec dans son lot ; `tracker_manager` traite `operation_aborted` comme un refus (pas
  d'annonce WebSocket sans offres pour un torrent retiré, ni pendant l'arrêt de la session).
  L'empreinte de l'essaim de 0010 est gardée. Non repris (dépendent d'autres changements amont) :
  le refus des torrents SSL dans `rtc_allowed()`, `disconnect_and_erase()` des filtres d'IP et de
  ports (repris depuis dans 0014).
- **Vérification.** La course n'a pas été reproduite à la demande : le poste local ne joint pas
  les trackers publics, et le nouveau test
  `FermetureWebRtcTest.deuxConnexionsWebRtcEntreLesMemesSessionsSeFermentSansErreur` (deux
  sessions avec plusieurs connexions par IP, transfert puis fermeture, 3 fois) passe aussi avec
  l'ancien moteur, même compilé avec AddressSanitizer et un pool sans recyclage. Il reste en
  non-régression. En local avec 0013 : `FermetureWebRtcTest` (7 tests),
  `SignalisationWebRtcFermeeTest` (2) et `PerformanceTest` verts. Les tickets restent ouverts tant
  que la CI n'a pas tourné assez longtemps sans rechute.
- **Amont.** Déjà corrigé dans libtorrent RC_2_1 (correctifs repris).

### Nouveautés amont de RS-48 (filtres, DHT, I2P par torrent)

Le cahier RS (RS-48) demandait de reprendre de libtorrent, sans changer de version (accord du fil
BitTorrent : pas avant libtorrent 2.1.4 ou 2.2), le filtre d'IP appliqué aux pairs WebRTC et aux
nœuds DHT, la protection de la DHT contre l'inondation par un même préfixe IPv6, et les drapeaux
I2P par torrent. Relevé sur la branche RC_2_1 de libtorrent le 24 déc. :

- **déjà dans libtorrent 2.1.3**, donc déjà dans le moteur, sans correctif :
  [« apply the IP filter to WebRTC peers »](https://github.com/arvidn/libtorrent/commit/4e0cd613c871a408b9fe1a43bf7fe3874c45f9ae) (4e0cd613),
  [« apply IP filter to DHT traffic »](https://github.com/arvidn/libtorrent/commit/abc121b1e91ee876552e048b5d19eccc8e05f299) (abc121b1, dès 2.1.1, réglage
  `apply_filter_to_dht` vrai par défaut) et
  [« mitigate IPv6 flooding of the DHT »](https://github.com/arvidn/libtorrent/commit/6089cdeead62cea6a610d2006c5496952ac9a972) (6089cdee : 16 pairs au plus par /56 IPv6 et
  par torrent dans le stockage DHT). Leurs tests amont (`test_webtorrent_transfer`, `test_dht`,
  `test_dht_storage`) passent sur libtorrent 2.1.3 avec nos correctifs 0001 à 0016 (en local, en
  mode debug avec AddressSanitizer, et en CI par `native/tests/tests-libtorrent.sh`) ;
- **repris** : les trois correctifs amont postérieurs à 2.1.3 qui corrigent ces filtres sur la
  liste des pairs (0014 à 0016 ci-dessous) ;
- **non repris** : [« new controls for i2p torrents and mixed mode, per torrent »](https://github.com/arvidn/libtorrent/commit/5a3b1433d5201c06b03593309858d35d9356a847)
  (5a3b1433 : drapeaux `allow_i2p_peers` et `allow_clearnet_peers`, et PEX I2P sur tout torrent qui
  admet I2P). Raisons : la décision de RS-48 ne les garde que si un banc montre un gain, et ce banc
  n'est pas faisable en CI (il faut le vrai réseau I2P, sans tunnels hors ligne) ; le changement
  touche l'API publique (`torrent_flags`, deux bits nouveaux, `torrent_handle`, données de reprise)
  et les liaisons SWIG ; l'appli a déjà son modèle (marque `I2P_TORRENT` par torrent et réglage
  `i2pMixed` de session, libtorrent `allow_i2p_mixed`), qui couvre « I2P seul » et « mixte ». Le
  gain attendu (mixte pour un torrent, I2P seul pour un autre, au même moment ; PEX I2P sur un
  torrent ordinaire) arrivera avec la montée en 2.1.4 ou 2.2.

### 0014-ip-filter-disconnect-before-erase

- **Problème.** `peer_list::apply_ip_filter()` et `apply_port_filter()` (appelés quand le filtre
  d'IP change, quand le filtre de ports change ou quand « Ignorer les ports < 1024 » est activé)
  coupaient puis effaçaient les pairs bloqués un par un. Couper une connexion rappelle
  `torrent::remove_peer()`, qui touche au sélecteur de pièces ; or les entrées déjà effacées par les
  tours précédents sont libérées mais encore connues du sélecteur de pièces et du module smart ban
  jusqu'au `peers_erased()` final : lecture ou écriture dans une entrée libérée. Avec plusieurs
  connexions par IP (le préréglage de l'appli), `connection_closed()` pouvait aussi effacer
  l'entrée du pair qu'on était en train de couper. L'appli change le filtre en cours de route
  (bannir une IP, listes de blocage, filtre par pays).
- **Correctif.** Reprise de [« simplify and fix re-entrancy issiue in peer_list::apply_ip_filter()
  and peer_list::apply_port_filter() »](https://github.com/arvidn/libtorrent/commit/f11dad34a957bc4ffdad1e4888870ba07d3c3be4) (f11dad34, RC_2_1, 18 déc.) : les pairs bloqués
  sont d'abord relevés, puis tous coupés (chacun verrouillé pendant sa coupure, pour que
  `connection_closed()` ne l'efface pas), puis seulement effacés (`disconnect_and_erase()`). Les deux
  fonctions rendent la liste des adresses coupées au lieu de remplir un paramètre. C'est la partie
  laissée de côté par 0013 (elle attendait l'effacement par pointeur, apporté par 0013).
- **Vérification.** Tests C++ amont ajoutés à `test/test_peer_list.cpp` :
  `ip_filter_disconnect_before_erase`, `port_filter_disconnect_before_erase`,
  `ip_filter_incoming_multiple_connections_per_ip`. En local (CMake, debug, AddressSanitizer) :
  `test_peer_list` 45 tests verts ; les deux premiers échouent si l'on remet la coupure et
  l'effacement entrelacés de 2.1.3. En CI : `native/tests/tests-libtorrent.sh` contre le moteur
  Linux compilé.
- **Amont.** Déjà corrigé dans libtorrent RC_2_1 (correctif repris).

### 0015-ip-port-filter-skip-i2p-peers

- **Problème.** Un pair I2P n'a ni adresse IP ni port : sa fausse adresse est `0.0.0.0` et son
  port 0. Le filtre d'IP (beaucoup de listes de blocage bloquent `0.0.0.0/8`) et le filtre des
  ports privilégiés (« Ignorer les ports < 1024 ») effaçaient donc tous les pairs I2P de la liste et
  coupaient leurs connexions ; une connexion I2P entrante était refusée de même par la session et
  par le torrent. Une assertion de cohérence de la liste se trompait aussi en mode mixte (les pairs
  I2P sont rangés après les pairs IP).
- **Correctif.** Reprise de [« fix peer_list issue combining ip- and port filter with I2P torrents,
  especially mixed mode »](https://github.com/arvidn/libtorrent/commit/00721b0f504cdf164db094a16d7927ad06ded5b5) (00721b0f, RC_2_1, 20 déc.) : les filtres d'IP et de ports
  sautent les pairs I2P (`apply_ip_filter`, `apply_port_filter`, connexion entrante de la session et
  du torrent, `torrent::update_peer_port()`). Non repris : la suppression d'un commentaire et
  les tests amont qui dépendent de la recherche des destinations I2P par empreinte (e3ce3797, non
  repris) ; les tests sont réécrits avec les destinations complètes de 2.1.3.
- **Vérification.** Tests C++ `ip_filter_i2p`, `port_filter_i2p`, `mixed_ip_and_i2p_peers` dans
  `test/test_peer_list.cpp`. En local : verts ; `ip_filter_i2p` et `port_filter_i2p` échouent sans
  le correctif. Non testable par l'appli sans le réseau I2P.
- **Amont.** Déjà corrigé dans libtorrent RC_2_1 (correctif repris).

### 0016-port-filter-skip-webrtc-peers

- **Problème.** Un pair WebRTC n'a pas de port d'écoute (0 dans la liste des pairs). Activer
  « Ignorer les ports < 1024 » (`no_connect_privileged_ports`) ou poser un filtre de ports qui
  couvre 0 coupait donc toutes les connexions WebRTC du torrent et effaçait leurs pairs, retrouvés
  seulement à l'annonce WebTorrent suivante.
- **Correctif.** Reprise de [« fix peer_list issue combining port filter with WebRTC peers »](https://github.com/arvidn/libtorrent/commit/ca0081dd028b863801b8b435f9ea2fb8c46db0b0)
  (ca0081dd, RC_2_1, 20 déc.) : `apply_port_filter()` saute les pairs WebRTC (on ne les appelle
  jamais, et le port distant d'une connexion WebRTC n'est pas un port de service).
- **Vérification.** Tests C++ amont `port_filter_rtc`, `port_filter_rtc_connected` (verts en local,
  en échec sans le correctif) ; test de l'appli
  `FiltresWebRtcTest.ignorerLesPortsPrivilegiesNeCoupePasUnPairWebRtc` (deux sessions en WebRTC
  par un tracker WebTorrent local, réglage activé en plein transfert : le pair reste et le fichier
  arrive). `FiltresWebRtcTest.unPairWebRtcDUneAdresseBloqueeEstRefuse` garde en plus le filtre
  d'IP WebRTC de 2.1.3 (le seeder bloque toutes les adresses : pas de métadonnées). Ces deux tests
  ne tournent qu'en CI (moteur natif Linux).
- **Amont.** Déjà corrigé dans libtorrent RC_2_1 (correctif repris).

### 0017-ca-certificates-from-the-app

- **Problème.** libtorrent vérifie le certificat des trackers et sources web HTTPS et WSS avec les
  autorités trouvées aux emplacements d'un Linux de bureau (`/etc/ssl/certs/ca-certificates.crt`,
  `/etc/pki/tls/certs/ca-bundle.crt`). Android n'a aucun de ces fichiers : la liste était vide et
  chaque tracker HTTPS était refusé (« certificate verify failed »).
- **Correctif.** `lt::set_ca_certificates(pem)` garde les autorités données par l'appli ; chaque
  session démarrée ensuite les ajoute à celles des emplacements habituels. L'appli donne la liste
  qu'Android applique au reste de l'appli (`CaCertificates.kt`) : une autorité désactivée sur le
  téléphone y est refusée aussi, au démarrage suivant de la session. Chaque certificat est ajouté à
  part : un certificat illisible n'écarte pas les autres. Ce correctif ne coupe jamais la
  vérification des certificats (réglage « validateHttpsTrackers », actif par défaut).
- **Vérification.** `TrackerHttpsTest` : un tracker HTTPS local dont l'autorité est donnée reçoit
  l'annonce ; le même, autorité non donnée, ne la reçoit pas ; le PEM rend toutes les autorités du
  système. Ces tests ne tournent qu'en CI (moteur natif Linux).
- **Amont.** Non proposé.

### 0018-bound-webrtc-negotiations

- **Problème.** À chaque annonce à un tracker WebTorrent, libtorrent prépare jusqu'à 10 offres WebRTC.
  Chacune tient un socket UDP jusqu'à ce qu'elle aboutisse ou expire, deux minutes plus tard. Le
  nombre d'offres est borné par annonce, jamais au total : 60 torrents hybrides et 4 trackers
  ouvraient 4 808 sockets à la fois, 100 torrents et des trackers injoignables environ 19 500. Les
  descripteurs de l'appli pouvaient s'épuiser (« Too many open files »), tous réseaux touchés.
- **Correctif.** Un compteur commun à tous les torrents et à toutes les sessions borne les
  négociations WebRTC en cours à 1 024, ou au huitième des descripteurs permis au processus si c'est
  moins. Nos offres en prennent les trois quarts au plus, le reste est gardé aux offres reçues. Quand
  les places diminuent, chaque annonce en propose moins, pour que les derniers torrents en aient
  aussi. Sans place, l'annonce part quand même, sans offre : le tracker nous transmet toujours celles
  des autres pairs. Une connexion ouverte ne compte plus (elle relève du nombre maximum de connexions).
- **Vérification.** `OffresWebRtcTest` (60 torrents, 4 trackers locaux) : 4 808 sockets et 315 Mio sans
  le correctif, 776 sockets et 114 Mio avec ; les 480 annonces partent dans les deux cas.
  `SourcesLot16Test.rs85EveryActiveTorrentAnnouncesItself` (100 torrents) échouait par manque de
  descripteurs deux fois sur trois.
- **Amont.** Non proposé.

### 0020-retry-over-tcp-after-utp

- **Problème.** Un pair qui n'accepte pas µTP devait être rappelé aussitôt en TCP. Le code le prévoyait,
  mais lisait la fiche du pair après la fermeture de la connexion, qui venait de l'effacer : le rappel
  n'avait jamais lieu, et le pair attendait le délai ordinaire entre deux essais.
- **Correctif.** La fiche est lue avant la fermeture, et le pair est rappelé en TCP dans la foulée s'il
  peut encore l'être (places du torrent et limite générale respectées).
- **Vérification.** `DemarrageRapideTest.aPeerWithoutUtpIsCalledOverTcpAtOnce` : premières données d'un
  pair sans µTP perdu parmi 150 pairs muets, à 5 appels par seconde, en 2 à 3 s ; sans le correctif,
  36 à 58 s, car il attend que son tour revienne.
- **Amont.** Non proposé.

### 0021-pace-dht-pings-to-peers

- **Problème.** Chaque pair annoncé par un tracker est aussi interrogé pour savoir s'il est un nœud DHT.
  Avec 1 400 pairs, 1 400 paquets partaient en un dixième de seconde, chacun prenant une entrée dans la
  table de connexions de la box.
- **Correctif.** Cinquante d'un coup, puis dix par seconde, tous torrents confondus.
- **Vérification.** `DemarrageRapideTest.peersAreAskedForTheDhtLittleByLittle` : 50 pairs sur 300
  interrogés dans la première seconde.
- **Amont.** Non proposé.

### 0022-unanswered-connections-apart

- **Problème.** Un pair appelé qui n'a pas encore répondu prend une place dans le maximum de connexions
  du torrent. La plupart des pairs connus sont partis : ils empêchaient d'appeler les autres.
- **Correctif.** Le réglage `half_open_limit` donne le nombre de pairs en attente de réponse, par torrent,
  qui ne comptent pas dans ce maximum. 0, la valeur du moteur, garde le comportement d'origine. Le
  maximum reste vrai pour les pairs connectés, et la limite générale compte toujours tout.
- **Vérification.** `DemarrageRapideTest` : `silentPeersNoLongerHoldEveryPlace` (150 pairs muets pour
  40 places, premières données en 1 s environ), `theMaximumPerTorrentStillHolds` et
  `theMaximumHoldsWhenPeersCallUsToo` (le maximum tient aussi quand les pairs nous appellent).
- **Amont.** Non proposé.

### 0023-one-connect-boost-for-all-torrents

- **Problème.** Chaque torrent qui démarre appelle d'un coup jusqu'à 255 pairs. Vingt torrents relancés
  ensemble en appelaient plus de 5 000 dans la même seconde.
- **Correctif.** Les torrents qui démarrent ensemble se partagent une seule rafale. Chacun garde le reste
  de la sienne pour les réponses suivantes des trackers.
- **Vérification.** `DemarrageRapideTest.torrentsStartedTogetherShareTheBurst` : 8 torrents et 1 200 pairs
  connus, 200 appelés d'un coup.
- **Amont.** Non proposé.

### 0025-second-path-over-another-network

- **But.** VT-T15 : télécharger par le Wi-Fi et par les données mobiles en même temps.
- **Correctif.** Le réglage `second_path` (« réseau familles part maximum », vide d'origine) donne un second
  réseau. Une part des connexions TCP sortantes y est rattachée avant de partir, une par une
  (`android_setsocknetwork` ; hors d'Android, une adresse locale, pour les tests). Le reste ne change pas :
  trackers, DHT, uTP, connexions entrantes, sources web. Seulement pour un torrent public dont la liste des
  fichiers est connue et qui télécharge ; jamais avec un proxy, une interface choisie, le mode anonyme, I2P ou SSL,
  ni vers le réseau local. Refusée par le système, la connexion suit le chemin habituel. Sans réponse, le
  pair est rappelé par le chemin habituel, sans être noté en échec. Vider le réglage ferme aussitôt ces
  connexions, qui peuvent être rappelées aussitôt. Deux champs facultatifs disent les adresses de l'appareil :
  celles du second réseau, où personne n'entre (le port d'écoute n'y est pas annoncé non plus), et celles du réseau
  habituel, dont le préfixe IPv6 /64 reste local. Quand toutes les places sont prises, les connexions les moins utiles
  du réseau habituel en cèdent quelques-unes (5 % toutes les 10 s, et seulement pour des pairs qui prendraient le second).
  Compteurs à part : `peer.second_path_*`, `peer.num_second_path_peers`, `peer.num_second_path_connected`.
- **Vérification.** `SecondReseauTest` : fichier reçu par les deux chemins à la fois, torrent privé, magnet sans
  liste de fichiers, interface choisie, mode anonyme, proxy, refus du système, pair injoignable, arrêt, coupure
  générale, maximum de connexions, compteurs, places cédées, connexion entrante refusée, octets d'une connexion
  antérieure, arrêt sans attendre le moteur.
- **Amont.** Non proposé.

### 0019-webrtc-follows-listen-interfaces

- **But.** Un seul réglage d'interface, `listen_interfaces`, pour TCP, uTP et WebRTC.
- **Correctif.** Quand `listen_interfaces` nomme des adresses ou des interfaces, les sockets WebRTC
  s'attachent à la première. Avec `0.0.0.0` ou `::`, rien ne change. Une interface sans adresse donne
  la boucle locale ; une adresse marquée locale (`l`) n'est pas prise.
- **Vérification.** `AdressesAnnonceesTest` : les offres reçues par un tracker local portent l'adresse
  réglée (à lancer sur une machine à deux adresses).
- **Amont.** Non proposé.

### 0024-shared-listen-port-and-announce-port

- **But.** TM-11 : ouvrir le port TCP sans la box (données mobiles, deux box), puis annoncer ce port public.
- **Correctif.** (1) Le port d'écoute TCP est marqué `SO_REUSEPORT` une fois pris : l'appli garde des
  connexions STUN depuis ce même port ; un port déjà pris est toujours refusé. (2) `announce_port` n'est
  donné qu'en IPv4 et en clair : ni aux trackers I2P, ni en IPv6, ni pour le port SSL. (3) Il est aussi
  donné aux pairs dans la poignée de main étendue (« p »), sauf sur le réseau local. (4) Les nœuds DHT
  IPv4 reçoivent en plus l'annonce `implied_port`, dans la même recherche, pour que le port uTP reste
  connu ; ceux d'IPv6 gardent le port d'écoute. Avec `announce_port` à 0, seul (1) change.
- **Vérification.** `PortSansBoxBtTest` : connexions STUN parties du port d'écoute, port public reçu par un
  tracker et par un nœud DHT locaux, annonce uTP toujours présente, port d'origine annoncé à nouveau ensuite.
- **Amont.** Non proposé.

### 0026-call-peers-again-after-a-network-change

- **But.** CX-65 : télécharger de nouveau tout de suite quand le téléphone change de réseau.
- **Correctif.** Le réglage `network_change` (« numéro durée familles adresses », vide d'origine) annonce un
  changement de réseau. Les pairs perdus, ou appelés en vain, depuis moins que cette durée peuvent être rappelés
  aussitôt, sans attendre `min_reconnect_time` ni garder un échec ; ceux qui ont le plus donné passent en premier.
  Le rythme des appels ne change pas. Quand des adresses sont données, ce sont celles de l'appareil : les
  connexions parties d'une autre sont fermées, sauf I2P. Les familles (4, 6) valent pour celles qui ne disent pas
  d'où elles partent (uTP, connexions en cours d'ouverture).
- **Vérification.** `RepriseReseauTest` : douze sources coupées reviennent en moins de 5 s (30 s sans le
  correctif), de même après 3 s sans réseau ; une connexion restée sur l'ancienne adresse est refaite, une seule fois.
- **Amont.** Non proposé.

### 0027-flush-a-copied-file-before-its-original-goes

- **Problème.** Un torrent déplacé vers un autre stockage est copié, puis ses originaux sont effacés. Un
  stockage plein ne le dit parfois qu'une fois la mémoire tampon écrite : la copie avait le bon nom et la
  bonne taille, un contenu faux, et l'original disparaissait.
- **Correctif.** `copy_file` vide la copie sur le stockage (`fsync`) avant de rendre la main ; une erreur
  arrête le déplacement et les originaux restent.
- **Vérification.** `test_copy_file`, cas `storage_full_when_flushed` : stockage plein annoncé au dernier
  moment, et système de fichiers sans `fsync`.
- **Amont.** Non proposé.

## i2pd

### 0001-sam-subsession-datagram-version

- **Problème.** Dans une session SAM `MASTER`, i2pd 3.0 envoie tous les datagrammes au format de
  la première sous-session créée (Datagram1). Les trackers UDP sur I2P exigent Datagram2 pour la
  connexion et Datagram3 pour l'annonce.
- **Correctif.** Chaque datagramme part au format de la sous-session qui l'émet
  (`SendDatagramTo` avec une version explicite).
- **Vérification.** Non testable hors du réseau I2P (pas de tunnels sans réseau) : vérifié par
  relecture du code d'i2pd. Le correctif libtorrent 0004 et ses tests couvrent l'usage côté appli.
- **Amont.** Non proposé.

### 0002-reseed-answer-timeout

- **Problème.** Au démarrage, i2pd refait un reseed quand il connaît trop peu de routeurs, sur le
  fil qui le démarre. Un serveur de reseed qui accepte la connexion sans jamais répondre bloquait
  la poignée de main TLS et les lectures (aucune limite de temps), donc le démarrage du routeur et
  tout arrêt demandé ensuite.
- **Correctif.** Un chien de garde par échange avec un serveur de reseed (HTTPS et Yggdrasil) :
  sans fin de l'échange en 60 secondes, il ferme la connexion, ce qui réveille l'appel bloqué avec
  une erreur ; i2pd passe alors au serveur suivant ou abandonne comme d'habitude. Côté appli, le
  démarrage tourne aussi sur son propre fil et un arrêt demandé pendant le démarrage n'attend plus
  (`I2pRouter.start`, `I2pRouter.stop`).
- **Vérification.** `I2pReseedTimeoutTest` (module `:net-i2p`) : vrai routeur, serveur local muet,
  le démarrage rend la main, l'arrêt aussi, et le démarrage finit seul.
- **Limites connues.** Le délai de 60 secondes couvre tout l'échange, téléchargement du fichier
  su3 compris (quelques dizaines de Kio) : un serveur très lent derrière un proxy peut être coupé,
  i2pd essaie alors le suivant. La connexion elle-même reste bornée par `RESEED_CONNECT_TIMEOUT`
  d'i2pd. La coupure vient d'un autre fil (`shutdown` sur la socket, la méthode la plus simple qui
  réveille un appel bloquant) ; si le fil du chien de garde ne peut pas être créé, l'échange se fait
  sans limite, comme avant le correctif.
- **Amont.** Non proposé.

### 0003-sam-datagrams-in-destination-thread

- **Problème.** Le routeur I2P intégré s'arrêtait d'un coup (mémoire abîmée, `SIGSEGV` ou `SIGABRT`
  selon le moment) : 3 fois en 40 passages de 6 minutes du banc des vrais réseaux, jamais en
  20 passages sans I2P. L'appli lance i2pd avec `sam.singlethread=false`, sans quoi son arrêt
  plantait : chaque destination a son propre fil. Or le pont SAM envoyait les datagrammes (DHT I2P,
  trackers UDP d'I2P) depuis le sien, et les deux fils modifiaient ensemble les sessions de
  datagrammes et leur chiffrement. L'en-tête des datagrammes
  (`Datagram.h`) le note d'ailleurs comme un « TODO ».
- **Correctif.** Le datagramme est copié puis envoyé sur le fil de sa destination. Deux corrections
  de l'amont, postérieures à 3.0.0.1, sont reprises avec lui pour l'arrêt du routeur : 22c76b7e (la
  réponse à une recherche de destination garde sa session en vie) et bfcb7157 (sessions arrêtées et
  file d'envoi vidée à la destruction). `sam.singlethread=false` reste.
- **Vérification.** `native/tests/fils-i2pd.sh` (à chaque compilation du moteur Linux) : i2pd
  compilé avec ThreadSanitizer, sans réseau, 2 000 datagrammes vers 20 destinations inconnues, puis
  arrêt du routeur pendant que des datagrammes arrivent encore. Sans le correctif, chaque passage
  signale des accès simultanés aux sessions de datagrammes et certains plantent ; avec lui, aucun.
- **Limites connues.** Un datagramme qui attend encore quand sa session se ferme est abandonné.
  ThreadSanitizer signale aussi des accès simultanés au démarrage et à l'arrêt d'i2pd, étrangers
  aux datagrammes : le test ne les compte pas. Sans réseau, le test ne passe ni par le chiffrement
  ni par la réception, que seul le banc des vrais réseaux exerce. La file vers le fil de la
  destination n'a pas de taille maximale. Reste une fenêtre très courte, déjà là avant le
  correctif : une session fermée à l'instant où elle reçoit un datagramme.
- **Amont.** Non proposé (les deux reprises en viennent).

### 0004-sam-stop-after-its-thread

- **Problème.** Le routeur I2P intégré pouvait tomber pendant son propre arrêt (`SIGSEGV` dans
  `SAMSocket::Terminate`), vu une fois sur Android 11. `SAMBridge::Stop` fermait les connexions des
  clients depuis le fil qui arrête le routeur, pendant que le fil du pont lisait encore les mêmes :
  quand un client partait à cet instant, les deux fils fermaient la même connexion.
- **Correctif.** Le fil du pont est arrêté et attendu d'abord ; les connexions sont fermées ensuite.
- **Vérification.** `native/tests/fils-i2pd.sh` : 160 clients attendent une connexion, et tous
  partent dès que le routeur ferme la première. Sans le correctif, 3 passages sur 8 plantent au même
  endroit que sur le téléphone d'essai ; avec lui, aucun en 20 passages.
- **Limites connues.** Les destinations s'arrêtent après le pont : l'une d'elles peut encore écrire
  vers une connexion à l'instant où elle se ferme. Jamais vu, et déjà possible avant.
  ThreadSanitizer signale aussi un accès simultané, antérieur et sans plantage vu, quand un client qui
  attend une connexion part pendant que le routeur tourne : le test ne le compte pas.
- **Amont.** Non proposé (même ordre dans la branche principale d'i2pd au 2 janvier 2027).

## ipv8-rust-tunnels

### 0001-pyo3-facultatif

- **Problème.** Le moteur des tunnels de Tribler (`ipv8-rust-tunnels`, commit 58fb4f41) ne se
  compile qu'en extension Python : pyo3 est utilisé partout (types exposés, rappels, exceptions,
  module), et le moteur rend les paquets hors tunnel à un rappel Python. Une appli Android n'a pas
  d'interpréteur Python.
- **Correctif.** pyo3 devient une fonction facultative de la caisse (`python-extension`, active
  par défaut, donc la compilation Python de l'amont ne change pas). Sans elle : les types et
  fonctions exposés à Python sont mis de côté (`cfg`), le rappel des paquets devient
  `PacketCallback::Native` (une fermeture Rust) à côté de `PacketCallback::Python`,
  `WorkerPool::start_with` et `HiddenServiceState::with_callback` permettent de démarrer sans
  Python, et `.cargo/config.toml` donne `--cfg tokio_unstable`, que le moteur exige.
- **Vérification.** `cargo test --no-default-features` (9 tests du moteur) ; la compilation
  Python (`--features python-extension`) reste bonne ; `TunnelInteropTest` (module
  `:net-tribler`) : notre moteur, sans Python, bâtit un circuit à travers de vrais nœuds py-ipv8
  sur ipv8-rust-tunnels 0.1.84 et un paquet fait l'aller-retour par une vraie sortie.
- **Limites connues.** Quelques imports deviennent inutilisés sans Python (avertissements du
  compilateur, sans effet).
- **Amont.** Non proposé.

### 0002-console-subscriber-retire

- **Problème.** Le moteur déclare `console-subscriber` (outil de débogage de tokio) sans jamais
  l'appeler. Il entraîne 49 caisses (tonic, prost, hyper…), dont `humantime`, que RustSec signale
  comme abandonnée (#390) ; rustc-serialize, la 50e caisse retirée, part avec
  `native/bencode`.
- **Correctif.** La ligne `console-subscriber` est retirée du `Cargo.toml` du moteur. Aucune
  fonction ne change : le code n'y fait référence nulle part. `--cfg tokio_unstable` est gardé.
- **Vérification.** `cargo test --no-default-features` (9 tests du moteur) ; la façade se
  compile avec `--locked` ; avec `native/bencode`, `Cargo.lock` perd 50 caisses (188 → 138) et
  n'en gagne aucune.
- **Amont.** Non proposé.

### 0003-communaute-arretee-liberee

- **Problème.** Une communauté (`TunnelCommunity`) se garde elle-même par un pointeur fort
  (`self_handle`), et la fermeture de l'annonceur de circuits en garde un second. Arrêtée, elle
  n'est donc jamais rendue : environ 5 Mo de mémoire native restent à chaque « Tout arrêter ».
- **Correctif.** `self_handle` devient un `OnceLock<Weak<TunnelCommunity>>`, lu par `handle()`, et
  la fermeture de l'annonceur garde un `Weak`. Une tâche en cours garde la communauté le temps de
  finir, comme avant. Aucun échange sur le réseau ne change.
- **Vérification.** `a_stopped_community_is_freed` (façade `native/tunnels`) : une communauté
  démarrée puis arrêtée n'a plus aucune référence ; il échoue sans le correctif. Lancé à chaque
  compilation du moteur Linux par `build-tunnels.sh`. `cargo test --no-default-features` (9 tests
  du moteur).
- **Amont.** Non proposé.

### bencode sans rustc-serialize (`native/bencode`)

- **Problème.** Le moteur lit et écrit les messages de sa DHT avec `bencode` 0.1.16, qui n'est
  plus entretenu et dépend de `rustc-serialize` 0.3.25 : abandonné (RUSTSEC-2025-0025, #392) et
  visé par RUSTSEC-2022-0004 (#391). Son décodeur JSON n'est jamais atteint, mais le lecteur
  bencode a trois défauts sur des paquets venus du réseau. Il s'appelle lui-même sans limite à
  chaque liste ou dictionnaire imbriqué (débordement de pile mesuré entre 5 000 et 7 000 niveaux,
  un paquet DHT de 2 048 octets en tient 2 047). Il plante (`panic!`) sur un paquet tronqué qui
  commence par `d` (par exemple `d1:a`), ce qui arrête la boucle de réception de la DHT du
  moteur. Et il ne contrôle ni les longueurs ni les nombres qu'il lit : un paquet mal formé peut
  arrêter toute l'appli (abandon du processus, que la façade ne peut pas rattraper) ou faire
  accepter une valeur fausse.
- **Correctif.** `native/bencode` : le code de bencode 0.1.16 de crates.io, sans les parties
  rustc-serialize (`encode`, `Encoder`, `Decoder`), branché par `[patch.crates-io]` dans
  `native/tunnels/Cargo.toml`. `Bencode::to_writer` écrit les mêmes octets sans l'Encoder (et
  sans s'appeler lui-même). Le lecteur refuse une imbrication de plus de 64 niveaux (les messages
  DHT en ont au plus 4), rend une erreur au lieu de planter sur une entrée tronquée, contrôle les
  nombres et les longueurs (`checked_mul`, erreur « Number too large ») et ne réserve jamais plus
  de 4 096 octets d'avance. Il prend `num-traits` 0.2 au lieu de 0.1 (la 0.1.43 n'était plus
  qu'un renvoi vers la 0.2, que le moteur tirait déjà : une caisse de moins, même code).
- **Vérification.** `cargo test -p bencode`, en debug et en version optimisée (47 tests
  d'origine : 27 du lecteur en flux, 20 d'écriture et de lecture ; 7 tests à nous dans
  `native/bencode/tests/partage.rs` : mêmes octets que le 0.1.16 d'origine, relecture, 64 niveaux
  acceptés, 65, 2 047 et 1 000 000 refusés sans débordement, entrées tronquées refusées sans
  plantage, longueurs et nombres énormes refusés sans abandon), lancé par `build-tunnels.sh` sur
  la cible linux-x86_64 ; 9 tests du moteur ; `TunnelInteropTest` contre de vrais nœuds Tribler.
  Relecture (bancs hors dépôt) : 21 millions d'entrées aléatoires sans plantage ni abandon, et banc différentiel de 300 000 valeurs entre l'original et notre version, mêmes
  octets écrits, même résultat lu partout où l'original ne plantait pas.
- **Limites connues.** Les avertissements de l'édition 2015 du code d'origine (`try!`, `...`)
  sont gardés pour ne pas réécrire ce qui marche.
- **Amont.** Paquet abandonné : non proposé.

## Liaisons maison sans correctif

Certaines fonctions natives ne touchent pas libtorrent : elles sont écrites dans
`third-party/libtorrent4j/swig/libtorrent.hpp` ou dans les fichiers `.i` de ce dossier (suffixe `_ex`) et régénérées comme les autres.

- `bdecode_string_bytes_ex` (lot 2 du cahier RS, RS-10) : rend les octets bruts d'une chaîne
  bencodée. `string_value_ex` passe par une `String` Java et abîme les données binaires (filtres
  BEP 33 `BFsd`/`BFpe`, listes de nœuds compactes). Le scrape BEP 33 lui-même n'a pas besoin de
  correctif : libtorrent répond aux scrapes, et l'appli envoie les siens par `dht_direct_request`
  (recherche Kademlia écrite en Kotlin, `DhtScrape.kt`). Tests : `DhtScrapeAnswerTest`, `DhtScrapeTest`.
- lot 3b (LD-11) : `session_handle::create_peer_class_ex(char const*)`,
  `set_peer_class_ex(int, peer_class_info const&)`, `get_peer_class_ex(int)` et, sur
  `peer_class_type_filter`, `add_ex(socket_type_t, int)` et `remove_ex(socket_type_t, int)`. Ils
  donnent aux connexions µTP une classe de pairs à elles, avec leurs propres limites. Vérifié par
  `AutomationEngineTest.ld8Ld11PriorityAndUtpClass`.
- lot 5b (LF-11) : `dht_put_item_cb`, le rappel qui signe les éléments mutables BEP 44 publiés,
  ne descend plus jamais sous l'heure en secondes depuis 1970 (`seq = max(seq + 1, time(nullptr))`
  au lieu de `++seq`). Sans cela, un lien que la DHT a oublié (auteur hors ligne plus de deux
  heures) repartait à 1, sous le numéro gardé par ceux qui le suivent : nœuds et abonnés
  refusaient la nouvelle version (BEP 44, « jamais en arrière »). Vérifié par
  `MutableEngineTest.aPublishedTorrentIsReadFollowedAndReplaced`.
- Tampons vides (robot AddressSanitizer, 1er janv.) : `read_resume_data_ex`, `bdecode`,
  `load_torrent_buffer` et `add_piece_bytes` prenaient l'adresse du premier octet (`&buffer[0]`),
  ce qui n'est pas défini sur un tampon vide (fichier de reprise vide) : les contrôles de bornes
  de libstdc++ arrêtaient la JVM. Ils passent `buffer.data()`, sans rien changer d'autre (pour `add_piece_bytes`, l'appelant doit toujours donner une pièce entière, ce que l'appli vérifie). Vérifié
  par `TamponsVidesTest` (sous le robot `asan.yml`, qui l'aurait arrêté avant).
- DG-81 : un objet lu dans un autre (partie « info » d'un .torrent décodé et ses octets, liste de
  fichiers, ligne d'un vecteur) garde une référence vers lui. Sans cela, Java pouvait libérer l'objet
  d'origine pendant que libtorrent lisait encore sa partie, et l'appli s'arrêtait. Ajouté aux
  classes générées par `swig/garder-parent.py`, lancé par `run-swig.sh`. De même,
  `torrent_handle::torrent_file_shared` (et celui de `torrent_status`) remplace `torrent_file_ptr` :
  Java tient sa propre part de la description d'un torrent, lisible même si le torrent est retiré
  à cet instant. Non concernées : les alertes (leur mémoire appartient à la session). Vérifié par `NativeParentsKeptTest`.

## Ajouter un correctif

1. Écrire le correctif au format `git diff` (racine des sources du moteur), le nommer
   `NNNN-description-courte.patch` dans `native/patches/<moteur>/`.
2. Ajouter le test qui le justifie (Kotlin contre la bibliothèque `linux-x86_64`, ou test C++ du
   moteur) ou la mesure reproductible.
3. Décrire le correctif dans `native/README.md` et dans ce document et sa version anglaise (même plan que ci-dessus).
4. Si une fonction est ajoutée : l'exposer dans `third-party/libtorrent4j/swig` et régénérer les
   liaisons (`third-party/libtorrent4j/swig/run-swig.sh`).
