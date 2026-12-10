# Décisions d'architecture (ADR)

*English version: [README.en.md](README.en.md).*

Chaque grand choix technique déjà fait, au format ADR : contexte, décision, conséquences, options écartées. Une nouvelle décision prend le numéro suivant ; une décision remplacée garde son fichier avec le statut « remplacée par ADR n ». Le contrôle `verifier-origines.py` vérifie les quatre rubriques (`## Context`, `## Decision`, `## Consequences`, `## Rejected options` dans la version anglaise `.en.md`, exigée à côté de chaque décision).

| ADR | Décision |
|---|---|
| [0001](0001-une-seule-application-multi-reseaux-modulaire.md) | Une seule application multi-réseaux modulaire |
| [0002](0002-compiler-libtorrent-et-ses-liaisons-java-dans-le-depot.md) | Compiler libtorrent et ses liaisons Java dans le dépôt |
| [0003](0003-partir-de-jed2k-pour-le-moteur-ed2k-et-kad.md) | Partir de jed2k pour le moteur eD2k et Kad |
| [0004](0004-moteurs-independants-d-android.md) | Moteurs indépendants d'Android |
| [0005](0005-relever-la-version-minimale-d-android-plutot-que-retirer-une-fonction.md) | Relever la version minimale d'Android plutôt que retirer une fonction |
| [0006](0006-extension-rar-en-apk-separe-sous-licence-unrar.md) | Extension RAR en APK séparé sous licence UnRAR |
| [0007](0007-rapports-de-bug-par-un-relais-sans-service-tiers.md) | Rapports de bug par un relais sans service tiers |
| [0008](0008-trackers-prives-recherche-seule-et-protections-automatiques.md) | Trackers privés : recherche seule et protections automatiques |
| [0009](0009-valeurs-par-defaut-au-maximum-utile.md) | Valeurs par défaut au maximum utile |
| [0010](0010-annuaire-et-messagerie-entre-utilisateurs-par-kad-sans-serveur.md) | Annuaire et messagerie entre utilisateurs par Kad, sans serveur |
| [0011](0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.md) | Mise à jour intégrée par les releases GitHub, signature vérifiée |
