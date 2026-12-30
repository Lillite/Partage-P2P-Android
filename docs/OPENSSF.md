# OpenSSF : Scorecard et Best Practices

*English version: [OPENSSF.en.md](OPENSSF.en.md).*

Deux évaluations publiques de l'Open Source Security Foundation (OpenSSF) disent à un visiteur si le
dépôt suit les bonnes pratiques de sécurité. Exigence DOC-28 du cahier de documentation (lot 5).

## Scorecard (automatique)

Le robot `scorecard.yml` ([ROBOTS.md](ROBOTS.md)) note le dépôt à chaque fusion sur `main` et chaque
lundi : protection de `main`, relecture des PR, actions épinglées, droits des robots, signatures des
releases, Dependabot, fuzzing, analyse statique… Les résultats sont publiés (`publish_results: true`)
et affichés par le badge du [README](../README.md) ; le détail est sur
[scorecard.dev](https://scorecard.dev/viewer/?uri=github.com/Lillite/Partage-P2P-Android) et dans
Security › Code scanning. Rien à faire de plus.

## Best Practices (auto-évaluation, mainteneur)

Le badge [OpenSSF Best Practices](https://www.bestpractices.dev/) est une auto-évaluation : le
mainteneur se connecte avec son compte GitHub, ajoute le dépôt, et répond à chaque critère avec une
preuve. Le tableau ci-dessous prépare toutes les réponses du niveau « passing », critère par
critère (liste officielle :
[criteria.yml](https://github.com/coreinfrastructure/best-practices-badge/blob/main/criteria/criteria.yml)).
Une fois le projet créé, son numéro donne le badge à ajouter au README :
`[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/<numéro>/badge)](https://www.bestpractices.dev/projects/<numéro>)`.

« À confirmer par le mainteneur » : critères qui portent sur une personne (connaissances,
réponses aux rapports) ; personne d'autre ne peut y répondre. « Non atteint » : à corriger avant
de demander le badge, avec sa piste dans [PROBLEMES-OUVERTS.md](PROBLEMES-OUVERTS.md).

| Critère | Niveau | État | Preuve |
|---|---|---|---|
| `description_good` | obligatoire | atteint | [README.md](../README.md), première phrase |
| `interact` | obligatoire | atteint | README, partie « Participer » ; tickets, Discussions |
| `contribution` | obligatoire | atteint | [CONTRIBUER.md](CONTRIBUER.md), [.github/CONTRIBUTING.md](../.github/CONTRIBUTING.md) |
| `contribution_requirements` | recommandé | atteint | règles de [CONTRIBUER.md](CONTRIBUER.md) et [modèle de PR](../.github/pull_request_template.md) |
| `floss_license` | obligatoire | atteint | GPL-3.0-or-later ([LICENSE](../LICENSE)) |
| `floss_license_osi` | suggéré | atteint | GPL-3.0 est approuvée par l'OSI |
| `license_location` | obligatoire | atteint | `LICENSE` à la racine |
| `documentation_basics` | obligatoire | atteint | [DEMARRER.md](DEMARRER.md), [index de la documentation](README.md) |
| `documentation_interface` | obligatoire | atteint | [FONCTIONS.md](FONCTIONS.md), [REGLAGES.md](REGLAGES.md), [specs/](specs/README.md), [PROTOCOLES.md](PROTOCOLES.md) |
| `sites_https` | obligatoire | atteint | dépôt GitHub et site GitHub Pages en HTTPS |
| `discussion` | obligatoire | atteint | tickets GitHub (recherche, adresse par ticket) ; Discussions une fois activées |
| `english` | recommandé | atteint | documentation en anglais (`.en.md`), tickets en anglais acceptés |
| `maintained` | obligatoire | atteint | commits et releases réguliers |
| `repo_public` | obligatoire | atteint | dépôt public sur GitHub |
| `repo_track` | obligatoire | atteint | git |
| `repo_interim` | obligatoire | atteint | chaque PR et chaque commit de `main` sont publics |
| `repo_distributed` | suggéré | atteint | git |
| `version_unique` | obligatoire | atteint | étiquette unique par release (`v1.0.0-alpha1-build.NNNNN`, [versions/](versions/README.md)) |
| `version_semver` | suggéré | atteint | SemVer avec pré-version |
| `version_tags` | suggéré | atteint | étiquettes git `v*` |
| `release_notes` | obligatoire | atteint | notes complètes de chaque release, en français et en anglais ([versions/](versions/README.md)) |
| `release_notes_vulns` | obligatoire | sans objet à ce jour | aucune vulnérabilité publique (CVE) corrigée dans l'appli à ce jour ; une correction future sera citée dans les notes |
| `report_process` | obligatoire | atteint | [formulaires de ticket](../.github/ISSUE_TEMPLATE/) |
| `report_tracker` | recommandé | atteint | tickets GitHub |
| `report_responses` | obligatoire | à confirmer par le mainteneur | réponse à la majorité des rapports des 2 à 12 derniers mois |
| `enhancement_responses` | recommandé | à confirmer par le mainteneur | idées : ticket « Idée » et Discussions |
| `report_archive` | obligatoire | atteint | tickets et Discussions gardés et consultables |
| `vulnerability_report_process` | obligatoire | atteint | [SECURITY.md](../SECURITY.md) |
| `vulnerability_report_private` | obligatoire | atteint | signalement privé de GitHub (Security › Report a vulnerability) |
| `vulnerability_report_response` | obligatoire | à confirmer par le mainteneur | engagement de première réponse sous 14 jours au plus ([SECURITY.md](../SECURITY.md)) ; porte sur les délais réels |
| `build` | obligatoire | atteint | Gradle (`./gradlew :app:assembleDebug`), [ROBOTS.md](ROBOTS.md) |
| `build_common_tools` | suggéré | atteint | Gradle, CMake, b2 (Boost) |
| `build_floss_tools` | recommandé | atteint | outils libres uniquement ([PROJETS.md](PROJETS.md), section 5) |
| `test` | obligatoire | atteint | `./gradlew test`, tests Android, interopérabilité |
| `test_invocation` | recommandé | atteint | commande standard de Gradle |
| `test_most` | suggéré | atteint | couverture mesurée par Kover (`qualite.yml`, rapport par module dans le journal du robot) ; à chiffrer dans la réponse |
| `test_continuous_integration` | suggéré | atteint | GitHub Actions sur chaque PR et sur `main` après chaque fusion ([ROBOTS.md](ROBOTS.md)) |
| `test_policy` | obligatoire | atteint | règle 3 de [CONTRIBUER.md](CONTRIBUER.md) : un vrai test par comportement |
| `tests_are_added` | obligatoire | atteint | tableau « ligne / test / résultat » de chaque PR |
| `tests_documented_added` | suggéré | atteint | [modèle de PR](../.github/pull_request_template.md) |
| `warnings` | obligatoire | atteint | Android Lint, Detekt (règles ktlint), avertissements du compilateur Kotlin |
| `warnings_fixed` | obligatoire | atteint | Detekt bloque tout nouveau défaut ; les anciens sont dans une ligne de base gardée par choix du mainteneur |
| `warnings_strict` | suggéré | partiel | avertissements du compilateur non traités comme des erreurs |
| `know_secure_design` | obligatoire | à confirmer par le mainteneur | conception décrite dans [SECURITE.md](SECURITE.md) |
| `know_common_errors` | obligatoire | à confirmer par le mainteneur | CodeQL, fuzzing, relecture de sécurité de chaque PR extérieure |
| `crypto_published` | obligatoire | atteint | AES-GCM, PBKDF2, TLS, SHA-256 ; aucun algorithme maison |
| `crypto_call` | recommandé | atteint | coffre Android (Keystore), JCA, OpenSSL |
| `crypto_floss` | obligatoire | atteint | OpenSSL, bibliothèques Java et Android libres |
| `crypto_keylength` | obligatoire | atteint (exception de protocole) | AES-256, EC P-256 pour nos propres secrets ; la seule clé courte est celle de l'identification sécurisée d'eMule (RSA 384 bits, imposée par le protocole, `SecureIdent.kt`), qui se coupe (réglage `secureIdent`) |
| `crypto_working` | obligatoire | atteint (exception de protocole) | SHA-1, MD4, MD5 et RC4 seulement là où le protocole les impose (infohash BitTorrent v1, empreintes eD2k, chiffrement MSE de BitTorrent et obfuscation eD2k, signatures RSA-384/SHA-1 de l'identification eMule) ; jamais pour nos propres secrets ; alertes CodeQL expliquées dans [SECURITE.md](SECURITE.md) |
| `crypto_weaknesses` | recommandé | atteint (exception de protocole) | même remarque ; BitTorrent v2 (SHA-256) pris en charge ; l'obfuscation et le chiffrement MSE masquent le trafic sans prétendre le protéger |
| `crypto_pfs` | recommandé | atteint | TLS de la plateforme et d'OpenSSL (suites à échange de clés éphémère) |
| `crypto_password_storage` | obligatoire | atteint | mots de passe de l'interface web gardés seulement en empreinte PBKDF2-HMAC-SHA512 salée, 100 000 tours ([SECURITE.md](SECURITE.md)) |
| `crypto_random` | obligatoire | atteint | `SecureRandom` et clés du coffre Android |
| `delivery_mitm` | obligatoire | atteint | releases GitHub en HTTPS ; mise à jour intégrée qui vérifie la signature ([ADR 0011](adr/0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.md)) |
| `delivery_unsigned` | obligatoire | atteint | empreinte et attestation signée vérifiées, jamais une somme téléchargée en HTTP |
| `vulnerabilities_fixed_60_days` | obligatoire | atteint | Dependabot quotidien, alertes traitées ([ROBOTS.md](ROBOTS.md)) |
| `vulnerabilities_critical_fixed` | recommandé | atteint | correctifs de sécurité fusionnés sans délai de prudence |
| `no_leaked_credentials` | obligatoire | atteint | Gitleaks (`securite-ci.yml`) et analyse des secrets de GitHub (réglage du dépôt) ; aucun jeton dans l'APK |
| `static_analysis` | obligatoire | atteint | CodeQL, Detekt, Android Lint, MobSF, zizmor |
| `static_analysis_common_vulnerabilities` | suggéré | atteint | CodeQL (requêtes de sécurité), MobSF |
| `static_analysis_fixed` | obligatoire | atteint | alertes corrigées ou expliquées ([SECURITE.md](SECURITE.md)) |
| `static_analysis_often` | suggéré | atteint | à chaque PR et chaque semaine |
| `dynamic_analysis` | suggéré | atteint | fuzzing Jazzer (`fuzzing.yml`), singe sur émulateur |
| `dynamic_analysis_unsafe` | suggéré | partiel | le code natif (libtorrent, i2pd) est testé, sans AddressSanitizer en CI |
| `dynamic_analysis_enable_assertions` | suggéré | atteint | tests et fuzzing avec assertions actives |
| `dynamic_analysis_fixed` | obligatoire | atteint | plantages trouvés corrigés avec un test ; graines fautives du singe rejouées (`graines-singe.txt`) |

Le premier critère de la liste officielle (`description_good`) et les 66 autres du niveau « passing » sont tous dans ce tableau ; `verifier-communaute.py` vérifie qu'aucun ne manque.
