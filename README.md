# Partage P2P pour Android

Application française de recherche et de transfert de fichiers pour Android 13 ou ultérieur, ARM64. La version 0.3.3 installe sur le téléphone les moteurs BitTorrent, eD2k/Kad, Direct Connect, Gnutella, Gnutella2, Soulseek, IPFS et le routeur I2P. Hyphanet utilise un nœud Android compagnon. Les écrans suivent le thème clair ou sombre du système, le réglage de taille de texte et utilisent des boutons libellés.

[Télécharger l’APK signé](https://github.com/Lillite/Partage-P2P-Android/releases/download/v0.3.3/Partage-P2P-0.3.3-arm64.apk) · [Inventaire et limites par réseau](docs/reseaux.md) · [Relevé des serveurs eMule](docs/serveurs-emule.md)

## Salon Direct Connect

Ouvrir **Hubs Direct Connect · salons et fichiers**, saisir une adresse et choisir **Se connecter à ce hub**. Une adresse sans préfixe utilise NMDC. Pour ADC ou une connexion TLS, conserver le préfixe indiqué par l’annuaire. Le salon s’ouvre immédiatement et affiche l’état de la connexion. La vue **Hub** contient son nom et son sujet lorsqu’ils sont annoncés, les membres présents, les conversations et les transferts.

La résolution de l’adresse utilise le DNS du réseau Android actif. Le salon indique la phase de connexion et permet de l’annuler. Une négociation TCP établie qui reste silencieuse expire après 15 secondes. Après une erreur, **Réessayer la connexion** reprend les paramètres de la session.

Dans **Membres**, toucher un pseudo pour consulter ses dossiers ou lui écrire. Dans **Fichiers**, ouvrir un dossier puis toucher un fichier pour le télécharger dans **Téléchargements/Partage P2P**. Le bouton Retour remonte d’un dossier. **Discussion** reçoit les messages publics et **Recherche** interroge le hub. Sur un hub ADC, la mention **Actif** indique que le membre annonce un port entrant. En mode passif sur le téléphone, privilégier un membre actif qui annonce un volume partagé. Dans **Fichiers → Trouver un partage accessible**, le téléphone essaie au plus quatre membres à la suite et ouvre la première liste non vide reçue. On peut arrêter la recherche. Les échanges ADC prennent en charge les invitations directes et celles renvoyées en écho par le hub. Les messages et la liste des membres sont conservés en mémoire pendant la session.

Le workflow [Salon Direct Connect sur Android](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/android.yml) exerce deux clients sur un véritable serveur de test ADC/NMDC et les vues Android avec Robolectric. Les tests de salon n’envoient aucun message aux hubs publics.

## Installer et retrouver les commandes

Télécharger l’APK depuis un compte autorisé à lire le dépôt privé puis l’ouvrir sur le téléphone. La 0.3.3 met à jour les versions 0.1.0, 0.2.0, 0.3.0, 0.3.1 et 0.3.2 avec le même paquet et le même certificat. L’empreinte de l’APK figure dans les ressources de la version GitHub.

| Depuis l’accueil | Ce que fait le téléphone |
|---|---|
| **Réseau BitTorrent · DHT, PEX, LSD et ports** | Démarre le moteur et affiche le nombre de nœuds DHT que celui-ci connaît. Les huit réglages portent sur la DHT, la découverte locale LSD, µTP, UPnP, NAT-PMP, les erreurs NAT, les connexions sortantes pendant le partage et la validation des certificats HTTPS. Le moteur gère PEX sur les torrents publics compatibles. |
| **BitTorrent · transferts et réglages** | Ajout par magnet ou métadonnées v1, v2 ou hybrides, création de torrents, partage, priorités et sélection de fichiers, pairs, trackers, web seeds déclarés, reprise et limites de débit. Les restrictions des torrents privés sont conservées. |
| **Ouvrir la recherche → Rechercher sur mes réseaux connectés** | Le titre est transmis à toutes les sessions DC, G1, G2 et Soulseek déjà ouvertes. Chaque résultat indique le réseau et le pair. Le téléchargement part depuis cette liste. |
| **Ouvrir la recherche → Ajouter une source** | Internet Archive, extensions Python Nova importées depuis un fichier `.py`, sources Torznab et extensions HTML déclaratives. Les profils Python tournent localement. Un profil de commande d’un qBittorrent existant reste facultatif. |
| **eMule · eD2k et Kad** | Daemon aMule local, recherches serveur ou Kad, files, sources, partages, statistiques, liens eD2k, gestion des serveurs. La première installation dispose de 19 serveurs recoupés et d’un fichier d’amorçage de 200 contacts Kad. |
| **Rejoindre un hub Direct Connect** | Saisir une adresse ADC, ADCS, NMDC, NMDCS ou `dchub://`. Connexion depuis Android, hubs mémorisés, plusieurs sessions, recherche de fichiers et réception vérifiée par arbre Tiger (TTH). Mode passif par défaut. Le mode actif requiert des ports joignables. Les fichiers explicitement choisis sont copiés dans un dossier de partage DC et indexés avant l’annonce au hub. |
| **I2P, IPFS, Hyphanet et autres réseaux → Gnutella / Gnutella2** | Connexion à un ultrapeer G1 ou à un hub G2, cache d’amorçage HTTPS modifiable, recherche par titre et téléchargement direct. Le client teste les adresses du cache puis les candidats d’amorçage publics mémorisés pour le cache par défaut. Le retour par connexion inversée (push) et la recherche G2 itérative multi-hubs restent à implémenter. |
| **Soulseek** | Connexion au serveur et recherche sous le compte saisi sur le téléphone, mise en file et téléchargement depuis le pair. Le mot de passe de cette session reste en mémoire. Le transfert s’appuie sur la taille annoncée par le pair. Le client intégré ne publie pas de dossier Soulseek. |
| **IPFS** | Le nœud Kubo local cherche les fournisseurs et récupère les blocs par CID ou CID/chemin. Aucun compte de passerelle n’est nécessaire. Un titre seul ne fournit pas un CID. |
| **Routeur I2P** | i2pd démarre localement. Le client BitTorrent reçoit son adresse SAM et désactive le mélange avec les pairs Internet publics pour les torrents I2P. Une recherche peut viser le catalogue Postman ou un autre modèle d’URL `.i2p`. La navigation textuelle et le chargement des métadonnées utilisent le proxy local. Il faut des tunnels établis et un catalogue joignable. |
| **Hyphanet** | Démarrer Freenet Mobile sur le même Android. L’application reconnaît FProxy sur `127.0.0.1:8888`, ouvre ses index et récupère les clés CHK, SSK, USK et KSK. Le nœud compagnon s’installe séparément. |

Les fichiers reçus par DC, G1, G2, Soulseek, IPFS et Hyphanet apparaissent dans **Téléchargements/Partage P2P**. BitTorrent et aMule disposent de leurs propres dossiers et de leur file de transferts. Les réseaux publics ordinaires exposent l’adresse de connexion aux participants. Le routage I2P s’applique aux opérations I2P.

## Fichiers rares et recherche

La DHT et les trackers recherchent des pairs à partir d’une empreinte de torrent. PEX complète la liste pendant les échanges et LSD découvre les pairs du même réseau local. La recherche d’un titre doit être envoyée aux catalogues ou aux réseaux qui indexent des noms. Le programme conserve les sources de chaque résultat et regroupe les magnets quand il en connaît l’empreinte.

Le profil **Connexion instable** réserve la file automatique à un téléchargement et plafonne les connexions à 64 au total et 32 par torrent. Un plafond inférieur déjà configuré est respecté. La désactivation restaure les réglages précédents. Un autre profil peut être préférable sur une liaison rapide. Le débit réel dépend des pièces disponibles, des limites d’upload, du NAT et de la liaison radio.

1. Pour installer une extension, ouvrir **Recherche → Ajouter une source → Importer un script Python (.py) sur ce téléphone** et sélectionner le fichier. Conserver le nom d’origine du fichier Nova et de sa classe. Vérifier les domaines proposés. Un domaine exact et un motif tel que `*.archive.org` peuvent être autorisés séparément.
2. Pour un premier essai, le bouton d’exemple installe le [plugin Internet Archive](docs/exemples/archive_locale.py). Cocher la source dans l’écran de recherche. Le téléphone charge Python, exécute `search`, affiche les résultats puis appelle `download_torrent` si l’extension le définit.
3. Les bibliothèques Python livrées incluent `urllib`, `requests` et Beautiful Soup. Les extensions nécessitant un module natif non fourni, un navigateur interactif, une session d’un navigateur externe ou un programme système peuvent échouer. Un profil Torznab accepte une URL d’API et une clé. Les sources HTML utilisent un [modèle à sélecteurs](docs/source-html.exemple.json).

## Vérifications et portée

- **BitTorrent**. Avec la même révision de libtorrent4j sous Linux, une recherche BEP 5 a obtenu un endpoint auprès de nœuds DHT de test sans tracker. Un autre test a interrompu un torrent à source unique et comparé les 4 194 304 octets après reprise.
- **Direct Connect**. Sous émulation ARM64 avec Bionic, connexion, recherche et réception de 1 376 256 octets identiques sur uHub en ADC et sur GoHub en NMDC, avec une source distincte.
- **G1 et G2**. Le binaire Android a interrogé deux pairs de test implémentant les formats respectifs, téléchargé et vérifié la même charge de 1 376 256 octets pour chaque protocole.
- **Soulseek**. Le client Android a trouvé le fichier chez un client Python indépendant (aioslsk) et téléchargé les 1 376 256 octets via leurs protocoles de recherche et de transfert. Le serveur de rendez-vous était un serveur de test.
- **IPFS**. Deux dépôts et deux nœuds Kubo distincts. Le récepteur Android a obtenu par Bitswap un fichier de 640 001 octets identiques. Une requête RPC locale sans autorisation a été refusée.
- **Python**. Le moteur livré a été exécuté dans Chromium. Un plugin a interrogé une source de test avec `requests`, analysé le HTML avec Beautiful Soup et fourni le fichier torrent, vérifié octet par octet. Le test vérifie aussi l’origine HTTP attendue par le courtier de l’application.
- **I2P**. Le binaire ARM64 a accepté le dialogue SAM 3.3 après amorçage avec un fichier de reseed signé. La recherche sur le site Postman et le transfert public par tunnel restent à valider sur un appareil connecté.
- **eMule**. Le daemon et l’API Android ont été démarrés sous ARM64, leur connexion locale authentifiée, les serveurs d’amorçage lus et un fichier témoin ajouté à la file. Deux clients aMule de test ont aussi haché et demandé un fichier. L’environnement ne fournit que la boucle locale et aMule a écarté le serveur de test à cette adresse. Le transfert complet eD2k et la découverte de sources Kad restent à confirmer en réseau.
- **Appareil**. Les essais ci-dessus portent sur les moteurs et leurs interfaces. Les parcours visuels et les transferts prolongés écran éteint sur OxygenOS, la disponibilité des réseaux publics et le débit maximal sur mobile restent à qualifier. Aucun audit de sécurité indépendant n’a été réalisé.

L’[annuaire eMule](docs/serveurs-emule.md) présente 41 adresses publiques avec le type de réponse et l’heure du relevé. On peut consulter le [CSV](docs/serveurs-emule.csv) ou importer les [36 serveurs ayant fourni une réponse de statut UDP](docs/serveurs-udp.met). La liste des serveurs n’énumère pas les nœuds Kad.

## Compilation et essais

Prérequis de la distribution ARM64 sur Linux : JDK 21, Gradle 9.6.1, Android SDK Platform 36 et Build Tools 36.0.0, Go 1.24 ou ultérieur, Python 3.12, Git et dpkg-deb. Un strip AArch64 permet de réduire la taille des binaires aMule. Définir `ANDROID_HOME` et placer les outils dans le PATH.

```sh
python3 scripts/prepare.py
gradle -p .work/android :app:assemblePlayRelease
python3 tests/check.py
```

Le projet préparé et les binaires non signés se trouvent sous `.work/`. Les archives et les roues Python sont épinglées par SHA-256. Les versions des modules Go sont consignées dans `native/go.mod` et `native/go.sum`. Les adaptateurs spécifiques à Android se trouvent dans `native/build.py` et `scripts/integration.patch`. Utiliser un certificat de signature personnel pour une compilation distincte. Le [certificat public de la distribution](docs/certificat-public.pem) peut être utilisé pour comparer les empreintes.

`tests/python_plugin.py /chemin/vers/chromium` vérifie les extensions dans le moteur préparé. `WORKER=/chemin/vers/le-client python3 tests/protocol_download.py g1 g2` utilise deux pairs locaux. `WORKER_PREFIX` accepte une liste JSON d’arguments d’émulation pour le binaire Android. Le scénario `dc` accepte `UHUB` et `DC_TEST_SOURCE` (source de référence fournie dans `tests/dc_source.go`).

## Logiciels intégrés

Les ajouts de Partage P2P sont distribués sous [GPL v3 ou ultérieure](LICENSE). Les composants conservent leurs licences. Le paquet inclut les notices dans `assets/licences` et celles des modules Python dans `modules.zip`.

[LibreTorrent 4.1.1](https://github.com/proninyaroslav/libretorrent/tree/0dffe565ba94fff38e0eea4a326d01d38678d8fd) · [libtorrent4j](https://github.com/aldenml/libtorrent4j) · [Portage Android d’aMule](https://github.com/XG-DL/amule-android/tree/f93fd072f8f555d7a7bfde7f1150257b9d38dc72) · [Kubo](https://github.com/ipfs/kubo) · [i2pd](https://github.com/PurpleI2P/i2pd) · [dctk](https://github.com/aler9/dctk) · [soul](https://github.com/bh90210/soul) · [Pyodide](https://github.com/pyodide/pyodide) · [Extensions Nova](https://github.com/qbittorrent/search-plugins)
