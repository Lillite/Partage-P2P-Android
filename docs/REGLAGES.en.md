# Settings of Partage P2P: reader's guide

*Version française : [REGLAGES.md](REGLAGES.md).*

[REGLAGES.md](REGLAGES.md) lists every setting of the app (more than 400): its type, its default value as written in the code, and what it does. It is **generated from the code** by `.github/scripts/reglages.py`, and the check fails on every pull request when it no longer matches the code. Since it is generated, it exists in one language: setting names, types and defaults are code identifiers and read the same in any language; the descriptions are the app's own help text (French today; the app's translation is planned) or, when the app shows no help, the comment from the code (in English). This page explains how to read it. To regenerate it: `python3 .github/scripts/reglages.py --ecrire`.

## How settings are stored

- The settings of the Settings screens form a single `UserSettings` object (Kotlin, `@Serializable`), saved as JSON in the app's private preferences (`Prefs.kt`, key `v1`). A key unknown to this version, written by a newer one, is kept as it is (`keepUnknownKeys`): going back to an older version loses nothing.
- A few states specific to one feature are kept separately, in other private preferences, and are not settings in the sense of this document: scheduled starts, messaging state, mobile data quota. API keys, passkeys and credentials for sites, media databases, RSS feeds, seedbox and VirusTotal are sealed by the Android keystore; the web interface and proxy passwords and the key of a Torznab indexer added by hand are for now in `UserSettings`, in plain text inside the app's private preferences (listed in [PROBLEMES-OUVERTS.en.md](PROBLEMES-OUVERTS.en.md)).
- **Defaults at the useful maximum** (maintainer's rule, 9 Dec. 2026, [ADR 0009](adr/0009-valeurs-par-defaut-au-maximum-utile.en.md)): sources, peers, connections, searches and rates are set as high as is safe for the phone; only the real safeguards remain (memory, number of sockets, bans by servers and trackers).
- **Migrations**: `migrate()` applies the new values once to settings saved before 9 Dec. 2026 (`EmuleSettings.unlimited()`, `withSources()`, `UserSettings.maxed()`), without touching a value the user had changed.
- **BitTorrent**: `bt` is `null` until the first launch, which picks a profile from the phone's memory (`BtProfile.recommended`: « Vitesse maximale » from 7 GB, otherwise « Équilibré »). Each profile starts from the defaults and changes some of them (profiles table). The app's expert editor can also set any libtorrent setting by name (`rawOverrides`).

## Columns

| French | English |
|---|---|
| Réglage | Setting (field name in the code) |
| Type | Kotlin type |
| Défaut | Default value as written in the code |
| Description (commentaire du code) | The app's help text, or the code comment (in English) when the app shows none; « — »: no comment, the name is enough |

Each section starts with « Où » (where): the place in the app where the setting is changed, then the source file.

## Sections

| French heading | English | Where in the app |
|---|---|---|
| Réglages généraux (`UserSettings`) | General settings | Settings (main screen) and its sub-pages |
| eMule (eD2k et Kad) (`EmuleSettings`) | eMule (eD2k and Kad) | Settings › eMule |
| BitTorrent (moteur libtorrent) (`BtSettings`) | BitTorrent (libtorrent engine) | Settings › BitTorrent |
| Fichiers terminés (`FilesSettings`) | Finished files | Settings › Files |
| Préréglages d'ajout de liens ed2k (`AddPreset`) | Presets for adding ed2k links | Settings › eMule › Add presets |
| Règles de nettoyage des noms (`NameRule`) | Name cleaning rules | Settings › Files › Names |
| Indexeurs Torznab ou flux de recherche ajoutés (`Indexer`) | Torznab indexers or added search feeds | Settings › Search › Indexers |
| Réglages imbriqués : `SavedFilter`, `RateSchedule` | Nested settings | Fields of the settings above |
| Profils BitTorrent (`BtSettings.preset`) | BitTorrent profiles | First launch, Settings › BitTorrent |

## BitTorrent profiles

| Code | French name | English |
|---|---|---|
| `MAX_SPEED` | Vitesse maximale | Maximum speed (default with 7 GB of memory or more) |
| `BALANCED` | Équilibré | Balanced (default otherwise) |
| `BATTERY` | Économie de batterie | Battery saving |
| `MOBILE_DATA` | Données mobiles | Mobile data: same as maximum speed except the number of connections. Behind an operator's shared address (CGNAT), each peer takes one of the few hundred ports the operator gives the phone, shared with eMule and other apps |
| `POOR_LINK` | Connexion instable | Unstable connection |

In the profiles table, « — » means the profile keeps the default value.

## Keeping it up to date

Every pull request that adds or changes a setting runs `python3 .github/scripts/reglages.py --ecrire` and commits the regenerated REGLAGES.md; in CI, the regenerated file is also attached to the failing run (artifact `REGLAGES-regenere`). This guide only changes when a section, a column or a profile is added.
