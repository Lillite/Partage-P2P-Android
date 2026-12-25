# Famille LB de docs/ORIGINES.md

Cahier du lot 1b de l'inventaire BitTorrent : la fenêtre d'ajout et le détail du torrent, LB-1 à LB-36 (accepté d'avance le 14 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| LB-1 | Arbre des dossiers à l'ajout : dossiers repliables, case de dossier, tailles, filtre par nom et par type | qBittorrent, Flud, LibreTorrent | — | qBittorrent, Flud, LibreTorrent | — | — | net-bittorrent (BtFileTree.kt), app (ui/BtFileTreeUi.kt, ui/AddTorrentScreen.kt) | Combine : qBittorrent + Flud + LibreTorrent | Réimplémentation | Fait (PR 91) |
| LB-2 | Renommer le torrent à l'ajout | qBittorrent | — | qBittorrent | — | — | net-bittorrent (BtLayout, AddOptions.renames, renamed_files) | — | Réimplémentation | Fait (PR 91) |
| LB-3 | Disposition du contenu (Original, Créer un sous-dossier, Pas de sous-dossier) avec aperçu du chemin | qBittorrent | — | qBittorrent | — | — | net-bittorrent (BtLayout), app (ui/AddTorrentScreen.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-4 | Premiers et derniers morceaux d'abord par torrent (ajout et détail) | qBittorrent | — | qBittorrent, libtorrent | — | — | net-bittorrent (TorrentMeta.firstLast, setFirstLast) | — | Réimplémentation | Fait (PR 91) |
| LB-5 | Limites dès l'ajout : débits, connexions, envois simultanés, ratio et durée de partage | qBittorrent, Deluge | — | qBittorrent, Deluge | — | — | net-bittorrent (AddOptions, checkShareLimits), app (ui/AddTorrentScreen.kt) | Combine : qBittorrent + Deluge | Réimplémentation | Fait (PR 91) |
| LB-6 | Espace libre du dossier face à la taille cochée, avertissement à l'ajout | qBittorrent, Flud | — | qBittorrent, Flud | — | — | app (ui/AddTorrentScreen.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-7 | Code QR du lien magnet (court ou complet) | eMule de l'appli, Flud | Partage P2P (eMule) | Flud | — | magnet | app (ui/TorrentDetailExtras.kt, QrCode de zxing) | Combine : eMule + Flud | Réimplémentation | Fait (PR 91) |
| LB-8 | Tout copier : nom, empreintes, dossier, magnet, appui long sur les lignes d'Infos | qBittorrent | — | qBittorrent | — | — | app (ui/TorrentDetailExtras.kt, ui/TorrentDetailScreen.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-9 | Déplacer plusieurs torrents avec un seul sélecteur de dossier | qBittorrent | — | qBittorrent | — | — | net-bittorrent (moveMany), app (ui/TorrentsScreen.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-10 | Super-seeding après l'ajout, seulement sur un torrent complet | qBittorrent, BiglyBT | — | qBittorrent, BiglyBT, libtorrent | — | — | net-bittorrent (setSuperSeedingChecked) | — | Réimplémentation | Fait (PR 91) |
| LB-11 | Commentaire (liens ouvrables), créé avec, créé le, source | qBittorrent | — | qBittorrent | — | BEP 3 | net-bittorrent (TorrentFields) | — | Réimplémentation | Fait (PR 91) |
| LB-12 | Graphique de débit du torrent (2 min à la seconde, 1 h à la minute) | qBittorrent, BiglyBT | — | qBittorrent, BiglyBT | — | — | net-bittorrent (TorrentRates), app (ui/TorrentDetailTabs.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-13 | Journal du torrent, 500 lignes, filtre erreurs | BiglyBT, Deluge | — | BiglyBT, Deluge, libtorrent (alertes) | — | — | net-bittorrent (TorrentLog, TorrentLogListener) | — | Réimplémentation | Fait (PR 91) |
| LB-14 | Envois simultanés max. dans les limites du torrent | qBittorrent | — | qBittorrent, libtorrent | — | — | app (ui/TorrentDetailScreen.kt), net-bittorrent (setLimits) | — | Réimplémentation | Fait (PR 91) |
| LB-15 | Priorité d'un dossier | qBittorrent | — | qBittorrent | — | — | net-bittorrent (BtFileTree.withFolderPriority) | — | Réimplémentation | Fait (PR 91) |
| LB-16 | Renommer un dossier | qBittorrent | — | qBittorrent | — | — | net-bittorrent (BtRename.folder, renameFolder) | — | Réimplémentation | Fait (PR 91) |
| LB-17 | Ouvrir ou partager un fichier terminé depuis l'onglet Fichiers | Flud, LibreTorrent | — | Flud, LibreTorrent | Android (FileProvider) | — | app (ui/TorrentDetailFiles.kt, FinishedFiles) | — | Réimplémentation | Fait (PR 91) |
| LB-18 | Tri, filtre et fiche des pairs, drapeaux expliqués | qBittorrent, BiglyBT | — | qBittorrent, BiglyBT | — | — | net-bittorrent (PeerSort), app (ui/TorrentDetailFiles.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-19 | Nom d'hôte d'un pair à la demande, en cache, jamais pour I2P | qBittorrent (résolution des pays et des noms) | — | qBittorrent | — | DNS inverse | app (ui/TorrentDetailFiles.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-20 | Ordre des fichiers : nom, taille, progression, priorité, ordre du torrent | qBittorrent | — | qBittorrent | — | — | net-bittorrent (BtFileTree.Sort) | — | Réimplémentation | Fait (PR 91) |
| LB-21 | Priorité d'une plage de pièces et carte des priorités | BiglyBT | — | BiglyBT, libtorrent | — | — | net-bittorrent (setPieceRange, piecePriorities) | — | Réimplémentation | Fait (PR 91) |
| LB-22 | Temps restant avant le ratio visé | BiglyBT | — | BiglyBT | — | — | net-bittorrent (secondsToRatio) | — | Réimplémentation | Fait (PR 91) |
| LB-23 | Renommage en série : texte ou expression régulière, numérotation, aperçu, conflits refusés | qBittorrent (renommage multiple) | — | qBittorrent | — | — | net-bittorrent (BtRename.batch, renameMany) | — | Réimplémentation | Fait (PR 91) |
| LB-24 | Rapport texte d'un torrent, adresses masquées | BiglyBT | — | BiglyBT | — | — | net-bittorrent (TorrentReport) | — | Réimplémentation | Fait (PR 91) |
| LB-25 | Onglet Avancé : gaspillage, pièces ratées, temps depuis envoi et réception, candidats | qBittorrent, Deluge | — | qBittorrent, Deluge, libtorrent | — | — | net-bittorrent (TorrentAdvanced) | — | Réimplémentation | Fait (PR 91) |
| LB-26 | Vue essaim : pièces de chaque pair connecté | BiglyBT (vue essaim) | — | BiglyBT | — | — | net-bittorrent (SwarmView, swarm) | — | Réimplémentation | Fait (PR 91) |
| LB-27 | Marquer un torrent comme torrent I2P (I2P seul, ou mixte selon le réglage) | BiglyBT (réseaux par torrent) | — | BiglyBT, libtorrent | I2P | — | net-bittorrent (setI2pOnly) | — | Réimplémentation | Fait (PR 91) |
| LB-28 | Disponibilité par fichier | qBittorrent | — | qBittorrent | — | — | net-bittorrent (BtFileTree.fileAvailability) | — | Réimplémentation | Fait (PR 91) |
| LB-29 | DHT, PEX, LSD par torrent et pairs par source, grisés sur un torrent privé | BiglyBT, Deluge | — | BiglyBT, Deluge, libtorrent | — | BEP 5, BEP 11, BEP 14 | net-bittorrent (setSources, PeerSources, TorrentSourceFlags) | — | Réimplémentation | Fait (PR 91) |
| LB-30 | Détail à huit onglets : Graphique, Journal, Avancé ajoutés | qBittorrent, BiglyBT | — | qBittorrent, BiglyBT | — | — | app (ui/TorrentDetailScreen.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-31 | Accessibilité de l'arbre, des cases, des cartes et du graphique | Android (TalkBack) | — | — | Android | — | app (ui/BtFileTreeUi.kt, ui/TorrentDetailTabs.kt, ui/TorrentDetailFiles.kt) | — | Réimplémentation | Fait (PR 91) |
| LB-32 | Arbre de 10 000 fichiers fluide (test automatique) | Règles du projet | — | — | — | — | app (androidTest DetailTorrentTest) | — | Réimplémentation | Fait (PR 91) |
| LB-33 | Torrent privé : aucune fonction maison, interrupteurs grisés | Règles du projet | — | — | — | — | net-bittorrent (TorrentSourceFlags.canChange, setSources) | — | Réimplémentation | Fait (PR 91) |
| LB-34 | Captures clair et sombre de l'ajout et du détail | Règles du projet | — | — | — | — | app (androidTest DetailTorrentTest) et CI | — | Réimplémentation | Fait (PR 91) |
| LB-35 | Documentation (ORIGINES, nouveautés) | Règles du projet | — | — | — | — | docs | — | Réimplémentation | Fait (PR 91) |
| LB-36 | Relecture indépendante | Règles du projet | — | — | — | — | PR | — | Réimplémentation | Fait (PR 91) |
