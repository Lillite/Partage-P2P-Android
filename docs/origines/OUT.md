# Famille OUT de docs/ORIGINES.md

Cahier des outils du dépôt GitHub (numérotation OUT créée ici) (validé le 9 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| OUT-1 |Tests unitaires des moteurs (JUnit) | Tests unitaires des moteurs (JUnit) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-2 |Fuzzing Jazzer (envoi de données aléatoires) | Fuzzing Jazzer (envoi de données aléatoires) | — | — | Jazzer | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-3 |Tests sur émulateur Android 9 et 17 | Tests sur émulateur Android 9 et 17 | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-4 |Test « singe » (3 000 gestes au hasard) | Test « singe » (3 000 gestes au hasard) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-5 |Tests des écrans sans émulateur (Robolectric) | Tests des écrans sans émulateur (Robolectric) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-6 |Tests de captures d'écran (Roborazzi) | Tests de captures d'écran (Roborazzi) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-7 |Contrôles d'accessibilité automatiques | Contrôles d'accessibilité automatiques | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-8 |Test de mise à jour par-dessus | Test de mise à jour par-dessus | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-9 |Détecteur d'erreurs de fil (StrictMode) pendant les tests | Détecteur d'erreurs de fil (StrictMode) pendant les tests | — | — | StrictMode | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-10 |Tests de mutation (Pitest), une fois par mois | Tests de mutation (Pitest), une fois par mois | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-11 |Résumé des tests en échec dans la PR | Résumé des tests en échec dans la PR | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-12 |Android Lint | Android Lint | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-13 |Detekt avec les règles ktlint | Detekt avec les règles ktlint | — | — | Detekt | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-14 |Couverture des tests (Kover) | Couverture des tests (Kover) | — | — | Kover | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-15 |Règles d'architecture (Konsist) | Règles d'architecture (Konsist) | — | — | Konsist | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-16 |Détecteur de bugs Java (Error Prone + NullAway) | Détecteur de bugs Java (Error Prone + NullAway) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-17 |Analyse des dépendances inutiles (Dependency Analysis) | Analyse des dépendances inutiles (Dependency Analysis) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-18 |Rapports du compilateur Compose | Rapports du compilateur Compose | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-19 |Configuration commune des modules (build-logic) | Configuration commune des modules (build-logic) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-20 |Mesures Macrobenchmark | Mesures Macrobenchmark | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-21 |Profil de démarrage (Baseline Profile) | Profil de démarrage (Baseline Profile) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-22 |Taille de l'APK, partie par partie | Taille de l'APK, partie par partie | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-23 |Contrôle des pages mémoire de 16 Ko | Contrôle des pages mémoire de 16 Ko | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-24 |Liste figée des bibliothèques de l'APK (Dependency Guard) | Liste figée des bibliothèques de l'APK (Dependency Guard) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-25 |Cache de configuration Gradle | Cache de configuration Gradle | — | — | Gradle | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-26 |CodeQL (analyse de sécurité de GitHub) | CodeQL (analyse de sécurité de GitHub) | — | — | GitHub, CodeQL | — | .github/workflows, build-logic, scripts | Combine : GitHub + CodeQL | Réimplémentation | Fait (dans main) |
| OUT-27 |Revue des dépendances | Revue des dépendances | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-28 |Alertes Dependabot et analyse des secrets | Alertes Dependabot et analyse des secrets | — | — | Dependabot | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-29 |Note de sécurité OpenSSF Scorecard | Note de sécurité OpenSSF Scorecard | — | — | Scorecard | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-30 |Audit de l'APK (MobSF) | Audit de l'APK (MobSF) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-31 |Règles Android de Semgrep | Règles Android de Semgrep | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-32 |Liste des licences des bibliothèques | Liste des licences des bibliothèques | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-33 |Actions épinglées par empreinte | Actions épinglées par empreinte | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-34 |actionlint | actionlint | — | — | actionlint | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-35 |zizmor | zizmor | — | — | zizmor | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-36 |Gitleaks | Gitleaks | — | — | Gitleaks | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-37 |Attestation d'origine des APK et du SBOM | Attestation d'origine des APK et du SBOM | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-38 |Environnement protégé « publication » | Environnement protégé « publication » | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-39 |Protection des étiquettes de version (v*) | Protection des étiquettes de version (v*) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-40 |Versions publiées non modifiables (immutable releases) | Versions publiées non modifiables (immutable releases) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-41 |Veille des outils en image Docker | Veille des outils en image Docker | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-42 |Dependabot (bibliothèques, Gradle, robots) | Dependabot (bibliothèques, Gradle, robots) | — | — | Gradle, Dependabot | — | .github/workflows, build-logic, scripts | Combine : Gradle + Dependabot | Réimplémentation | Fait (dans main) |
| OUT-43 |Fusion automatique des mises à jour sûres | Fusion automatique des mises à jour sûres | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-44 |Veille du SDK Android | Veille du SDK Android | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-45 |Veille du moteur natif | Veille du moteur natif | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Fait (dans main) |
| OUT-46 |Formulaires de ticket (plantage, bug, idée) | Formulaires de ticket (plantage, bug, idée) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-47 |Étiquettes automatiques des PR | Étiquettes automatiques des PR | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-48 |Journal des changements automatique | Journal des changements automatique | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-49 |Modèle de PR et SECURITY.md | Modèle de PR et SECURITY.md | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-50 |Tableau de suivi des chantiers (GitHub Projects) | Tableau de suivi des chantiers (GitHub Projects) | — | — | GitHub | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-51 |Fichiers .editorconfig et .gitattributes | Fichiers .editorconfig et .gitattributes | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | En cours, PR 24 |
| OUT-52 |Consignes pour Claude (CLAUDE.md) | Consignes pour Claude (CLAUDE.md) | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-53 |Script de vérification rapide | Script de vérification rapide | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-54 |Badges dans le README | Badges dans le README | — | — | — | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Validé le 9 déc., prévu (lots A, B, C après la PR 24) |
| OUT-55 |Guide d'utilisation en ligne (GitHub Pages) | Guide d'utilisation en ligne (GitHub Pages) | — | — | GitHub | — | .github/workflows, build-logic, scripts | — | Réimplémentation | Proposé (plus tard) |
