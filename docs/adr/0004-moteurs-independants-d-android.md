# ADR 0004 : Moteurs indépendants d'Android

*English version: [0004-moteurs-independants-d-android.en.md](0004-moteurs-independants-d-android.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Une version pour ordinateur (Windows, macOS, Linux) est prévue à la fin des chantiers, en Compose Multiplatform. Si les moteurs dépendent d'Android, ils devront être réécrits.

## Décision

Le code des modules `core`, `search`, `net-ed2k`, `net-bittorrent` et `net-i2p` n'importe aucune API Android. `core`, `search` et `net-i2p` sont des modules JVM purs ; `net-ed2k` et `net-bittorrent` sont encore compilés comme bibliothèques Android (empaquetage, coroutines Android) mais sans aucun `import android.*` : leur passage en JVM pur fait partie du portage vers l'ordinateur. Tout ce qui est propre à Android (services, notifications, SAF, coffre de clés, widgets) reste dans `app`. En cas de conflit, le téléphone gagne : `app` peut tout faire sans restriction.

## Conséquences

- Les tests des moteurs tournent sur la JVM, sans émulateur, contre la bibliothèque native `linux-x86_64`.
- Les moteurs reçoivent du code Android ce dont ils ont besoin par des interfaces (dossiers, réseau disponible, coffre).
- Un contrôle d'architecture (module `architecture`, Konsist, prévu avec les robots de qualité) vérifiera la règle.

## Options écartées

- Moteurs dans `app` : plus simple au départ, mais réécriture complète pour la version ordinateur.
- Kotlin Multiplatform dès maintenant : coût immédiat sans bénéfice tant que seule la version Android existe.

## Références

`settings.gradle.kts`, [ARCHITECTURE.md](../ARCHITECTURE.md).
