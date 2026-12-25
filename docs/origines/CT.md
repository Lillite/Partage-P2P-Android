# Famille CT de docs/ORIGINES.md

Cahier « Créer un torrent depuis l'onglet Torrents », CT-1 à CT-23 (accepté d'avance le 10 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| CT-1 | « Créer un torrent » dans le bouton + de l'onglet Torrents | Demande du mainteneur (10 déc. 2026), comme le + d'eMule | eMule (bouton + des téléchargements) | qBittorrent, Transmission (création depuis la liste) | — | — | app (ui/TorrentsScreen.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-2 | Fenêtre plein écran « Créer un torrent » ouverte de partout | Conception Partage P2P | — | — | — | — | app (ui/ToolsScreens.kt, CreateTorrentWindow.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-3 | Réglages › Outils › Créer un torrent gardé | Écran existant (étape 5 BitTorrent) | — | — | — | — | app (ui/SettingsScreen.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-4 | Bouton « Créer un torrent » sur l'Accueil | Conception Partage P2P | — | — | — | — | app (ui/HomeScreen.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-5 | Raccourci « Créer un torrent » de l'icône de l'appli | Raccourcis d'Android (CF-74) | — | — | Android ShortcutManager | — | app (Shortcuts.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-6 | « Créer un torrent avec ces fichiers » depuis le menu Partager d'Android | Conception Partage P2P | — | — | Android (ACTION_SEND) | — | app (MainViewModel.kt, ui/Messaging.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-7 | Bandeau de création en cours dans l'onglet Torrents | Conception Partage P2P | — | — | — | — | app (ui/ToolsScreens.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-8 | Sélecteurs visuels : explorateur intégré et sélecteur d'Android converti en chemin réel | Règle du mainteneur (jamais de chemin tapé) | — | — | Android SAF | — | app (MainViewModel.kt, CreateTorrentWindow.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-9 | Sélection fichier par fichier d'un dossier | Conception Partage P2P | — | qBittorrent (création), libtorrent | — | — | net-bittorrent (BtTools.kt CreateRules.Filter), app | — | Réimplémentation | Fait, PR 49 |
| CT-10 | Ignorer les fichiers cachés au choix | libtorrent (filtre de liste) | — | libtorrent | — | — | net-bittorrent (BtTools.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-11 | Résumé avant création : fichiers, taille, pièces | libtorrent (taille de pièce automatique) | — | libtorrent | — | BEP 3, BEP 52 | net-bittorrent (CreateRules.autoPieceSize) | — | Réimplémentation | Fait, PR 49 |
| CT-12 | Version v1, v2 seul ou hybride | libtorrent create_torrent | — | libtorrent | — | BEP 3, BEP 52 | net-bittorrent (BtTools.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-13 | Taille de pièce manuelle avec nombre de pièces | libtorrent create_torrent | — | libtorrent | — | BEP 3, BEP 52 | net-bittorrent, app | — | Réimplémentation | Fait, PR 49 |
| CT-14 | Trackers par niveau et web seeds contrôlés | libtorrent add_tracker, add_url_seed | — | libtorrent | — | BEP 12, BEP 19 | net-bittorrent (CreateRules) | — | Réimplémentation | Fait, PR 49 |
| CT-15 | Source, créateur, date de création | mktorrent, qBittorrent (champ source), libtorrent | — | qBittorrent, libtorrent | mktorrent | BEP 3 | core (TorrentFiles.withInfoSource), net-bittorrent | — | Réimplémentation | Fait, PR 49 |
| CT-16 | Options avancées : dates, liens symboliques, alignement v1, attributs, nœuds DHT, similaires, collections | libtorrent create_torrent | — | libtorrent | — | BEP 5, BEP 38, BEP 47 | net-bittorrent (BtTools.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-17 | Torrent privé : jamais de tracker public ni de nœud DHT | Règle « torrent privé » du projet | — | libtorrent | — | BEP 27 | net-bittorrent (CreateRules.sanitize, TorrentEngine) | — | Réimplémentation | Fait, PR 49 |
| CT-18 | Partage immédiat avec super-seeding, catégorie et étiquettes | libtorrent (super_seeding), qBittorrent (catégories) | — | libtorrent, qBittorrent | — | BEP 16 | net-bittorrent (TorrentEngine.createTorrent) | — | Réimplémentation | Fait, PR 49 |
| CT-19 | Fiche du résultat et actions .torrent communes | Actions .torrent de la PR 37 | — | — | — | BEP 9 | app (ui/ToolsScreens.kt, TorrentFileActions.kt), core (TorrentFiles.layout) | — | Réimplémentation | Fait, PR 49 |
| CT-20 | Progression, calcul poursuivi fenêtre fermée | Conception Partage P2P | — | — | — | — | app (MainViewModel.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-21 | Derniers choix mémorisés | Conception Partage P2P | — | qBittorrent (création) | — | — | app (CreateTorrentWindow.kt CreateTorrentMemory) | — | Réimplémentation | Fait, PR 49 |
| CT-22 | Erreurs claires en français | Conception Partage P2P | — | — | — | — | app (MainViewModel.kt) | — | Réimplémentation | Fait, PR 49 |
| CT-23 | Section datée des nouveautés | Règle du projet | — | — | — | — | app (assets/nouveautes.txt) | — | Réimplémentation | Fait, PR 49 |
