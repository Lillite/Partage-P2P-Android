# ADR 0006 : Extension RAR en APK séparé sous licence UnRAR

*English version: [0006-extension-rar-en-apk-separe-sous-licence-unrar.en.md](0006-extension-rar-en-apk-separe-sous-licence-unrar.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Ouvrir les archives RAR chiffrées demande UnRAR (RARLAB), dont la licence interdit de s'en servir pour recréer un compresseur RAR et n'est pas compatible avec la GPL-3.0. junrar a le même problème de licence. libarchive (BSD) lit RAR4 et RAR5 sans chiffrement.

## Décision

Une extension séparée (`extension-rar`, APK distinct) contient UnRAR, téléchargé à la compilation depuis rarlab.com et vérifié par empreinte SHA-256. Notre code de l'extension et son contrat sont sous Apache-2.0, aucune ligne de l'appli n'y est copiée, aucune dépendance Gradle de `:app` vers elle. Elle est signée avec la clé de l'appli (permission de signature) ; l'appli crée chaque fichier (garde-fous sur les chemins), l'extension n'écrit que le contenu ; le mot de passe est effacé après usage et jamais journalisé.

## Conséquences

- L'appli reste entièrement sous GPL-3.0.
- L'extension n'est jamais publiée sur F-Droid ; elle s'installe depuis les releases GitHub, signature vérifiée.
- Un robot signale chaque nouvelle version d'UnRAR.

## Options écartées

- Lier UnRAR ou junrar à l'appli : incompatible avec la GPL-3.0.
- Renoncer aux RAR chiffrés.

## Références

`extension-rar/README.md`, `extension-rar/src/main/cpp/unrar-source.cmake`.
