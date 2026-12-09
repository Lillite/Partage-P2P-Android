# Relais des rapports de bug

Petit programme Cloudflare Worker (gratuit) qui reçoit les rapports envoyés depuis l'appli par le bouton « Signaler un bug » et en fait des tickets GitHub étiquetés `rapport-auto`.

- Le rapport est nettoyé sur le téléphone (`core/ReportScrubber.kt`, vérifié par `ReportScrubberTest`), puis une seconde fois ici (`nettoyer`).
- Un même bug (même signature) ajoute un commentaire au ticket existant au lieu d'en créer un nouveau.
- Limites : 1 rapport par minute et par adresse, 20 par minute en tout, 1 Mo au plus, schéma vérifié, liste de blocage (`BLOCAGE`, empreintes SHA-256 des adresses).
- Rien n'est gardé : ni stockage, ni journal d'exécution (`observability` coupé). L'adresse de l'expéditeur ne sert qu'aux limites.
- Le jeton GitHub reste dans Cloudflare : il n'est jamais dans l'APK.

## Mise en place (une seule fois)

1. Créer un compte gratuit sur https://dash.cloudflare.com/sign-up.
2. Créer un jeton Cloudflare avec le modèle « Edit Cloudflare Workers » : https://dash.cloudflare.com/profile/api-tokens. Noter aussi l'identifiant du compte (Account ID), visible sur la page Workers & Pages.
3. Créer un jeton GitHub « fine-grained » limité au dépôt Partage-P2P-Android, avec la seule permission « Issues : Read and write » : https://github.com/settings/personal-access-tokens/new.
4. Dans le dépôt, Settings > Environments, créer l'environnement `relais`, puis y ajouter trois secrets : `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`, `RELAIS_JETON_GITHUB`.
5. Lancer le workflow « Relais des rapports » (Actions > Relais des rapports > Run workflow). Il affiche l'adresse du relais (`https://partage-rapports.<sous-domaine>.workers.dev`).
6. Dans Settings > Secrets and variables > Actions > Variables, créer la variable `PARTAGE_RELAIS_URL` avec cette adresse. Les APK suivants proposent alors « Envoyer ».

Tests : `node --test relais/test.mjs`.
