# Architecture decision records (ADR)

*Version française : [README.md](README.md).*

Every major technical choice already made, in ADR format: context, decision, consequences, rejected options. A new decision takes the next number; a superseded decision keeps its file with the status « superseded by ADR n ». The `verifier-origines.py` check enforces the four sections (`## Contexte`, `## Décision`, `## Conséquences`, `## Options écartées` in French; `## Context`, `## Decision`, `## Consequences`, `## Rejected options` in English) and requires an English version (`.en.md`) next to each French record.

| ADR | Decision |
|---|---|
| [0001](0001-une-seule-application-multi-reseaux-modulaire.en.md) | A single modular multi-network application |
| [0002](0002-compiler-libtorrent-et-ses-liaisons-java-dans-le-depot.en.md) | Build libtorrent and its Java bindings in the repository |
| [0003](0003-partir-de-jed2k-pour-le-moteur-ed2k-et-kad.en.md) | Start from jed2k for the eD2k and Kad engine |
| [0004](0004-moteurs-independants-d-android.en.md) | Engines independent of Android |
| [0005](0005-relever-la-version-minimale-d-android-plutot-que-retirer-une-fonction.en.md) | Raise the minimum Android version rather than remove a feature |
| [0006](0006-extension-rar-en-apk-separe-sous-licence-unrar.en.md) | RAR extension as a separate APK under the UnRAR licence |
| [0007](0007-rapports-de-bug-par-un-relais-sans-service-tiers.en.md) | Bug reports through a relay, without a third-party service |
| [0008](0008-trackers-prives-recherche-seule-et-protections-automatiques.en.md) | Private trackers: search only, with automatic protections |
| [0009](0009-valeurs-par-defaut-au-maximum-utile.en.md) | Defaults at the useful maximum |
| [0010](0010-annuaire-et-messagerie-entre-utilisateurs-par-kad-sans-serveur.en.md) | User directory and messaging over Kad, without a server |
| [0011](0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.en.md) | Built-in updates from GitHub releases, signature checked |
