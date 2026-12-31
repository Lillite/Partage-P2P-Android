# Sécurité et vie privée

*English version: [SECURITE.en.md](SECURITE.en.md).*

Ce document décrit ce que l'appli protège, comment, et ce qu'elle ne protège pas encore. Pour
signaler une faille : le **signalement privé** de GitHub (onglet « Security » du dépôt,
« Report a vulnerability »), jamais un ticket public.

## Principes

1. **Rien ne part sans l'accord de l'utilisateur.** Toute fonction qui écrit à d'autres ou
   envoie à un service extérieur (message d'absence, VirusTotal, liste de spam partagée, salons
   IRC, annuaire, annonce sur le réseau local, partage de l'index) est coupée par défaut.
2. **Protéger les communautés.** Les trackers privés et leurs règles (ratio, pas de découverte de
   pairs hors du tracker) sont respectés par construction ; voir plus bas.
3. **Aucune information privée dans le dépôt public** : ni nom de tracker privé ou de communauté
   discrète, ni passkey, ni information personnelle. Un contrôle CI le vérifie
   ([ROBOTS.md](ROBOTS.md), « Origines et confidentialité »).
4. **Interdits absolus** : triche, usurpation, nuisance à un réseau ([INTERDITS.md](INTERDITS.md)).

## Torrents et trackers privés

| Protection | Détail | Preuve |
|---|---|---|
| Reconnaissance | drapeau `private` (BEP 27) **ou** tracker présent dans la liste des trackers privés connus (`core/…/trackers-prives.txt`, dont les changements sont signalés par un robot hebdomadaire) | `PrivateTorrentTest` |
| Pas de fuite de pairs | DHT, PEX, LSD, holepunch (correctif libtorrent 0005) et ajout de trackers coupés pour ces torrents | `PrivateTorrentTest` |
| Recherche seulement | se connecter à un tracker privé dans la recherche ne lance aucun téléchargement | `PrivateTrackersSafetyTest` |
| RSS en lecture seule | téléchargement automatique coupé par défaut pour un flux privé, activable flux par flux ; intervalle plancher de 30 min, `<ttl>` respecté, « Actualiser » ne le contourne pas | `PrivateTrackersSafetyTest` |
| Politesse | une requête à la fois par site à compte ; pause sur 429 et 503 doublée de 30 min à 24 h, gardée sur disque | `PrivateTrackersSafetyTest` |
| Passkeys | adresses de flux privés et identifiants scellés par le coffre Android, guids privés hachés | voir « Secrets » |

Ces règles visent à ce que l'appli ne soit jamais la cause d'un bannissement (ADR 0008) ; elles ne
peuvent pas garantir le comportement de chaque site.

## Secrets

| Donnée | Stockage |
|---|---|
| Clés de sites, de bases de médias, de VirusTotal, adresses de flux RSS privés, accès seedbox | scellées par `KeystoreSealer` (AES-256-GCM, clé créée dans le coffre Android, jamais exportable) |
| Mots de passe de l'interface web et clés de son API | les mots de passe ne sont jamais gardés, même scellés : seulement leur empreinte PBKDF2-HMAC-SHA512 salée (100 000 tours, sel de 16 octets, 64 octets, le schéma de qBittorrent) ; empreintes et clés scellées par `KeystoreSealer` dans `webui-secrets.bin`, sauvegardées avec l'archive chiffrée ; un fichier d'une version antérieure est haché à sa première lecture ; l'ancien champ des réglages n'est vidé qu'une fois le scellé relu à l'identique (LE-8). Un mot de passe envoyé en Basic et déjà vérifié est reconnu par son HMAC sous une clé tirée au démarrage, en mémoire seulement ; au plus deux empreintes calculées à la fois, pour qu'une rafale de mauvais mots de passe ne bloque pas le téléphone. Revenir à une version antérieure de l'appli ferme l'interface web jusqu'à ce qu'un mot de passe soit choisi de nouveau |
| Clé du certificat HTTPS de l'interface web | clé EC P-256 créée dans le coffre Android, jamais exportable ; un certificat importé (PKCS#12) est scellé dans `webui-cert-importe.bin` (LE-3) |
| Clé de publication des torrents mutables (BEP 46) | graine ed25519 de 32 octets scellée par `KeystoreSealer` dans `mutable-cle.bin`, gardée par les sauvegardes ; chaque lien publié est signé par cette clé, et chaque valeur lue dans la DHT voit sa signature vérifiée par l'appli avant usage ; un torrent privé n'est jamais publié (LF-10, LF-11) |
| Clés des avis et de la liste de torrents ([PP-09](specs/PP-09-avis-et-listes.md)) | tirées de la même graine scellée par SHA-256(graine + usage), une clé par usage, jamais écrites en clair ; chaque avis lu voit sa signature vérifiée avec la clé du torrent lu ; rien n'est écrit ni lu dans une DHT pour un torrent privé (LF-13, LF-14, LF-23) |
| Clé et compte OpenSubtitles (LG-16) | scellés avec les clés des bases de médias (`medias/cles-medias.bin`), jamais réaffichés ; « Oublier » efface la clé, le compte et le jeton |
| Empreinte du certificat de chaque Chromecast (LG-13) | préférences privées `tele-empreintes` (une empreinte n'est pas un secret) : gardée au premier contact ; un certificat changé ensuite arrête la lecture tant que la personne ne garde pas le nouveau (un Chromecast renouvelle le sien tous les un ou deux jours) ; « Oublier les télés connues » les efface. Authentification d'appareil CASTV2 prévue : ticket #287 |
| Jeton du bot Telegram, mot de passe d'application de l'e-mail | scellés par `KeystoreSealer` dans `notify-secrets.bin`, jamais réaffichés (LE-47, LE-49) |
| Clé API d'un indexeur Torznab, mots de passe de proxy | scellés champ par champ par `KeystoreSealer` dans le JSON des réglages (`SealedFields`, DG-13) ; une valeur en clair laissée par une ancienne version est scellée à la première écriture |
| Journal | les secrets reconnus (clés, passkeys, mots de passe) sont masqués à l'écriture |

## Interface web et API compatible qBittorrent

- Coupée par défaut. Ouverte, elle n'accepte que les réseaux autorisés (par défaut : réseaux locaux,
  boucle locale, `100.64.0.0/10`) ; toute autre adresse voit sa connexion coupée avant toute lecture (LE-6).
- Le nom d'hôte demandé doit être une adresse IP, `localhost`, un nom `.local` ou un nom de la liste
  réglable (par défaut `*.lan`, `*.home.arpa`, `*.internal`, `*.ts.net`) : une page d'un autre site qui
  joindrait le téléphone par DNS rebinding arrive sous son propre nom et reçoit 421.
- 64 connexions au plus, 16 par adresse ; une tête de requête doit arriver en 10 s ; le corps n'est lu
  qu'une fois l'appelant identifié et ses droits vérifiés (64 Kio au plus sans session, 16 Mio sinon).
- Tout chemin donné par l'API (dossier d'enregistrement, catégorie, règle RSS, renommage, fichier servi,
  source d'une création) reste hors des données privées de l'appli ; un nom dans un torrent ne peut pas
  en sortir (`..` refusé).
- Un compte en lecture seule (invité, clé en lecture seule) ne voit jamais un passkey : les adresses de
  trackers, de flux et de liens ne gardent que leur schéma et leur hôte, un aimant son empreinte et son
  nom ; le .torrent d'un torrent privé lui est refusé.
- Comptes administrateur et invité (lecture seule), code à usage unique facultatif, blocage progressif
  après 5 échecs (1 min doublée jusqu'à 60 min), journal des connexions (LE-11).
- Clés d'API de 32 octets aléatoires, montrées une seule fois, complètes ou en lecture seule (LE-5).
  Une clé ne passe jamais par une adresse : préférer l'en-tête `Authorization: Bearer` ou `X-Api-Key`.
- Les écritures par cookie ou par Basic exigent `Origin` ou `Referer` identique à `Host` (CSRF, LE-10).
- En-têtes : Content-Security-Policy sans source externe, `X-Frame-Options: DENY`, `nosniff`,
  `same-origin` (aucun référent vers un autre site ; `no-referrer` ferait envoyer `Origin: null` au formulaire de connexion, refusé), `no-store` pour l'API, HSTS en HTTPS (LE-9).
- HTTPS facultatif sur le même port, TLS 1.2 et 1.3 seulement, empreinte SHA-256 du certificat affichée
  dans l'appli pour la vérifier dans le navigateur (LE-3). L'adresse d'un flux RSS privé n'est jamais
  rendue par l'API ([PP-08](specs/PP-08-api-qbittorrent.md)).
- La page web (LE-28 à LE-34) n'exécute aucun script ni style en ligne : la CSP est
  `script-src 'self'; style-src 'self'`, et aucun texte venu du téléphone (nom de torrent, de flux, de
  fichier) n'est interprété comme du HTML. Un secret des réglages n'est jamais envoyé à la page.
- Lien temporaire (LE-35, LE-36) : jeton aléatoire de 128 bits dans l'adresse `/s/<jeton>`, comparé en
  temps constant et jamais écrit au journal, valable jusqu'à sa date (366 jours au plus) ou son nombre de
  téléchargements, révocable ; un lien inconnu, révoqué ou expiré reçoit la même réponse 404. Seul un
  compte qui peut écrire voit les liens. Le compte se fait sur les octets réellement envoyés : un
  téléchargement compte chaque fois qu'une adresse a reçu autant d'octets que le fichier en contient,
  quelle que soit la façon de les demander ; un HEAD, l'aperçu d'une messagerie ou une plage refusée ne
  comptent rien. Un lien limité a un budget d'octets pour tout le monde ensemble : son nombre de
  téléchargements fois la taille du fichier, plus une marge pour les reprises (un dixième du fichier, au moins 64 Kio, toujours
  inférieure à un fichier) ; le nombre atteint, le lien se ferme. Chaque réponse réserve ses octets, et la réservation est écrite sur le disque avant leur
  départ : ni des requêtes simultanées, ni un plantage, ni un redémarrage ne donnent plus de copies
  entières que le nombre. Ce qu'une réponse coupée n'a pas envoyé revient au budget. Un aperçu ne
  dépense que ses octets et ne bloque personne. Un fichier modifié depuis la création du lien n'est
  plus servi (410).
- Seul l'administrateur ouvre un lien « à tous les réseaux ». Il laisse entrer une adresse hors des
  réseaux permis pour ce lien seulement : avant toute autre vérification, toute autre adresse demandée
  lui répond 404 (jamais 405 ni 421), ces adresses ont leurs propres places (8 connexions, 2 par
  adresse) et ne prennent jamais celles du réseau local ; dès qu'aucun lien de ce genre n'est valable,
  elles sont de nouveau coupées avant toute lecture.

## Clients distants (qBittorrent, Transmission, autre téléphone)

- La page « Clients distants » (LE-37 à LE-45) passe par le même client HTTP que tout le reste de l'appli :
  proxy, coupure VPN et garde I2P respectés ; HTTP en clair seulement sur le réseau local, avec un
  avertissement à l'écran (HTTPS conseillé).
- Un certificat que le téléphone ne connaît pas (autosigné, comme sur un NAS) est refusé, et son empreinte
  SHA-256 est montrée. Une fois que l'utilisateur lui fait confiance, ce certificat est accepté pour ce client,
  nom d'hôte compris (l'empreinte est la vérification) ; tout autre certificat inconnu du téléphone est
  refusé avec le mot « changé », et l'écran conseille alors de ne pas accepter (le bouton principal est
  « Annuler », remplacer l'empreinte demande une case à cocher). Un certificat reconnu par le téléphone
  (autorité publique) reste accepté avec la vérification habituelle du nom d'hôte, et n'est pas épinglé (LE-44).
- Les mots de passe et clés d'API restent scellés par `KeystoreSealer` comme ceux des seedbox ; l'empreinte
  acceptée est gardée avec la fiche du client et suit la sauvegarde complète.
- La notification de fin interroge seulement les clients où l'option est cochée (désactivée par défaut),
  toutes les 5 minutes.

## Notifications à distance (Telegram, e-mail)

- Tout est coupé tant que l'utilisateur n'a pas mis son propre bot ou son propre compte (LE-46).
- Le jeton du bot et le mot de passe d'application sont scellés par `KeystoreSealer` dans
  `notify-secrets.bin`, jamais réaffichés, jamais écrits dans le journal (leur `toString` est masqué) ;
  un message d'erreur réseau qui contiendrait l'adresse de l'API (donc le jeton) est remplacé (LE-47).
- Les messages ne contiennent ni adresse de tracker, ni passkey, ni lien : les adresses et toute suite
  de 24 caractères alphanumériques ou plus sont retirées ; les noms de torrents ne sont envoyés que si
  l'utilisateur l'active (coupé par défaut) (LE-51).
- Le bot n'obéit qu'à la conversation privée choisie (jamais un groupe, dont tous les membres
  pourraient commander) ; un message d'ailleurs est ignoré et noté au journal, une ligne par conversation
  et par heure. Les messages envoyés pendant que l'appli était fermée ne sont jamais exécutés.
  `/ajouter` n'accepte qu'un lien magnet. `/liste` donne les noms des torrents même si l'option des noms
  est coupée : c'est une demande explicite, depuis ta seule conversation (LE-48).
- E-mail : STARTTLS obligatoire quand il est choisi (un serveur qui ne le propose pas est refusé, jamais
  de repli en clair), nom du certificat vérifié, adresses refusées si elles contiennent un retour à la
  ligne (injection de commandes SMTP) (LE-49).
- Telegram passe par le client HTTP de l'appli ; l'e-mail ouvre sa propre connexion (DNS du système)
  après avoir vérifié la coupure VPN. Pendant une coupure rien ne sort : les avis attendent (6 h au
  plus) sans compter d'essai, et la coupure est racontée au retour du VPN (LE-50).
- Le rapport de diagnostic ne contient ni les adresses e-mail ni la conversation Telegram.

## Chat BiglyBT et annonces IRC

- Chat (LF-18, LF-20) : chaque salon a sa propre identité (clé de signature ECDSA) et son propre
  pseudonyme, scellés par `KeystoreSealer` dans `chat-biglybt.bin` (gardé par les sauvegardes) ;
  rien ne relie deux salons. Comme chez BiglyBT, la clé d'un salon découle de son nom, qui est
  public : un salon n'est pas privé. Les messages des autres sont vérifiés par leur
  signature, les auteurs bloqués et les mots indésirables masqués ; un lien (magnet, ed2k, web)
  ne s'ouvre qu'après confirmation (écran d'ajout ou adresse réelle montrée d'abord).
- Le salon d'un téléchargement n'existe jamais pour un torrent privé, I2P ou sans empreinte v1
  (LF-23) ; il n'est pas gardé d'un démarrage à l'autre. Les salons I2P (LF-19) ne sont pas encore
  ouverts (ticket #283).
- Annonces IRC (LF-21, LF-22) : connexion TLS avec le nom du certificat vérifié (le clair n'existe
  que si l'utilisateur coupe TLS lui-même). La clé du compte, le mot de passe du serveur et celui de
  NickServ sont scellés dans `irc-annonces.bin`. Le lien d'un torrent n'est construit en https que
  si la définition l'impose. L'appli n'écrit jamais dans le salon d'annonces : elle envoie seulement
  l'identification et les commandes prévues par la définition (invitation), puis écoute. Pendant
  une coupure VPN, rien n'est envoyé, pas même le mot de passe du serveur.

## Rapports de bug et diagnostic

- `ReportScrubber` retire d'un rapport : clés, passkeys, mots de passe, adresses IP, noms de
  fichiers, empreintes, pseudos, identifiants d'amis, contenus de messages. Des tests de fuite
  (`ReportScrubberTest`) vérifient chaque catégorie.
- Chaque envoi demande l'accord de l'utilisateur après un aperçu. Le rapport transite par un
  relais Cloudflare Worker et devient un ticket GitHub public ; aucun service de télémétrie
  (ADR 0007). Aucun jeton dans l'APK.

## Réseau

| Protection | Détail |
|---|---|
| Filtre IP | listes au format eMule (`ipfilter.dat`), plages statiques, liste blanche ; bannissements |
| Anti-leecher | détections (vol de pseudo, faux mods, abus d'échange de sources) qui ne coupent que **notre** envoi, jamais un téléchargement |
| VPN | eMule peut être lié à l'interface VPN ; VPN Guard vérifie le pays de l'adresse publique (Cloudflare `cdn-cgi/trace`) ; extensions IPv6 et traversée de NAT coupées sous VPN |
| Obfuscation | chiffrement du protocole eMule ; MSE/PE pour BitTorrent |
| Serveurs eMule moins sûrs | usurpateurs, adresses saisies ou mortes, faux serveurs du filtre IP : montrés avec leur raison, jamais utilisés seuls ; connexion seulement sur choix de l'utilisateur, après un avertissement ; la liste des fichiers partagés ne leur est pas publiée, sauf à ceux que l'utilisateur a ajoutés (réglage actif par défaut) ; l'export server.met les laisse de côté ; pas de demande de statut sans l'accord de l'utilisateur (cahier SV, [ORIGINES](ORIGINES.md#sv)) |
| Lecture sur la télé (LG-12 à LG-15, LG-19, LG-20) | le flux pour la télé (`CastStream`) n'existe que pendant la lecture : ouvert sur l'adresse du téléphone dans le réseau de la télé (jamais une interface VPN, jamais une télé hors du réseau local), il coupe avant tout octet toute connexion d'une autre adresse que celle de la télé choisie, et chaque chemin porte un jeton aléatoire de 128 bits propre à la séance ; le relais d'un fichier en cours ne lit que le flux local du téléphone (127.0.0.1) ; les descriptions DLNA sont lues sans DOCTYPE et leurs adresses de contrôle doivent rester sur le même appareil ; le Chromecast est joint en TLS, son certificat retenu au premier contact ; toute socket vers la télé (TLS, SSDP, SOAP, description) est liée au réseau Wi-Fi ou Ethernet, donc jamais portée par un VPN ; si le VPN interdit cette liaison, la télé n'est jointe que lorsque ce VPN laisse passer le réseau local (sa route la plus précise vers la télé), sinon rien n'est envoyé et la raison est dite ; un `URLBase` DLNA qui nomme un autre hôte est ignoré et le SOAP ne part que vers le réseau local ; quitter le lecteur ferme le flux et la télé |
| Sous-titres en ligne (LG-16, LG-19, LG-20) | par le client HTTP commun : coupure VPN appliquée (la recherche attend), HTTPS seul vers Internet ; recherche par empreinte d'abord (aucun nom envoyé) ; pour un fichier de torrent privé, la recherche par nom demande une case cochée à chaque fois |
| Réseau Tribler | recherche lue en clair par les 20 pairs qui la reçoivent, avec l'adresse IP (dit à l'écran) ; réponses aux autres seulement depuis les torrents appris sur Tribler, jamais nos téléchargements ni un torrent privé ; signature Ed25519 vérifiée sur chaque message et chaque entrée signée ; trames LZ4 bornées à 4 Mio, paquets à 1 500 octets ; réponses seulement aux pairs dont l'adresse est prouvée, dans un budget d'octets par adresse (pas d'amplification) ; noms DNS d'amorçage résolus seulement quand la porte laisse sortir ; socket liée à l'interface choisie pour BitTorrent (VPN) ; nœud arrêté par la coupure générale, un proxy ou le mode anonyme, et porte fermée à tout envoi pendant la coupure ; identité scellée par le coffre Android ([PP-10](specs/PP-10-tribler.md)) |
| Tunnels anonymes de Tribler | torrents anonymes (jamais un privé) dans des sessions libtorrent à part, derrière le SOCKS5 local des tunnels, uTP seulement, sans TCP, LSD, UPnP, NAT-PMP, adresse annoncée ni source web : pas de fuite hors circuit ; un torrent sans tunnels prêts attend et n'est ajouté nulle part ailleurs ; relais et sortie pour les autres désactivés par défaut, puis seulement en Wi-Fi et en charge avec un plafond ; la sortie est un réglage à part, son risque dit à l'écran ; recherches par un circuit sous une clé tirée pour chacune, en direct seulement sans circuit en 15 s (dit à l'écran) ; moteur Rust de Tribler compilé par nos soins (versions figées) ([PP-11](specs/PP-11-tunnels-tribler.md)) |
| Extensions Partage P2P | envoyées aux clients reconnus ([specs](specs/README.md)) ; envoi et réception seulement après un Hello qui prouve un client Partage P2P ; la reconnaissance n'authentifie pas pour autant (un client peut l'imiter) ; IPv6 passe par le filtre IP |

## Appli et mises à jour

- **Signature fixe** : chaque APK est signé par la même clé ; la mise à jour intégrée refuse un
  APK signé par une autre clé et vérifie l'empreinte (ADR 0011). Si GitHub n'a pas publié
  d'empreinte, rien ne s'installe seul : l'appli le dit et l'utilisateur décide.
- **Clé de signature isolée** : la compilation signe avec une clé jetable ; la vraie clé n'est lue que
  par le job « signature » de `build.yml`, où ni Gradle, ni plugin, ni bibliothèque ne tourne. Il
  vérifie que le contenu de chaque APK n'a pas changé.
- **Bibliothèques vérifiées** : chaque fichier téléchargé par Gradle doit avoir l'empreinte SHA-256
  écrite dans `gradle/verification-metadata.xml`, sinon la compilation s'arrête.
  Seuls des outils d'analyse à part (CodeQL, graphe des dépendances, SBOM), dont rien n'entre dans l'APK, se contentent d'un avertissement.
- **Extension RAR** : APK séparé (licence UnRAR), permission de signature, mot de passe jamais
  journalisé, l'appli crée chaque fichier (garde-fous de chemin) (ADR 0006).
- **Extension Python** (LD-39, extensions de recherche qBittorrent) : APK séparé **sans permission
  Internet** (Android refuse toute connexion), permission de signature vérifiée à chaque message.
  Chaque requête d'une extension est faite par l'appli : HTTPS seulement vers Internet (HTTP demandé
  en HTTPS), sites `.i2p` par le routeur I2P seulement, ce téléphone et le réseau local refusés sauf
  permission donnée extension par extension (vérifié sur l'adresse réellement jointe, à chaque
  redirection, formes abrégées comme `127.1` et `0.0.0.0` comprises), cookies propres à chaque
  recherche ; l'appli compte elle-même les requêtes (120 par recherche, 8 à la fois), les résultats
  (5 000) et la taille des réponses (8 Mo). Code, formulaires envoyés et fichiers passent par des
  tubes, jamais par le tampon du binder. Une adresse locale est refusée **avant** l'ouverture de la
  connexion (fabrique de sockets gardée), puis revérifiée sur la connexion réelle. Les extensions
  autorisées sur le réseau local tournent dans un **processus séparé** (`:reseau_local`), avec leur
  propre Python et leurs propres dossiers : elles ne voient jamais les recherches des autres. Les deux processus restent la même appli Android (même compte système) : la séparation porte sur l'interpréteur et les dossiers de travail, pas sur les droits de fichiers. Une extension bloquée est
  arrêtée à son délai, puis le processus est tué.
  **Limites connues** : les extensions sans accès local partagent un même Python ; l'une d'elles
  peut agir sur les recherches des autres pendant qu'elles tournent (la fenêtre d'accord le dit).
  Une extension refusée a déjà été chargée une fois pour être montrée : Python repart alors à zéro.
  Si un **proxy système** non direct est réglé sur le téléphone, l'appli ne peut pas voir l'adresse
  finale jointe par ce proxy : le refus du réseau local porte alors sur le nom demandé, pas sur
  l'adresse résolue par le proxy.
- **Chaîne d'approvisionnement** : sources natives vérifiées par SHA-256 ou commit, actions
  épinglées, revue des dépendances, CodeQL, Scorecard, audit MobSF de l'APK ([ROBOTS.md](ROBOTS.md)).

## Alertes connues et expliquées

| Alerte | Explication |
|---|---|
| CodeQL : SHA-1 dans l'outil d'empreintes | calcul d'empreinte demandé par l'utilisateur (comparaison avec un site), pas une protection |
| CodeQL : absence d'épinglage de certificat dans la mise à jour | la sécurité vient de la vérification de la signature de l'APK ; épingler les certificats de GitHub casserait les mises à jour à leur renouvellement |
