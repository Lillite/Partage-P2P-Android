# Famille SI de docs/ORIGINES.md

Cahier « Site du projet », SI-1 à SI-65 (accepté d'avance le 16 déc. 2026). Lot 1 : le site ; lot 2 : captures et vidéo ; lot 3 : Discord.

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| SI-1 |Générateur du site `site.py` (Python standard), lancé après `tableaux.py site` | Cahier SI | — | — | — | — | site.py | — | Réimplémentation | Fait, PR 161 |
| SI-2 |Gabarit commun : en-tête, navigation complète, pied de page, lien d'évitement | Cahier SI | — | — | — | — | site.py (Site.page) | — | Réimplémentation | Fait, PR 161 |
| SI-3 |Pages en français à la racine et en anglais sous `en/`, `hreflang`, lien de langue | Cahier SI | — | — | — | — | site.py (Site.deux) | — | Réimplémentation | Fait, PR 161 |
| SI-4 |Clair et sombre automatiques, bouton de bascule mémorisé localement, sans cookie | Cahier SI | — | — | — | — | site/site.css, site/site.js | — | Réimplémentation | Fait, PR 161 |
| SI-5 |Politique de sécurité du contenu identique dans chaque page | Cahier SI | — | — | W3C CSP | — | site.py (CSP) | — | Réimplémentation | Fait, PR 161 |
| SI-6 |Aucun traceur, cookie, police ni image externe par défaut | Cahier SI | — | — | — | — | site.py (verifier) | — | Réimplémentation | Fait, PR 161 |
| SI-7 |Accessibilité : repères, titres, focus visible, textes alternatifs, contrastes AA, mouvement réduit | Cahier SI | — | — | WCAG 2.2 | — | site/site.css, site.py (verifier) | — | Réimplémentation | Fait, PR 161 |
| SI-8 |Titre, description, Open Graph, `sitemap.xml`, `robots.txt`, adresse canonique, icône SVG | Cahier SI | — | — | Open Graph, sitemaps.org | — | site.py (Site.page, Site.plan) | — | Réimplémentation | Fait, PR 161 |
| SI-9 |Page 404 bilingue | Cahier SI | — | — | GitHub Pages | — | site.py (Site.page_404) | — | Réimplémentation | Fait, PR 161 |
| SI-10 |Moins de 100 Ko par page de la vitrine | Cahier SI | — | — | — | — | site.py (verifier) | — | Réimplémentation | Fait, PR 161 |
| SI-11 |Accroche et sous-titre de l'accueil | Cahier SI | — | — | — | — | site/contenu.json | — | Réimplémentation | Fait, PR 161 |
| SI-12 |Bouton Télécharger vers l'APK recommandé, mention pré-version | Cahier SI | — | — | — | — | site.py (bouton_telecharger) | — | Réimplémentation | Fait, PR 161 |
| SI-13 |Chiffres vivants : fonctions, réglages, interopérabilité, reproductible, dernière version | Cahier SI | — | — | — | — | site.py (Site.chiffres) | — | Réimplémentation | Fait, PR 161 |
| SI-14 |Une carte par réseau | Cahier SI | — | — | — | — | site/contenu.json | — | Réimplémentation | Fait, PR 161 |
| SI-15 |Galerie des captures de l'appli, clair et sombre | Cahier SI | — | — | — | — | site.py (Site.galerie), vitrine.py | — | Réimplémentation | Fait, PR 200 |
| SI-16 |Vidéo de démonstration avec sous-titres FR et EN | Cahier SI | — | — | — | — | site.py (Site.video), vitrine.py | — | Réimplémentation | Fait, PR 200 |
| SI-17 |Bloc « Pourquoi lui faire confiance » avec liens vers les preuves | Cahier SI | — | — | — | — | site/contenu.json | — | Réimplémentation | Fait, PR 161 |
| SI-18 |Appel à contribuer | Cahier SI | — | — | — | — | site.py (Site.accueil) | — | Réimplémentation | Fait, PR 161 |
| SI-19 |Fichiers de la dernière version avec taille et empreinte SHA-256 | Cahier SI | — | — | API GitHub Releases (digest) | — | site.py (Site.telecharger) | — | Réimplémentation | Fait, PR 161 |
| SI-20 |Aide au choix de l'APK et configuration requise | Cahier SI | — | — | — | — | site.py (Site.telecharger) | — | Réimplémentation | Fait, PR 161 |
| SI-21 |Vérification pas à pas : SHA-256, certificat de signature, attestation GitHub, recompilation | Cahier SI | — | — | apksigner, gh attestation, AppVerifier | — | site.py (Site.telecharger) | — | Réimplémentation | Fait, PR 161 |
| SI-22 |Historique de toutes les versions | Cahier SI | — | — | — | — | site.py (Site.versions) | — | Réimplémentation | Fait, PR 161 |
| SI-23 |Flux Atom des versions, FR et EN | Cahier SI | — | — | RFC 4287 | — | site.py (Site.flux_atom) | — | Réimplémentation | Fait, PR 161 |
| SI-24 |Repli sur la page des releases si l'API ne répond pas | Cahier SI | — | — | — | — | site.py (bouton_telecharger) | — | Réimplémentation | Fait, PR 161 |
| SI-25 |Page Fonctions rendue depuis FONCTIONS.md | Cahier SI | — | — | — | — | site.py (Site.fonctions) | — | Réimplémentation | Fait, PR 161 |
| SI-26 |Filtre instantané des grands tableaux (origines), marche sans JavaScript | Cahier SI | — | — | — | — | site/site.js | — | Réimplémentation | Fait, PR 161 |
| SI-27 |PROJETS et REGLAGES rendus | Cahier SI | — | — | — | — | site.py (Site.documentation) | — | Réimplémentation | Fait, PR 161 |
| SI-28 |Page Preuves : tableaux, analyse de sécurité, score OpenSSF | Cahier SI | — | — | OpenSSF Scorecard | — | site.py (Site.preuves) | — | Réimplémentation | Fait, PR 161 |
| SI-29 |Tableaux existants gardés, avec la navigation commune et la CSP | Cahier SI | — | — | — | — | site.py (ajouter_navigation_tableaux) | — | Réimplémentation | Fait, PR 161 |
| SI-30 |Courbe d'interopérabilité nuit par nuit, avec son tableau | Cahier SI | — | — | — | — | tableaux.py (svg_reussite) | — | Réimplémentation | Fait, PR 161 |
| SI-31 |Toute la documentation de docs/ en HTML, liens réécrits, ancres compatibles GitHub | Cahier SI | — | — | GitHub Flavored Markdown | — | markdown_site.py, site.py | — | Réimplémentation | Fait, PR 161 |
| SI-32 |Index de la documentation par public | Cahier SI | — | — | — | — | site.py (documentation_index) | — | Réimplémentation | Fait, PR 161 |
| SI-33 |« Voir la source » et « Proposer une modification » sur chaque document | Cahier SI | — | — | — | — | site.py (Site.documentation) | — | Réimplémentation | Fait, PR 161 |
| SI-34 |Recherche locale dans toute la documentation | Cahier SI | — | — | — | — | site.py (indexer), site/site.js | — | Réimplémentation | Fait, PR 161 |
| SI-35 |Guide de démarrage DEMARRER.md et DEMARRER.en.md | Cahier SI | — | — | — | — | docs/DEMARRER.md | — | Réimplémentation | Fait, PR 161 |
| SI-36 |Illustrations du guide par les captures de la CI | Cahier SI | — | — | — | — | site.py (Site.illustrer_guide) | — | Réimplémentation | Fait, PR 200 |
| SI-37 |Page Communauté | Cahier SI | — | — | — | — | site.py (Site.communaute) | — | Réimplémentation | Fait, PR 161 |
| SI-38 |Commentaires Giscus chargés au clic, absents sans configuration | Cahier SI | — | — | Giscus | — | site.py (bloc_commentaires), site/site.js | — | Réimplémentation | Fait, PR 161 |
| SI-39 |Boutons vers chaque formulaire de ticket et le signalement privé | Cahier SI | — | — | GitHub issue forms | — | site.py (Site.communaute) | — | Réimplémentation | Fait, PR 161 |
| SI-40 |Invitation et widget Discord chargé au clic | Cahier SI | — | — | Discord | — | site.py (Site.communaute), site/site.js | — | Réimplémentation | Fait, PR 161 |
| SI-41 |Soutien lu dans FUNDING.yml | Cahier SI | — | — | GitHub Sponsors | — | site.py (Site.financement) | — | Réimplémentation | Fait, PR 161 |
| SI-42 |Page Vie privée | Cahier SI | — | — | — | — | site.py (Site.vie_privee) | — | Réimplémentation | Fait, PR 161 |
| SI-43 |Feuille de route en frise dessinée | Cahier SI | — | — | — | — | site.py (Site.feuille_de_route) | — | Réimplémentation | Fait, PR 161 |
| SI-44 |Travaux en cours : PR ouvertes hors Dependabot | Cahier SI | — | — | API GitHub | — | site.py (Site.feuille_de_route) | — | Réimplémentation | Fait, PR 161 |
| SI-45 |Comparatif sourcé et daté avec d'autres clients libres | Cahier SI | — | — | — | — | site/contenu.json | — | Réimplémentation | Fait, PR 161 |
| SI-46 |FAQ bilingue | Cahier SI | — | — | — | — | site/contenu.json | — | Réimplémentation | Fait, PR 161 |
| SI-47 |Page Nouveautés | Cahier SI | — | — | — | — | site.py (Site.versions) | — | Réimplémentation | Fait, PR 161 |
| SI-48 |Vérification des liens internes du site produit | Cahier SI | — | — | — | — | site.py (verifier) | — | Réimplémentation | Fait, PR 161 |
| SI-49 |Confidentialité et données personnelles vérifiées sur le site produit | Cahier SI | — | — | — | — | verifier-confidentialite.py --dossier | — | Réimplémentation | Fait, PR 161 |
| SI-50 |Aperçu du site sur chaque PR, avec captures clair et sombre | Cahier SI | — | — | Playwright | — | site.yml | — | Réimplémentation | Fait, PR 161 |
| SI-51 |Publication à chaque fusion qui touche le site et à chaque release | Cahier SI | — | — | — | — | publier-tableaux.yml | — | Réimplémentation | Fait, PR 161 |
| SI-52 |Échec d'un contrôle : rien n'est publié | Cahier SI | — | — | — | — | publier-tableaux.yml | — | Réimplémentation | Fait, PR 161 |
| SI-53 |Documentation SITE.md et SITE.en.md | Cahier SI | — | — | — | — | docs/SITE.md | — | Réimplémentation | Fait, PR 161 |
| SI-54 |Captures de la vitrine par un test sur émulateur | Cahier SI | — | — | — | — | VitrineTest.kt, vitrine.yml, vitrine.py | — | Réimplémentation | Fait, PR 200 |
| SI-55 |Vidéo enregistrée sur l'émulateur | Cahier SI | — | — | — | — | VitrineTest.kt (parcoursFilme), vitrine.py | — | Réimplémentation | Fait, PR 200 |
| SI-56 |Guide pas à pas du serveur Discord pour le mainteneur | Cahier SI | — | — | Discord | — | docs/DISCORD.md | — | Réimplémentation | Fait, PR 188 |
| SI-57 |Salons proposés | Cahier SI | — | — | Discord | — | docs/DISCORD.md | — | Réimplémentation | Fait, PR 188 |
| SI-58 |Rôles du serveur | Cahier SI | — | — | Discord | — | docs/DISCORD.md | — | Réimplémentation | Fait, PR 188 |
| SI-59 |Règles du serveur FR et EN | Cahier SI | — | — | — | — | docs/COMMUNAUTE.md, site.py (communaute) | — | Réimplémentation | Fait, PR 188 |
| SI-60 |AutoMod : liens magnet et ed2k, passkeys, invitations, noms de trackers privés | Cahier SI | — | — | Discord AutoMod | — | discord.py (automod, interdit_par_automod) | — | Réimplémentation | Fait, PR 188 |
| SI-61 |Robot de notifications GitHub vers Discord | Cahier SI | — | — | Discord webhooks | — | discord.py, discord.yml | — | Réimplémentation | Fait, PR 188 |
| SI-62 |Messages du robot sans mention, contrôlés avant l'envoi | Cahier SI | — | — | Discord webhooks | — | discord.py (charge, ligne, refus_de) | — | Réimplémentation | Fait, PR 188 |
| SI-63 |Sans secrets, le robot ne fait rien et le dit | Cahier SI | — | — | — | — | discord.py (publier) | — | Réimplémentation | Fait, PR 188 |
| SI-64 |Lien Communauté dans l'appli | Cahier SI | — | — | — | — | ui/Communaute.kt, SettingsScreen.kt | — | Réimplémentation | Fait, PR 188 |
| SI-65 |Invitation et widget sur le site dès que les variables sont réglées | Cahier SI | — | — | Discord | — | site.py (Site.communaute) | — | Réimplémentation | Fait, PR 161 |
