# ADR 0005 : Relever la version minimale d'Android plutôt que retirer une fonction

*English version: [0005-relever-la-version-minimale-d-android-plutot-que-retirer-une-fonction.en.md](0005-relever-la-version-minimale-d-android-plutot-que-retirer-une-fonction.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée ; mise en œuvre avec la PR 24

## Contexte

Les tests sur émulateur ont montré que libtorrent4j plante sur Android 8 et que certaines API Java utilisées (par exemple `URLDecoder.decode(String, Charset)`, absente avant l'API 33) ne sont pas partout.

## Décision

Règle : si la compatibilité avec un vieil Android oblige à retirer une fonction ou dégrade l'appli, on relève `minSdk` plutôt que de sacrifier quoi que ce soit. Application : `minSdk` passe de 26 (Android 8) à 28 (Android 9) avec la pull request des robots de qualité (PR 24, en cours de fusion au 10 déc. 2026). Les appels absents des versions encore prises en charge sont remplacés (correctif de `Links.kt`).

## Conséquences

- Une fois la PR 24 fusionnée, Android 8 et antérieurs ne sont plus pris en charge.
- AGP range le code dex non compressé à partir de ce `minSdk` : l'APK grossit (+51 Mo mesurés) mais l'installation est plus petite et plus rapide ; gardé.
- Une fois la PR 24 fusionnée, les tests sur émulateur couvriront l'API 28 et la plus récente.

## Options écartées

- Garder Android 8 en retirant ou en dégradant les fonctions concernées.

## Références

Fichiers de configuration Gradle (`minSdk`), [ROBOTS.md](../ROBOTS.md).
