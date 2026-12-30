# Famille AL de docs/ORIGINES.md

Cahier « Premier lancement et accessibilité », défauts AL-1 à AL-11 (demande du mainteneur, 30 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| AL-1 |Réseaux démarrés dès la fin de l'assistant (« Passer » ou « Commencer »), sauf quand il est seulement revu | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (MainViewModel.kt finishOnboarding) | — | Réimplémentation | Fait (PremierLancementTest.passerDemarreLesReseaux, revoirLAssistantNeRelanceRien) |
| AL-2 |Autorisations d'Android demandées après l'assistant, jamais par-dessus l'écran de bienvenue | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (LaunchPermissions.kt, Engines.kt onLocalNetworkGranted) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al2) |
| AL-3 |Autorisation refusée pour de bon : le bouton ouvre les réglages d'Android, avec une phrase | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/PermissionAsker.kt) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al3) |
| AL-4 |Vrais dossiers BitTorrent et eMule montrés dans l'assistant et dans DEMARRER | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/Onboarding.kt FolderStep), docs/DEMARRER.md | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al4) |
| AL-5 |Chaque interrupteur, case et bouton de choix lu avec son nom et son état | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/Accessibility.kt et les écrans) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al5) |
| AL-6 |Lecteur vidéo : commandes gardées à l'écran avec une lecture d'écran, et rappelées par TalkBack ou le clavier | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (player/PlayerScreen.kt) | — | Réimplémentation | Fait (LecteurTest.lesCommandesCacheesSeRappellentSansToucherLImage) |
| AL-7 |Centre de santé : couleurs des mots lisibles en clair et en sombre (contraste d'au moins 4,5) | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/HealthCenterScreen.kt healthColor) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al7) |
| AL-8 |Assistant : titres, place de l'étape et nom de chaque autorisation dits par la lecture d'écran | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/Onboarding.kt) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al8, PremierLancementTest.chaqueEtapeSOuvreJusquAuBout) |
| AL-9 |Planificateur de la semaine : plage réglée par jours et heures, et semaine écrite en mots, sous la grille | Demande du mainteneur (30 déc. 2026) | — | — | — | — | net-bittorrent (BtAutomation.kt WeekGrid), app (ui/BtAutomationScreen.kt GridRange) | — | Réimplémentation | Fait (AutomationTest.gridRangesAndRuns) |
| AL-10 |Couleurs des catégories eMule nommées, avec celle qui est choisie | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/EmuleDownloads.kt) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al10) |
| AL-11 |Statistiques eMule, sources d'un fichier et cartes des pièces résumées en une phrase | Demande du mainteneur (30 déc. 2026) | — | — | — | — | app (ui/EmuleScreen.kt, ui/EmuleDownloads.kt, ui/TorrentDetailScreen.kt) | — | Réimplémentation | Fait (PremierLancementEtAccesTest.al11) |
