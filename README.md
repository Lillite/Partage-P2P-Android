# Partage P2P pour Android

Client Android en français qui réunit BitTorrent, eDonkey2000 et Kad. Version 0.1.0 pour Android 13 ou ultérieur, architecture ARM64. Les transferts de ces trois réseaux tournent sur le téléphone. Les écrans d’accueil et de recherche utilisent Material, le thème clair ou sombre du système et des libellés textuels.

[Télécharger la version Android](https://github.com/Lillite/Partage-P2P-Android/releases/tag/v0.1.0) · [Inventaire des réseaux et faisabilité](docs/reseaux.md) · [Serveurs eMule, adresses et ports](docs/serveurs-emule.md) · [CSV horodaté](docs/serveurs-emule.csv) · [Liste server.met](docs/serveurs-udp.met)

## Installer et commencer

1. Depuis le téléphone connecté au compte GitHub autorisé, ouvrir la version ci-dessus, télécharger le fichier APK et lancer l’installation. Le nom du paquet est `fr.lillite.partage`.
2. Pour un torrent connu, coller un magnet ou sélectionner un fichier `.torrent`. Les priorités de fichiers, les débits, les trackers et les pairs se consultent dans le moteur BitTorrent.
3. Pour un fichier eMule, coller son lien `ed2k://` ou ouvrir **Rechercher un fichier**, puis **Interroger Kad** ou **Interroger les serveurs eD2k**. Le moteur aMule gère les connexions et sa propre file de transferts. Au premier démarrage, il dispose de 19 adresses de serveurs recoupées et d’un fichier d’amorçage de 200 contacts Kad. Leur disponibilité varie.
4. Pour les fichiers rares, maintenir le partage et laisser les pièces déjà reçues sur le téléphone. Le profil **Connexion instable** concentre les transferts BitTorrent automatiques sur un téléchargement et plafonne les connexions à 64 au total et 32 par torrent. Il préserve les plafonds inférieurs déjà configurés et restaure les réglages à la désactivation.

L’APK signé pèse 25 212 290 octets (24,04 Mio). Son empreinte SHA-256 est `92391c22f1f19bd20b08ca9e8b187950cf7693cf3652ab9058c9f1549733f388`. La signature Android v3 a été vérifiée. L’empreinte SHA-256 du certificat est `ee0079248bd58271873a195daaec62640635d5747e7d160839246a65377f96e5`. La signature et les segments natifs des trois moteurs ont été vérifiés, y compris leur alignement sur 16 Kio.

## Connexions disponibles

| Réseau | Où se font la connexion et le transfert |
|---|---|
| BitTorrent public et privé | Moteur LibreTorrent et libtorrent4j embarqués. Métadonnées v1, v2 et hybrides, trackers, reprise, choix des fichiers, DHT, PEX et découverte locale selon le type de torrent et les préférences. Les restrictions des torrents privés restent applicables. |
| eDonkey2000 et Kad | Moteur aMule ARM64 et interface de contrôle locale. Recherche eD2k globale ou Kad, liens, files, partages, suivi des sources et serveur choisi. Kad utilise ses propres contacts. |
| BitTorrent sur I2P | Le moteur embarqué dialogue en SAM avec un routeur I2P démarré séparément. Renseigner le routeur dans les préférences I2P et utiliser un torrent correctement identifié I2P. Le mélange de pairs publics et I2P est désactivé par défaut. |
| IPFS et Hyphanet (Freenet classique) | Le téléphone ouvre le CID ou la clé sur la passerelle IPFS ou le FProxy de l’utilisateur. C’est ce nœud qui échange les blocs. |
| Gnutella et Gnutella2, Direct Connect et Soulseek | Raccourcis vers les interfaces Web de Shareaza Remote, AirDC++ Web ou slskd. Il faut disposer du client correspondant. La recherche et les transferts s’exécutent sur cette machine. |

L’[inventaire](docs/reseaux.md) examine aussi GNUnet FS, RetroShare, les réseaux japonais, les systèmes historiques, Usenet, XDCC, les réseaux radio et d’autres familles de partage. L’annuaire eMule inclut 41 adresses publiques à différents niveaux de vérification le 6 décembre 2026. L’écran des serveurs peut actualiser la liste depuis la source de mesures et permet l’ajout individuel.

## Ajouter des sources de recherche

Dans **Recherche → Ajouter une source**, choisir un des formats suivants. Chaque source cochée reçoit le texte saisi au lancement de la recherche. Internet Archive est préconfiguré. Un résultat de catalogue peut renvoyer à des métadonnées ou à un essaim devenus indisponibles.

- **Torznab**. Copier l’URL Torznab complète, terminée par le point d’accès API, depuis Jackett ou Prowlarr et saisir sa clé. Chaque indexeur requiert ses propres droits d’accès.
- **Scripts qBittorrent**. Activer les extensions de recherche sur son propre qBittorrent, puis enregistrer l’URL de son interface Web et ses identifiants dans l’application. Le serveur exécute ses scripts Python activés. Le téléphone récupère les résultats et peut ouvrir les magnets ou métadonnées accessibles. Les modules qui exigent un traitement supplémentaire du lien par le script distant peuvent nécessiter l’interface de qBittorrent.
- **Extension HTML**. Adapter le [modèle JSON](docs/source-html.exemple.json) aux sélecteurs du site voulu et l’importer. `{q}` contient la requête encodée et `{page}` le numéro de page. Le sélecteur du lien doit renvoyer un magnet ou un fichier torrent accessible. Ce format lit le HTML renvoyé par le serveur. Le JavaScript des pages ne s’exécute pas.

Les résultats BitTorrent sont regroupés par empreinte lorsqu’elle est disponible. L’écran affiche les sources interrogées, leurs erreurs et les compteurs annoncés. Les réponses eD2k et Kad s’ouvrent dans l’interface aMule. La DHT BitTorrent recherche les pairs d’un torrent identifié par son empreinte. Elle ne fournit aucun index mondial de titres.

## Confidentialité et limites de cette version

Les pairs BitTorrent publics et eD2k voient normalement l’adresse IP de connexion. Les réglages du routeur I2P portent sur les torrents I2P. Les recherches envoyées aux indexeurs ordinaires suivent leur propre connexion. Les accès distants et les indexeurs utilisent HTTPS, avec une exception HTTP pour la boucle locale. Les identifiants des sources sont chiffrés avec AES-GCM et une clé de l’Android Keystore. Les interfaces de contrôle aMule écoutent sur la boucle locale. La sauvegarde automatique Android de l’application est désactivée.

La disponibilité d’un fichier dépend de l’ensemble des pièces détenues par des sources joignables. Un smartphone derrière le NAT d’un opérateur peut recevoir moins de connexions entrantes. La parité avec toutes les fonctions des clients PC, les performances sur réseau mobile réel, l’autonomie et le fonctionnement prolongé écran éteint sur OnePlus restent à qualifier. Cette version n’a pas fait l’objet d’un audit de sécurité indépendant.

## Compiler depuis le dépôt

Prérequis de compilation : Python 3.9 ou ultérieur, Git, JDK 21, Gradle 9.6.1, Android SDK Platform 36 et Build Tools 36.0.0. Définir `ANDROID_HOME` et placer Gradle et le JDK dans le PATH. Un `llvm-strip` compatible AArch64 permet de réduire la taille des deux exécutables aMule.

```sh
python3 scripts/prepare.py
gradle -p .work/android :app:assemblePlayRelease
```

L’APK non signé se trouve dans `.work/android/app/build/outputs/apk/play/release/`. La préparation contrôle le SHA-256 des deux archives amont, fusionne les composants et applique l’intégration suivie dans ce dépôt. Les bibliothèques aMule ARM64 proviennent des binaires de la révision Android épinglée. Les instructions de recompilation des composants natifs sont également dans ce projet amont. Le certificat public de la distribution est disponible [au format PEM](docs/certificat-public.pem).

## Vérifications effectuées

- Recherche testée sur des réponses déterministes Torznab, HTML et qBittorrent, avec pagination, authentification, cookies, dédoublonnage par empreinte et refus de schémas non prévus.
- Transfert BitTorrent local entre deux sessions de la même révision libtorrent4j que l’APK, sur Linux x86-64. Sur deux essais, le récepteur a été interrompu à 114 688 puis à 163 840 octets vérifiés. Après chaque redémarrage, les 4 194 304 octets obtenus étaient identiques au fichier témoin. Le seul pair était connu à l’avance.
- Exécution des binaires Android ARM64 d’aMule sous émulation avec les bibliothèques système Android. Authentification sur l’API locale, lecture des 19 serveurs de démarrage et ajout d’un fichier témoin eD2k à la file. Un transfert public eD2k de bout en bout, une session I2P réelle et les parcours d’interface sur téléphone physique restent à tester.

Les deux scénarios Java se relancent avec `python3 tests/check.py` sous Linux x86-64 avec un JDK 21. Le premier lancement télécharge depuis Maven Central les quatre dépendances à empreintes vérifiées. Les fichiers de test utilisent la boucle locale.

## Sources et licences

- [LibreTorrent, révision intégrée](https://github.com/proninyaroslav/libretorrent/tree/0dffe565ba94fff38e0eea4a326d01d38678d8fd), version 4.1.1, et [libtorrent4j](https://github.com/aldenml/libtorrent4j), version 2.1.0-38.
- [Portage Android d’aMule, révision intégrée](https://github.com/XG-DL/amule-android/tree/f93fd072f8f555d7a7bfde7f1150257b9d38dc72), version 0.1.10. [Projet aMule](https://github.com/amule-project/amule).
- [Contacts Kad de démarrage](https://upd.emule-security.org/nodes.dat), SHA-256 `3fe00acbebf517e1e9fa920724e3c4699a59fb75827b711b2945d1681b24d6e2`. Les sources et dates des annuaires figurent dans le relevé des serveurs.

Les ajouts de cette distribution sont sous [GPL v3 ou ultérieure](LICENSE). Chaque composant amont conserve sa licence et ses attributions, également incluses dans les ressources de l’APK.
