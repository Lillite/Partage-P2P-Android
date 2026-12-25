# Famille BEP de docs/ORIGINES.md

Protocoles et BEP recensés dans l'inventaire BitTorrent (numérotation BEP-n créée ici) (9 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| BEP-1 |BEP 16 super-seeding : Diffuser un fichier qu'on est seul à avoir | BEP 16 super-seeding | — | — | — | BEP 16 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Caché après l'ajout (BU-26) |
| BEP-2 |BEP 24 IP externe : Le tracker dit notre adresse publique | BEP 24 IP externe | — | — | — | BEP 24 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À afficher (BU-21, BU-63) |
| BEP-3 |BEP 33 scrape DHT : Compter complets et incomplets sans tracker | BEP 33 scrape DHT | — | — | — | BEP 33, DHT | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire (BU-81) |
| BEP-4 |BEP 38 données locales : Retrouver des fichiers déjà présents (torrents semblables, collections) | BEP 38 données locales | — | — | — | BEP 38 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire (BU-87) |
| BEP-5 |BEP 43 DHT en lecture seule : Rester client DHT sans servir les autres : économise batterie et forfait en données mobiles | BEP 43 DHT en lecture seule | — | — | — | BEP 43, DHT | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire (automatique en mobile) |
| BEP-6 |BEP 44 et 46 DHT put/get, torrents mutables : Publier un dossier qui évolue sous une clé publique | BEP 44 et 46 DHT put/get, torrents mutables | — | — | — | BEP 44, DHT | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire (BU-86) |
| BEP-7 |BEP 48 scrape tracker : Chiffres par tracker | BEP 48 scrape tracker | — | — | — | BEP 48 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À afficher (BU-50) |
| BEP-8 |BEP 52 v2 et hybride : Torrents nouvelle génération | BEP 52 v2 et hybride | — | — | — | BEP 52 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Fait (ajout, création, empreintes) |
| BEP-9 |BEP 55 holepunch : Joindre deux pairs derrière une box sans port ouvert | BEP 55 holepunch | — | — | — | BEP 55 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Dans le moteur ; à vérifier et afficher dans le test de joignabilité |
| BEP-10 |WebTorrent : Échanger avec les navigateurs (WebRTC) | WebTorrent | — | WebTorrent | — | WebRTC | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Compilé, à activer et régler (serveur STUN, pairs WebRTC affichés) |
| BEP-11 |I2P : Réseau anonyme | I2P | — | — | — | I2P | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Partiel (BU-67) |
| BEP-12 |Torrents SSL (extension libtorrent) : Essaim réservé à ceux qui ont le certificat | Torrents SSL (extension libtorrent) | — | libtorrent | — | — | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire, priorité basse |
| BEP-13 |BEP 39 mise à jour par URL : Le torrent indique où trouver sa version suivante | BEP 39 mise à jour par URL | — | — | — | BEP 39 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire, priorité basse |
| BEP-14 |BEP 23 listes compactes, BEP 31 réessai des trackers, BEP 45 DHT multi-adresses : Fonctionnement interne | BEP 23 listes compactes, BEP 31 réessai des trackers, BEP 45 DHT multi-adresses | — | — | — | BEP 23, BEP 31, BEP 45, DHT | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Fait (moteur) |
| BEP-15 |BEP 26 annonce Zeroconf : Découverte locale façon KTorrent | BEP 26 annonce Zeroconf | — | — | — | BEP 26 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Couvert par LSD (BEP 14) |
| BEP-16 |Extensions du magnet : xs=, as=, x.pe=, ws=, so= : Source exacte, pairs et web seeds inclus dans le lien | Extensions du magnet : xs=, as=, x.pe=, ws=, so= | — | — | — | magnet | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Partiel : x.pe, ws, so gérés par le moteur ; xs et as à faire (BU-125) |
| BEP-17 |Smart ban : Bannir le pair qui envoie des données corrompues | Smart ban | — | — | — | — | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Fait (moteur) |
| BEP-18 |Notes de torrents dans la DHT (BEP 44) : Avis et commentaires entre utilisateurs de l'appli | Notes de torrents dans la DHT (BEP 44) | — | — | — | DHT, BEP 44 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | À faire (BU-115) |
| BEP-19 |BEP 8 brouillage tracker, BEP 18 moteur de recherche, BEP 22 tracker local, BEP 25 caches de FAI, BEP 28 échange de trackers, BEP 30 arbres de Merkle : Brouillons abandonnés ou remplacés | BEP 8 brouillage tracker, BEP 18 moteur de recherche, BEP 22 tracker local, BEP 25 caches de FAI, BEP 28 échange de trackers, BEP 30 arbres de Merkle | — | — | — | BEP 8, BEP 18, BEP 22, BEP 25, BEP 28, BEP 30 | libtorrent 2.1.3 (moteur) ou appli | — | Réimplémentation | Écartés (MSE, LSD et v2 les remplacent) |
