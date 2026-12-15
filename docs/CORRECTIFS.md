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
| i2pd 0001-sam-subsession-datagram-version | +21 / −3 | `Datagram.cpp`, `Datagram.h`, `SAM.cpp` | conformité SAM 3.3 : relecture du code d'i2pd (non testable sans réseau I2P) |
| i2pd 0002-reseed-answer-timeout | +48 / −0 | `Reseed.cpp`, `Reseed.h` | démarrage jamais bloqué : `I2pReseedTimeoutTest` |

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

## Ajouter un correctif

1. Écrire le correctif au format `git diff` (racine des sources du moteur), le nommer
   `NNNN-description-courte.patch` dans `native/patches/<moteur>/`.
2. Ajouter le test qui le justifie (Kotlin contre la bibliothèque `linux-x86_64`, ou test C++ du
   moteur) ou la mesure reproductible.
3. Décrire le correctif dans `native/README.md` et dans ce document et sa version anglaise (même plan que ci-dessus).
4. Si une fonction est ajoutée : l'exposer dans `third-party/libtorrent4j/swig` et régénérer les
   liaisons (`third-party/libtorrent4j/swig/run-swig.sh`).
