# Famille LC de docs/ORIGINES.md

Cahier du lot 3a de l'inventaire BitTorrent : l'organisation des téléchargements, LC-1 à LC-27 (accepté d'avance le 14 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| LC-1 | Dossiers surveillés : chaque .torrent ou .magnet déposé est ajouté, puis supprimé ou renommé « .added » | qBittorrent, Transmission, Deluge | — | qBittorrent, Transmission, Deluge | — | — | net-bittorrent (BtOrganize.kt WatchFolder), app (BtOrganizer.kt, ui/OrganizeScreen.kt) | Combine : qBittorrent + Transmission | Réimplémentation | Fait (PR 99) |
| LC-2 | Dossier des téléchargements en cours, déplacement vers le dossier final à la fin | qBittorrent, Transmission | — | qBittorrent, Transmission | — | — | net-bittorrent (TorrentEngine organizeAdd, organizeFinished, onStorageMoved ; TorrentMeta.finalPath) | — | Réimplémentation | Fait (PR 99) |
| LC-3 | Dossier par catégorie, sous-catégories « Films/HD », déplacement au changement de catégorie | qBittorrent | — | qBittorrent | — | — | net-bittorrent (CategoryFolders, setCategoryAndMove), app (ui/OrganizeLists.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-4 | Motifs d'exclusion de fichiers (« *.exe », « *sample* »…), à l'ajout et à la réception des métadonnées | qBittorrent 5, BiglyBT | — | qBittorrent, BiglyBT | — | — | net-bittorrent (ExcludePatterns, organizeMetadata) | Combine : qBittorrent + BiglyBT | Réimplémentation | Fait (PR 99) |
| LC-5 | Suffixe « .!pp » des fichiers incomplets, retiré fichier par fichier | qBittorrent (.!qB), µTorrent (.!ut) | — | qBittorrent, µTorrent | — | — | net-bittorrent (PartSuffix, onFileCompleted, dropSuffixes) | — | Réimplémentation | Fait (PR 99) |
| LC-6 | Copie du .torrent à l'ajout et à la fin dans un dossier choisi | qBittorrent | — | qBittorrent | — | — | net-bittorrent (copyTorrentTo) | — | Réimplémentation | Fait (PR 99) |
| LC-7 | Fichiers terminés annoncés à la galerie et à la musique | Android MediaScanner | — | — | Android | — | app (files/OrganizeFinished.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-8 | Action à la fin d'un téléchargement (pause, retrait, retrait avec fichiers, super-seeding) | qBittorrent, BiglyBT | — | qBittorrent, BiglyBT | — | — | net-bittorrent (EndAction, endOf, endAction) | Combine : qBittorrent + BiglyBT | Réimplémentation | Fait (PR 99) |
| LC-9 | Règles d'ajout par tracker, nom, étiquette, catégorie (catégorie, étiquettes, dossier, limites, fin) | BiglyBT, Deluge AutoAdd/Label | — | BiglyBT, Deluge | — | — | net-bittorrent (BtRule), app (ui/OrganizeLists.kt) | Combine : BiglyBT + Deluge | Réimplémentation | Fait (PR 99) |
| LC-10 | Quand tout est terminé : rien, tout mettre en pause ou quitter | qBittorrent, µTorrent | — | qBittorrent, µTorrent | — | — | net-bittorrent (AllDone), app (BtOrganizer.kt, TransferService.stopAll) | — | Réimplémentation | Fait (PR 99) |
| LC-11 | Arrêt automatique à la réception des métadonnées ou après la vérification | qBittorrent 4.6+ | — | qBittorrent | — | — | net-bittorrent (StopCondition, stopNow), app (ui/AddTorrentOrganize.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-12 | Avertissement de faux probables à l'ajout | Partage P2P (Danger, lot F) | — | — | — | — | net-bittorrent (FakeCheck), app (ui/AddTorrentOrganize.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-13 | Préréglages d'ajout de torrents | Partage P2P (préréglages eD2k), BiglyBT | — | BiglyBT | — | — | net-bittorrent (BtAddPreset), app (ui/AddTorrentOrganize.kt, ui/OrganizeLists.kt) | Combine : Partage P2P + BiglyBT | Réimplémentation | Fait (PR 99) |
| LC-14 | Magnet « xs= » (.torrent exact, HTTPS, même empreinte) et « as= » (source web) | BEP 9, spécification magnet | — | — | — | Magnet xs/as | net-bittorrent (MagnetSources, exactSource) | — | Réimplémentation | Fait (PR 99) |
| LC-15 | Déplacer un seul fichier, pointer vers des données déjà ailleurs | qBittorrent, Deluge | — | qBittorrent, Deluge | — | — | net-bittorrent (moveFile, relocate), app (ui/FileTool.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-16 | .nfo, .sfv et .md5 : texte lisible et contrôle des sommes à la fin | Usages scène, BiglyBT | — | BiglyBT | — | SFV (CRC32), MD5 | net-bittorrent (ChecksumFiles), app (ui/FileTool.kt, files/OrganizeFinished.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-17 | Contenu d'une archive .zip encore en téléchargement | BiglyBT | — | BiglyBT | — | ZIP (répertoire central) | net-bittorrent (PartialZip), app (ui/FileTool.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-18 | Vitesse d'écriture des dossiers de téléchargement, conseil face à la mémoire interne | Partage P2P | — | — | — | — | core (files/WriteSpeed.kt), app (ui/OrganizeScreen.kt, ui/DiagnosticHub.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-19 | Ordre de téléchargement des fichiers | BiglyBT, Vuze | — | BiglyBT | — | — | net-bittorrent (FileOrder, setFileOrder), app (ui/FileTool.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-20 | Limite d'inactivité et action au choix à une limite de partage | qBittorrent 4.4+ | — | qBittorrent | — | — | net-bittorrent (ShareLimits, checkShareLimits, BtSettings) | — | Réimplémentation | Fait (PR 99) |
| LC-21 | Cartes mémoire et clés USB : dossier de l'appli toujours accessible en écriture dans le sélecteur | Android | — | — | Android | — | app (ui/FileBrowser.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-22 | Torrent privé : aucun « xs= » ailleurs que chez son tracker, aucun « as= » | Règle « torrent privé » du projet | — | — | — | — | net-bittorrent (MagnetSources.allowed, addMagnet) | — | Réimplémentation | Fait (PR 99) |
| LC-23 | Page Réglages › BitTorrent › Organisation | Règles du projet | — | — | — | — | app (ui/OrganizeScreen.kt, ui/OrganizeParts.kt, ui/OrganizeLists.kt, ui/SettingsScreen.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-24 | Accessibilité : lignes à interrupteur entières, états lus, avertissements annoncés | Règles du projet | — | — | — | — | app (ui/OrganizeParts.kt, ui/AddTorrentOrganize.kt) | — | Réimplémentation | Fait (PR 99) |
| LC-25 | Captures clair et sombre | Règles du projet | — | — | — | — | app (androidTest OrganisationTest) et CI | — | Réimplémentation | Fait (PR 99) |
| LC-26 | Documentation (ORIGINES, REGLAGES, nouveautés) | Règles du projet | — | — | — | — | docs | — | Réimplémentation | Fait (PR 99) |
| LC-27 | Relecture indépendante | Règles du projet | — | — | — | — | PR | — | Réimplémentation | Fait (PR 99) |
