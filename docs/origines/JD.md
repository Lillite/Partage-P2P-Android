# Famille JD de docs/ORIGINES.md

Cahier « un seul onglet pour journaux, plantages et rapports », JD-1 à JD-30 (accepté d'avance le 14 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| JD-1 |Une seule entrée « Journal, plantages et rapports » dans Réglages › Application à la place de quatre, résumé avec les plantages pas encore lus | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (SettingsScreen, DiagnosticHub.diagnosticSummary) | — | Réimplémentation | Fait, PR 93 |
| JD-2 |Les anciennes pages journal, crashes, health et bug ouvrent la page unique sur la bonne partie ; messages qui y menaient renommés | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (SettingsScreen, DiagnosticHub.hubFocus, MainViewModel, Engines, EmuleScreen) | — | Réimplémentation | Fait, PR 93 |
| JD-3 |Page trouvée par ses quatre anciens noms et par journal, logs, plantage, crash, diagnostic, bug, santé, rapport (réglages et recherche universelle) | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticHub.diagnosticMatches, UniversalSearch) | — | Réimplémentation | Fait, PR 93 |
| JD-4 |Une page qui défile en quatre parties (Créer le fichier, Plantages, Santé, Journal en direct) avec raccourcis qui y font défiler | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticHubScreen) | — | Réimplémentation | Fait, PR 93 |
| JD-5 |Chaque partie se replie ou se déplie, état gardé à la rotation | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticHubScreen) | — | Réimplémentation | Fait, PR 93 |
| JD-6 |Une case par partie du fichier (14 parties, de la description au journal Android), chacune expliquée | Demande du mainteneur (14 déc. 2026) | — | — | — | — | core (DiagnosticFile.Part), app (DiagnosticComposer) | — | Réimplémentation | Fait, PR 93 |
| JD-7 |Raccourcis Tout, Rapport de bug, Plantages seulement, Rien | Demande du mainteneur (14 déc. 2026) | — | — | — | — | core (DiagnosticFile.Preset) | — | Réimplémentation | Fait, PR 93 |
| JD-8 |Rapports de plantage joints : tous (10 derniers) ou un seul choisi | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticComposer, DiagnosticExport) | — | Réimplémentation | Fait, PR 93 |
| JD-9 |Choix retenu d'une fois sur l'autre (diagnosticParts, diagnosticClean, diagnosticGzip) | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (Prefs, DiagnosticComposer) | — | Réimplémentation | Fait, PR 93 |
| JD-10 |Interrupteur « Nettoyer les données personnelles » (activé par défaut) : nettoyeur des rapports sur tout le fichier | Demande du mainteneur (14 déc. 2026) ; JR-51 | — | — | — | — | core (ReportScrubber), app (DiagnosticExport.filter) | — | Réimplémentation | Fait, PR 93 |
| JD-11 |Données de trackers privés retirées de tout fichier, nettoyé ou non : sites à compte, indexeurs, passkeys, tout domaine de tracker privé connu | Règle du mainteneur (10 déc. 2026) | — | — | — | — | core (PrivateMask, PrivateTrackers) | — | Réimplémentation | Fait, PR 93 |
| JD-12 |Compression .gz en option | Demande du mainteneur (14 déc. 2026) | — | — | — | — | core (DiagnosticFile.copy) | — | Réimplémentation | Fait, PR 93 |
| JD-13 |Fichier écrit hors du fil principal, en flux, un seul instantané pour l'aperçu et les sorties | Demande du mainteneur (14 déc. 2026) | — | — | — | — | core (DiagnosticFile.write), app (DiagnosticExport.prepare) | — | Réimplémentation | Fait, PR 93 |
| JD-14 |Aperçu : taille et début de chaque partie, lisible, décochable | JR-52 | — | — | — | — | core (DiagnosticFile.Written), app (DiagnosticComposer) | — | Réimplémentation | Fait, PR 93 |
| JD-15 |« Enregistrer dans Téléchargements » en un appui (MediaStore, sans autorisation ; sélecteur Android sous Android 9) | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticExport.saveToDownloads) | — | Réimplémentation | Fait, PR 93 |
| JD-16 |« Choisir où enregistrer » par le sélecteur visuel Android, jamais de chemin à taper | Règle du mainteneur (9 déc. 2026) | — | — | — | — | app (DiagnosticComposer, DiagnosticExport.saveTo) | — | Réimplémentation | Fait, PR 93 |
| JD-17 |Après l'enregistrement : nom et dossier, Ouvrir, Partager ce fichier | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticComposer, DiagnosticExport.open, shareUri) | — | Réimplémentation | Fait, PR 93 |
| JD-18 |Partager par le menu Android, compressé si demandé | JR-59 | — | — | — | — | app (DiagnosticExport.outgoing, share) | — | Réimplémentation | Fait, PR 93 |
| JD-19 |Envoyer (relais) et Ticket GitHub gardés : parties courtes seulement, toujours nettoyées | JR-55, JR-59 | — | — | — | — | app (DiagnosticExport.publicParts, BugReport) | — | Réimplémentation | Fait, PR 93 |
| JD-20 |Nom du fichier : le moment seulement (diagnostic-partage-AAAAMMJJ-HHMMSS.txt ou .txt.gz) | Règle du mainteneur (10 déc. 2026) | — | — | — | — | core (DiagnosticFile.fileName) | — | Réimplémentation | Fait, PR 93 |
| JD-21 |Chaque création et sortie notée dans le journal, sans contenu | JR-1 | — | — | — | — | app (DiagnosticExport) | — | Réimplémentation | Fait, PR 93 |
| JD-22 |Plantages : liste lue hors du fil principal, lire, partager, enregistrer, tout partager, tout effacer avec confirmation | Demande du mainteneur (14 déc. 2026) ; points chauds StrictMode du cahier PF | — | — | — | — | app (DiagnosticCrashes.crashItems, DiagnosticExport.crashText) | — | Réimplémentation | Fait, PR 93 |
| JD-23 |« Signaler ce plantage » règle la création sur Rapport de bug avec ce rapport | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (DiagnosticHub) | — | Réimplémentation | Fait, PR 93 |
| JD-24 |Santé de l'appli dans la page : anomalies expliquées, compteurs 48 h, durées, tout effacer, Signaler un bug | JR-45, JR-46 | — | — | — | — | app (Diagnostics.healthContent) | — | Réimplémentation | Fait, PR 93 |
| JD-25 |Journal en direct dans la page : journal détaillé, filtres, détail pour un temps, détail d'une ligne, effacer | JR-5, JR-53 | — | — | — | — | app (DiagnosticHub.journalItems) | — | Réimplémentation | Fait, PR 93 |
| JD-26 |Après un plantage, « Voir le rapport » ouvre la même création en plein écran, dernier plantage joint | JR-34 | — | — | — | — | app (Diagnostics.CrashOfferDialog, DiagnosticDialog) | — | Réimplémentation | Fait, PR 93 |
| JD-27 |Messages d'accueil après un plantage : nouveau nom de la page | Demande du mainteneur (14 déc. 2026) | — | — | — | — | app (MainViewModel) | — | Réimplémentation | Fait, PR 93 |
| JD-28 |Moteur du fichier sans Android dans core, avec ses tests | Règle du mainteneur (9 déc. 2026) | — | — | — | — | core (DiagnosticFile, DiagnosticFileTest) | — | Réimplémentation | Fait, PR 93 |
| JD-29 |Captures automatiques de la page en clair et en sombre | Règle du mainteneur (10 déc. 2026) | — | — | — | — | app (androidTest DiagnosticCapturesTest) | — | Réimplémentation | Fait, PR 93 |
| JD-30 |Documentation : ORIGINES, REGLAGES, FONCTIONS | Règle du mainteneur (10 déc. 2026) | — | — | — | — | docs | — | Réimplémentation | Fait, PR 93 |
