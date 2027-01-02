# Origin of every feature: reader's guide

*Version française : [ORIGINES.md](ORIGINES.md).*

[ORIGINES.md](ORIGINES.md) states, for every feature of Partage P2P, where it comes from: which eMule mod or client, which BitTorrent client, which tool or service, which protocol, which engine and which library, and what was combined. It is the single source of truth for origins, and every pull request updates it (the `verifier-origines` check enforces this). It is kept in **one language only, French**: its rows (several hundred) change with almost every pull request, and a second copy would drift. This page lets an English-speaking reader use it.

> Is a mod, a client, a feature or an origin missing? Open a **"Fonction, mod ou client manquant"** issue (missing feature, mod or client): https://github.com/Lillite/Partage-P2P-Android/issues/new?template=4-origine-manquante.yml

The external projects (GitHub repositories and others), with their link, version and licence, are in [PROJETS.md](PROJETS.md) ([reader's guide](PROJETS.en.md)).

## How the document is built

- Sources are written, never someone's memory: the requirements documents and inventories approved by the maintainer (internal working documents, listed by family below), the pull request descriptions and the code in the repository.
- An origin that none of these sources gives is never made up: the feature is listed under "Origine non retrouvée ou non citée" (origin not found or not cited).
- "Vu chez" (seen in) or "inspiré de" (inspired by) does not mean "code copied". Unless the Licence column says otherwise, the feature is **reimplemented** in our code (GPL-3.0) from the documentation, the protocol or the observed behaviour.
- The automatic check `verifier-origines` verifies on every pull request that every identifier cited in the code (CF-, BU-, ED-, JR-, OPT-, P-…) appears in ORIGINES.md, and that every declared dependency appears in PROJETS.md.
- The app shows ORIGINES.md and PROJETS.md as they are, offline, under Settings › Application › « Origines, projets et licences »: they are copied at every build. A malformed table therefore also shows in the app; the `OriginsTest` test (module `core`) checks that every row is read and that the summary is right.

## Columns

| Column (French) | English | Content |
|---|---|---|
| ID | ID | Identifier of the feature in its requirements document |
| Fonction | Feature | What the feature does |
| Source citée | Cited source | The origin as written in the requirements document ("vu chez", "origine", mod in parentheses) |
| eMule | eMule | Mods or clients from the eMule world (official eMule, eMuleAI, aMule, ScarAngel, StulleMule…) |
| BitTorrent | BitTorrent | BitTorrent clients or engines (qBittorrent, BiglyBT, Transmission, Deluge, libtorrent…) |
| Outils | Tools | Other software or services (Sonarr, autobrr, Prowlarr, Inoreader, Sentry…) |
| Protocoles | Protocols | BEPs, opcodes, named network protocols |
| Code | Code | Module or library that implements the feature in our code |
| Mélange | Mix | When several sources are combined, which ones |
| Licence | Licence | Reimplementation, or code and data reused with their licence |
| Statut | Status | Done (with the PR), in progress, planned (with the batch), partial, postponed or rejected |

## Status vocabulary

| French | English |
|---|---|
| Fait, PR n | Done, in pull request n |
| Fait avant l'inventaire | Done before the inventory was written |
| En cours, PR n | In progress, pull request n open |
| Partiel | Partially done (the row says what is missing) |
| Prévu, lot n de … | Planned, batch n of the named requirements document |
| Reporté | Postponed (the row gives the condition) |
| Écarté | Rejected on purpose (the reason is given under "Fonctions écartées") |
| Non fait | Not done, said plainly |
| À faire (…), priorité basse | To do (the identifier in parentheses is the inventory row that will cover it), low priority |
| À afficher | Exists in the engine, still to be shown in the app |
| Validé le …, prévu (lots …) | Approved on the given date, planned in the named batches |
| Proposé (plus tard) | Proposed (later) |
| Mesuré, PR n : … | Measured in pull request n, with the outcome |
| Couvert par … | Covered by another feature or protocol |
| Compilé, à activer … | Compiled into the engine, still to be enabled |
| Caché … | Hidden (the row says when) |
| Dans le moteur ; à vérifier … | In the engine; still to be checked or shown |

Other recurring words: "réimplémentation" (reimplementation), "code repris" (code reused), "données reprises" (data reused), "inventaire" (inventory), "cahier" or "cahier des charges" (requirements document; not to be confused with the protocol specifications of [docs/specs](specs/README.en.md)).

## Families of identifiers

| Family | Source requirements document or inventory |
|---|---|
| AE | "Improving eMule further", AE-1, AE-6 and AE-9 |
| BD | Networks dashboard, BD-4, BD-5, BD-6, BD-7, BD-8, BD-10, BD-13, BD-20 and BD-21 |
| ED | Original eMule requirements document (eD2k + Kad), ED-01 to ED-78 and non-functional requirements |
| MOD | Inventory of eMule mods (MOD numbering created for ORIGINES.md, in inventory order) |
| SE | eMule / eD2k / Kad sources (servers, nodes.dat, filters) |
| P | Missing protocols (BitTorrent and eMule), P-1 to P-8 |
| BT | Original BitTorrent requirements document, BT-01 to BT-56 and non-functional BT-NF |
| BU | Inventory of the "ultimate" BitTorrent client, BU-1 to BU-174 |
| BEP | Protocols and BEPs listed in the BitTorrent inventory (BEP-n numbering created for ORIGINES.md) |
| OPT | Study of BitTorrent engines: measured optimisations OPT-1 to OPT-11 |
| T | Public trackers, batches T1 to T7 |
| RE | Search: sites, engines, media databases |
| SB | Sending to a seedbox |
| CF | Features to add, CF-1 to CF-90 |
| JR | Log and bug detection, JR-1 to JR-62 |
| FX | Feeds tab, FX-1 to FX-27 |
| BB | Configurable bottom bar and More button, BB-1 to BB-7 |
| CM | "Comparison with the best clients", CM-3 |
| CT | "Create a torrent from the Torrents tab", CT-1 to CT-23 |
| SV | Less safe eMule servers and the server table, SV-1 to SV-42 |
| JD | One tab for logs, crashes and reports, JD-1 to JD-47 |
| OA | App organisation (one place per page, network settings in their tab, health centre), OA-1 to OA-92 |
| SI | Project website, SI-1 to SI-65 |
| OUT | Tools of the GitHub repository |
| PR | Features shipped by a pull request without a numbered requirements document |
| VF | "View a user's files and the Partage P2P directory", VF-1 to VF-27 |
| VP | "VPN and general cut-off", VP-1 to VP-8 |
| IP | "I2P improvements: find more files", IP-1 to IP-9 |
| VT | "Download speed at its best", VT-M1 to VT-M5 |

The counts per family (done, in progress, planned, other) and the total are never written by hand: the `verifier-origines` check computes them from the Status column on every pull request and every merge, and shows them in the summary of its run ([latest runs on main](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/origines.yml?query=branch%3Amain)). Locally: `python3 .github/scripts/verifier-origines.py --resume`. A hand-written total caused a conflict between every pull request that added a feature.

Categories, the same as on the app's "Origines" page, which also counts from the rows: done = a status starting with Fait, Mesuré or Couvert; in progress = En cours, Partiel, Dans le moteur, Compilé, Caché or À afficher; planned = Prévu, À faire, Validé or Proposé; other = Écarté, Reporté, Non fait or Abandonné. A status starting with none of these words is refused by the check.

## Sections of ORIGINES.md

| French heading | English |
|---|---|
| Résumé | List of the families and their source (counts computed by the check) |
| Mods et clients eMule recensés | eMule mods and clients listed (base, last version, alive or dead, what sets each apart) |
| Moteurs BitTorrent étudiés | BitTorrent engines studied |
| ED, MOD, SE, … CT, OUT, PR, RX, JD | One table per family (RX: the « Tous les réseaux » page, every network with its state and a check; JD: the single page for logs, crashes and reports) |
| Fonctions écartées | Features rejected on purpose, with their reason |
| Origine non retrouvée ou non citée | Origin not found or not cited: features no written source attributes to a model. The ED and BT families often describe a basic protocol feature without naming a client: their origin is then the protocol itself, given in the Protocols column |
| Tenir ce document à jour | Keeping the document up to date |

## Keeping it up to date

Every pull request that adds or changes a feature adds or updates its row in the file of its family, `docs/origines/XX.md`, with its origin, and updates PROJETS.md if it adds an external project. This guide only changes when a column, a status word, a family or a section is added. See [docs/README.en.md](README.en.md).

A new identifier family only needs its own `## XX` section in ORIGINES.md (a title in capital letters only): the check reads the list of families from those titles, then looks for their `XX-n` identifiers in the code. A title in capital letters only is therefore always a family, and a `PR-n` or `T-n` written in the code must exist here (to mention a pull request, write “PR 130”, without a hyphen). Nothing has to be added to the script, which avoids a conflict between all the pull requests that create a family.

To take a number in an existing family, run `python3 .github/scripts/prochain-identifiant.py XX`: it gives the number after the largest one taken on main **and** in open pull requests (gaps are never reused), so that two pull requests never take the same one (a DG identifier was taken twice on 30 December 2026). The “Conflits des PR” robot also reports a number taken by two open pull requests.

The rows of each family are in a file of their own, `docs/origines/XX.md` (for instance `docs/origines/CF.md`): under each `## XX` title of ORIGINES.md, a single line points to it, and the whole document (the one the website, the app and the check read) is rebuilt from those files by `.github/scripts/origines_familles.py` (and `Origins.assemble` in the app). Two pull requests touching different families therefore no longer change the same file. To create a family `XX`: create `docs/origines/XX.md`, whose first line is `# Famille XX de docs/ORIGINES.md`, then a blank line, then the source sentence and the table (relative links written from `docs/origines/`, e.g. `../PROJETS.md`); then, in ORIGINES.md, add at its alphabetical place the `## XX` title, a blank line and the line `Lignes de cette famille : [origines/XX.md](origines/XX.md).`, and the family's row in the summary table. The check refuses a family out of alphabetical order, a feature row written directly in ORIGINES.md, a family file nothing points to, a heading inside a family file and a badly written relative link.
