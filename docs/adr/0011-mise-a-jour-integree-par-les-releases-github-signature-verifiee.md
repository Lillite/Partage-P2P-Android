# ADR 0011 : Mise à jour intégrée par les releases GitHub, signature vérifiée

*English version: [0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.en.md](0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Hors des magasins d'applications, l'utilisateur doit pouvoir mettre l'appli à jour sans risque d'installer un APK trafiqué.

## Décision

L'appli lit les releases publiques du dépôt, télécharge l'APK de l'architecture du téléphone, vérifie qu'il est signé par la même clé que l'appli installée et son empreinte, puis l'installe par `PackageInstaller` (sans action de l'utilisateur sur Android 12 et plus quand l'appli est l'installatrice). Vérification automatique optionnelle, pré-versions au choix, notes de version affichées. Désactivable à la compilation pour F-Droid.

## Conséquences

- Une clé de signature fixe pour toutes les versions (`cle-signature.yml`).
- La clé n'est lue que par un job de signature à part ; sans empreinte publiée, l'installation demande l'accord explicite de l'utilisateur.
- Le contrôle porte sur la clé de signature, pas sur le certificat TLS de GitHub (pas d'épinglage, qui casserait les mises à jour au renouvellement des certificats).

## Options écartées

- Pas de mise à jour intégrée : l'utilisateur doit surveiller les releases lui-même.
- Magasin tiers seulement : délais de publication, et F-Droid compile lui-même avec sa clé.

## Références

`app/…/update/Updater.kt`, `.github/workflows/build.yml`.
