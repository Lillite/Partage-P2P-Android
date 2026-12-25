# Famille EM de docs/ORIGINES.md

Cahier « eMule prêt à l'emploi », EM-1 à EM-36 (accepté d'avance le 10 déc. 2026, retour d'un bêta-testeur).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| EM-1 |Profil eMule « Automatique », choisi par défaut | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | EmuleAuto.kt, EmuleAutoProfile.kt, Prefs.kt | — | Réimplémentation | Fait, lot 1 |
| EM-2 |Règle du choix automatique : tout au maximum, eMule (Équilibré) seulement sur un petit téléphone | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | EmuleAuto.kt | — | Réimplémentation | Fait, lot 1 |
| EM-3 |Choix manuel respecté : profil choisi ou réglage changé à la main arrête l'automatique | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | EmuleAuto.kt, MainViewModel.kt | — | Réimplémentation | Fait, lot 1 |
| EM-4 |Installations existantes : automatique seulement si les réglages d'usine sont intacts | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | EmuleAuto.kt | — | Réimplémentation | Fait, lot 1 |
| EM-5 |Raison du profil choisi, en une phrase | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | EmuleAuto.kt, ui/EmuleSettingsScreen.kt | — | Réimplémentation | Fait, lot 1 |
| EM-6 |Listes intégrées (server.met, nodes.dat) chargées au premier démarrage hors ligne | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k (test BundledListsTest) | — | Réimplémentation | Fait, lot 1 |
| EM-7 |Meilleur serveur d'abord (fait par le cahier CX, lot 2) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k (fil CX) | — | Réimplémentation | Fait par le cahier CX (CX-14, PR 73) |
| EM-8 |Ports : port aléatoire, ouverture UPnP / NAT-PMP / PCP, attente avant le 1er login (cahier CX) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k (fil CX) | — | Réimplémentation | Fait par le cahier CX (CX-7 à CX-10, CX-28, PR 55) |
| EM-9 |Rien de bloqué par défaut (contrôle des valeurs d'usine) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (test EmuleAutoTest) | — | Réimplémentation | Fait, lot 1 |
| EM-10 |Bilan de santé d'eMule (moteur, Kotlin pur) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k (EmuleHealth.kt) | — | Réimplémentation | Fait, lot 2 |
| EM-11 |Points vérifiés : réseau, moteur, liste, serveur, ID, Kad, ports, test, filtre IP, dossier, envoi, heure | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k (EmuleHealth.kt) | — | Réimplémentation | Fait, lot 2 |
| EM-12 |Phrase de synthèse de l'état d'eMule | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k (EmuleHealth.kt) | — | Réimplémentation | Fait, lot 2 |
| EM-13 |Explications sans jargon (ID, Kad, port, CGNAT) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k, app | — | Réimplémentation | Fait, lot 2 |
| EM-14 |Corrections en un appui depuis l'écran État d'eMule | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 2 puis EM-14 (boutons « Reconnecter » et « Réessayer l'ouverture du port », état des ports du moteur, après la PR 73) |
| EM-15 |Accès à l'écran État d'eMule (bandeau, Réglages, assistant) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 2 |
| EM-16 |Copier le diagnostic eMule, IP et pseudo masqués | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 2 |
| EM-17 |Bandeau de l'onglet eMule plus clair | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (ui/EmuleScreen.kt) | — | Réimplémentation | Fait, lot 2 |
| EM-18 |Réparation automatique douce (serveurs, Kad) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | net-ed2k | — | Réimplémentation | Fait, lot 2 |
| EM-20 |Étape eMule de l'assistant de premier lancement | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (ui/Onboarding.kt, ui/EmuleOnboarding.kt) | — | Réimplémentation | Fait, lot 3 |
| EM-21 |Connexion eMule montrée en direct dans l'assistant | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (ui/Onboarding.kt, ui/EmuleOnboarding.kt) | — | Réimplémentation | Fait, lot 3 |
| EM-22 |Interrupteur eMule en données mobiles dans l'assistant | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (ui/Onboarding.kt, ui/EmuleOnboarding.kt) | — | Réimplémentation | Fait, lot 3 |
| EM-23 |Revoir l'assistant eMule depuis Réglages › eMule | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (ui/EmuleOnboarding.kt) | — | Réimplémentation | Fait, lot 3 |
| EM-24 |Premiers pas dans l'onglet eMule vide | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 3 |
| EM-25 |Bulle du premier téléchargement eMule | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 3 |
| EM-30 |Bouton « Réglages recommandés » qui garde tout ce qui est personnel | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 4 |
| EM-31 |Liste de ce qui va changer avant d'appliquer | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 4 |
| EM-32 |Annuler les réglages recommandés pendant 30 s | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 4 |
| EM-33 |Catalogue des réglages eMule (libellé, aide, valeur conseillée) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app (EmuleSettingsCatalog.kt) | — | Réimplémentation | Fait, lot 4 |
| EM-34 |Aide longue de chaque réglage en un appui | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 4 |
| EM-35 |Écarts aux valeurs conseillées visibles en mode expert | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | app | — | Réimplémentation | Fait, lot 4 |
| EM-36 |Documentation générée des réglages eMule (reglages.py) | Retour de bêta-testeur, Conception Partage P2P | Profils eMule (ED-78) | — | — | — | scripts | — | Réimplémentation | Fait, lot 4 |
