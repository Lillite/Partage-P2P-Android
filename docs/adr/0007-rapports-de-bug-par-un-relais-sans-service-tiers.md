# ADR 0007 : Rapports de bug par un relais sans service tiers

*English version: [0007-rapports-de-bug-par-un-relais-sans-service-tiers.en.md](0007-rapports-de-bug-par-un-relais-sans-service-tiers.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Le mainteneur veut recevoir les journaux de plantage de tous les utilisateurs, y compris sans compte GitHub, sans jeton dans l'APK et sans service de télémétrie tiers.

## Décision

Un relais Cloudflare Worker (`relais/`) reçoit un rapport nettoyé et ouvre un ticket « rapport-auto » ; le jeton GitHub reste côté relais. Limites anti-abus, dédoublonnage par signature de plantage, rien n'est conservé. Chaque envoi demande l'accord de l'utilisateur après un aperçu ; le nettoyage (`ReportScrubber`) retire clés, passkeys, mots de passe, adresses IP, noms de fichiers, empreintes, pseudos, identifiants d'amis et contenus de messages, vérifié par des tests de fuite. Ticket prérempli et partage privé restent possibles.

## Conséquences

- Aucun service de télémétrie tiers. Le rapport, déjà nettoyé, transite par Cloudflare (hébergeur du relais) puis devient un ticket GitHub public : ce qu'il contient est donc visible de tous, d'où le nettoyage et l'aperçu avant accord.
- Le relais demande un compte Cloudflare au mainteneur (variable de dépôt `PARTAGE_RELAIS_URL`, vide tant qu'il n'existe pas).

## Options écartées

- Sentry, Crashlytics, Bugsnag : données envoyées à un tiers.
- Jeton GitHub dans l'APK : extractible, donc utilisable par n'importe qui.
- Rapports automatiques sans accord.

## Références

`relais/README.md`, `core/…/ReportScrubber.kt`, `app/…/diag/`.
