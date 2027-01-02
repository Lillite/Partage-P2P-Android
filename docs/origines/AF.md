# Famille AF de docs/ORIGINES.md

Personnaliser l'affichage, AF-1 à AF-30 (accepté d'avance le 10 déc. 2026, retour d'un bêta-testeur).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| AF-1 |Page « Apparence et affichage » trouvée par les recherches | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/SettingsScreen.kt, ui/UniversalSearch.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-2 |Taille du texte 70 à 160 % sur celle d'Android | Réglages d'Android (taille de police), navigateurs mobiles | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-3 |Texte indépendant de la taille d'Android | Navigateurs mobiles (zoom du texte indépendant) | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-4 |Échelle de l'interface 70 à 130 % (densité) | Réglages d'Android (taille d'affichage) | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-5 |Garde-fou de largeur (320 dp au moins) | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-6 |Préréglages Standard, Compact, Très compact, Grand confort | Conception Partage P2P (retour d'un bêta-testeur) | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-7 |Taille des boutons (zone tactile et libellés) | Material 3 (zone tactile minimale) | — | — | Material 3 | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-8 |Hauteur des lignes des listes | Material 3 (densité des listes) | — | — | Material 3 | — | app (ui/DisplayTheme.kt rowPadding ; listes de SettingsScreen, EmuleSettingsScreen, TorrentsScreen, EmuleDownloads, TransfersScreen, SearchScreen) | — | Réimplémentation | Fait (PR 66) |
| AF-9 |Libellés de la barre du bas : toujours, onglet ouvert, jamais | Material 3 (barre de navigation) | — | — | Material 3 | — | app (Display.kt, ui/PageBar.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-10 |Masquer les descriptions des réglages | Conception Partage P2P (retour d'un bêta-testeur) | — | — | — | — | app (Display.kt ; SettingsScreen, EmuleSettingsScreen, AppearanceScreen) | — | Réimplémentation | Fait (PR 66) |
| AF-11 |Noir AMOLED en mode sombre | Applications Android à thème AMOLED | — | — | Material 3 | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-12 |Couleur d'accent (12 pastilles), prioritaire sur Material You | Material 3 (couleurs dynamiques) | — | — | Material 3, MaterialKolor | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-13 |Teinte libre | Material 3 (HCT) | — | — | Material 3, MaterialKolor | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-14 |Couleur tirée d'une image | Android 12 (couleurs du fond d'écran) | — | — | Material 3, MaterialKolor | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-15 |Style de palette (9 styles) | Material 3 (variantes de schéma) | — | — | Material 3, MaterialKolor | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-16 |Contraste comme le téléphone ou choisi | Android 14 (contraste) | — | — | Material 3, MaterialKolor | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-17 |Génération des couleurs Material 2021, 2025, 2026 | Material 3 (spécifications de couleurs) | — | — | Material 3, MaterialKolor | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-18 |Coins carrés, normaux, arrondis | Material 3 (formes) | — | — | Material 3 | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-19 |Police au choix | Material 3 (typographie) | — | — | Material 3 | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-20 |Texte plus gras | Android 12 (texte en gras) | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-21 |Aperçu en direct | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-22 |« Garder cet affichage ? » avec retour automatique en 15 s | Windows et Android (changement de résolution à confirmer) | — | — | — | — | app (Display.kt, MainViewModel.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-23 |Annuler les changements de la visite | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-24 |Réinitialiser l'affichage | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-25 |Raccourci de secours « Affichage par défaut » sur l'icône | Conception Partage P2P | — | — | — | — | app (Display.kt, Shortcuts.kt, BtShortcutActivity.kt, MainActivity.kt, PartageApp.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-26 |Accessibilité (TalkBack, zones tactiles) | Material 3 (accessibilité) | — | — | Material 3 | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-27 |Compatibilité des anciens réglages, bornes | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-28 |Défaut identique à l'affichage d'avant | Conception Partage P2P | — | — | — | — | app (Display.kt, ui/DisplayTheme.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait (PR 66) |
| AF-29 |Documentation (réglages, origines, projets, nouveautés) | Règles du projet | — | — | — | — | docs (ORIGINES.md, PROJETS.md, REGLAGES.md), assets/nouveautes.txt, .github/scripts/reglages.py | — | Réimplémentation | Fait (PR 66) |
| AF-30 |Captures clair et sombre | Règles du projet | — | — | — | — | app (androidTest) et CI | — | Réimplémentation | Fait (PR 66) |
| AF-31 |Pages web sombres : comme l'appli, toujours ou jamais ; thème sombre du site s'il en a un, sinon assombri par le moteur web | Demande du mainteneur, 30 déc. ; AndroidX WebKit (setAlgorithmicDarkeningAllowed) | — | — | AndroidX WebKit, Android WebView | — | app (WebPages.kt, ui/WebPageLook.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait |
| AF-32 |Zoom forcé : deux doigts sur toutes les pages, règle « viewport » réécrite quand le site l'interdit, rendue quand le réglage est éteint | Demande du mainteneur, 30 déc. ; W3C CSS Viewport | — | — | Android WebView | — | app (WebPages.kt, ui/WebPageLook.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait |
| AF-33 |Taille du texte des pages web (50 à 200 %), sans rien ajouter à la page | Android WebSettings (textZoom) | — | — | Android WebView | — | app (WebPages.kt, ui/WebPageLook.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait |
| AF-34 |Exception par site, depuis la page (« Affichage ») ou les réglages ; sites absents du diagnostic | Conception Partage P2P | — | — | — | — | app (WebPages.kt, ui/WebPageLook.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait |
| AF-35 |Page de contrôle anti-robot laissée intacte : reconnue par ses requêtes, aucun script ajouté | Conception Partage P2P | — | — | — | — | app (WebPages.kt, ui/WebPageLook.kt, ui/AppearanceScreen.kt) | — | Réimplémentation | Fait |
