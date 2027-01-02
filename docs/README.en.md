# Partage P2P documentation

*Version française : [README.md](README.md).*

Index of the repository's documentation. It is written first for advanced developers and peer-to-peer specialists; beginners also find an entry point here. Every document exists in French and in English (`.en.md`), except the three single-source references (ORIGINES, PROJETS, REGLAGES), which have an English reader's guide, and the two documents that are already bilingual or language-neutral (INTERDITS, serveurs-emule).

## Available

| Document | Content |
|---|---|
| [ORIGINES.md](ORIGINES.md) ([reader's guide](ORIGINES.en.md)) | Every feature of the app (one row per requirements-document identifier: ED, MOD, BT, BU, BEP, OPT, P, T, SE, RE, SB, CF, JR, FX, BB, CT, OUT, PR; counts and total computed by the `verifier-origines` check) with its origin: eMule client or mod, BitTorrent client, engine, library, protocol, what was combined, licence and status. Rejected features with their reason, origins not found. |
| [PROJETS.md](PROJETS.md) ([reader's guide](PROJETS.en.md)) | Every project used, vendored, compiled, tested against or studied: link, version or commit, licence, role. |
| [INTERDITS.md](INTERDITS.md) | Forbidden contributions (cheating, impersonation, harm to networks and communities) and the sanction: permanent block. French and English in one file. |
| [ARCHITECTURE.en.md](ARCHITECTURE.en.md) | Modules and their dependencies, processes, threads, data flows (search, download), persistence, native engines, security boundaries, where to add what. |
| [adr/](adr/README.en.md) | Architecture decision records (ADR): context, decision, consequences, rejected options. |
| [CORRECTIFS.en.md](CORRECTIFS.en.md) | Every libtorrent and i2pd patch: problem, fix, measurement or test that justifies it, upstreaming. |
| [PLAN.en.md](PLAN.en.md) ([French](PLAN.md)) | Map of the app: every page at its single place, with its route and old routes, generated from the page register. |
| [REGLAGES.md](REGLAGES.md) ([reader's guide](REGLAGES.en.md)) | Every setting (more than 400), its type, default value and effect, generated from the code; BitTorrent profiles. |
| [ROBOTS.en.md](ROBOTS.en.md) | Building and testing locally, interoperability counterparts, known pitfalls, every CI robot and what it checks. |
| [CONTRIBUER.en.md](CONTRIBUER.en.md) | Contributor guide: project rules, review and merge, conventions, recipes (source, setting, feature, network, dependency), first contributions. |
| [DEMARRER.en.md](DEMARRER.en.md) | Getting started: install, first launch, first search, first download, eMule, useful settings, common problems. |
| [SITE.en.md](SITE.en.md) | The project's public website: pages, sources, publishing, checks, privacy, maintainer settings. |
| [COMMUNAUTE.en.md](COMMUNAUTE.en.md) | Community rules: Discord, Discussions, issues and website comments; repository settings for the maintainer (Discussions, support). |
| [TRADUIRE.en.md](TRADUIRE.en.md) | Translating the app: where the texts are, rules, Weblate, pull request or issue, CI checks. |
| [OPENSSF.en.md](OPENSSF.en.md) | OpenSSF Scorecard and prepared answers, criterion by criterion, for the Best Practices badge. |
| [TABLEAUX.en.md](TABLEAUX.en.md) | Public dashboards updated by the CI: nightly interoperability with real clients, performance version by version, reproducible builds; README badges. |
| [REPRODUCTIBLE.en.md](REPRODUCTIBLE.en.md) | Reproducible builds: rebuild a published APK bit for bit and compare it, signature aside. |
| [DISCORD.en.md](DISCORD.en.md) | Discord server: the maintainer's step-by-step guide (channels, roles, AutoMod, invite, widget, robot webhooks). |
| [FONCTIONS.en.md](FONCTIONS.en.md) | Features by network and by screen, pointing to the identifiers of ORIGINES.md. |
| [PROTOCOLES.en.md](PROTOCOLES.en.md) | Protocols spoken (eD2k, Kad, BitTorrent and its BEPs, I2P, STUN…), engine and evidence for each. |
| [specs/](specs/README.en.md) | Public byte-by-byte specifications of the Partage P2P protocol extensions (examples checked in CI). |
| [SECURITE.en.md](SECURITE.en.md) | Security and privacy: private torrents and trackers, secrets, reports, network, updates, explained alerts. |
| [PROBLEMES-OUVERTS.en.md](PROBLEMES-OUVERTS.en.md) | Known hard problems, with leads. |
| [sources-publiques.en.md](sources-publiques.en.md) | Public search sites of every country: where they come from, which are on, the Monday probe, fake copies, politeness. |
| [serveurs-emule.md](serveurs-emule.md) | Census of public eD2k servers and Kad bootstrap sources (data tables with a short French introduction). |
| [../native/README.md](../native/README.md) | Native engines (libtorrent, Boost, OpenSSL, i2pd), build and in-house patches. |
| [../extension-rar/README.md](../extension-rar/README.md) | Separate RAR extension (UnRAR), licences. |
| [../relais/README.md](../relais/README.md) | Bug-report relay (Cloudflare Worker). |

## Community files (outside docs/)

- [README.md](../README.md) and [README.en.md](../README.en.md): project presentation.
- [Pull request template](../.github/pull_request_template.md) with the "contribution
  complies with INTERDITS.md" checkbox (checked at review), the "nothing removed" checkbox and a reminder of the update
  rules below.
- [Issue forms](../.github/ISSUE_TEMPLATE/) (eight, each with its confidentiality checkbox; blank
  issues disabled) and [discussion forms](../.github/DISCUSSION_TEMPLATE/).
- [CONTRIBUTING](../.github/CONTRIBUTING.md), [CODE_OF_CONDUCT](../.github/CODE_OF_CONDUCT.md),
  [SUPPORT](../.github/SUPPORT.md) (recognised by GitHub, they point to these documents),
  [SECURITY.md](../SECURITY.md), [FUNDING.yml](../.github/FUNDING.yml).
- Check: `.github/scripts/verifier-communaute.py` ("Origines et confidentialité de la doc" robot)
  checks these files, and that every robot of `.github/workflows/` is described in
  [ROBOTS.en.md](ROBOTS.en.md).

## Reporting something missing

A feature, an eMule mod, a BitTorrent client or a project missing from these documents is reported with the "Fonction, mod ou client manquant" (missing feature, mod or client) issue form. An origin that cannot be found is never made up: it is listed in the "Origine non retrouvée" section of ORIGINES.md.

## Update rules (for every pull request)

1. Every feature added or changed has its row in [ORIGINES.md](ORIGINES.md), written in the file of its family (`docs/origines/XX.md`), with its requirements-document identifier. Every identifier cited in the code must appear there.
2. Every dependency, GitHub Action, Docker image or native component added or upgraded is recorded in [PROJETS.md](PROJETS.md); every native patch in [CORRECTIFS.md](CORRECTIFS.md) ([English](CORRECTIFS.en.md)); every setting in [REGLAGES.md](REGLAGES.md) (regenerated); every major choice in an [ADR](adr/README.en.md); every protocol extension (`PP…` tag, private opcode, UDP packet) in [specs/](specs/README.en.md), with a hexadecimal example checked by `SpecExamplesTest`.
3. Every French document has its English version (`.en.md`), kept up to date with it, except the single-source references and bilingual documents listed above.
4. No information about private communities in the documentation: no name, domain, address, screenshot of an account, passkey or private result; examples use documentation IP addresses (192.0.2.x, 198.51.100.x, 203.0.113.x) and made-up nicknames and hashes.
5. A visible change of the app has its own what's-new file, `app/src/main/assets/nouveautes/fr/YYYY-MM-DD-subject.txt` (subject in lower case without accents: a-z, 0-9, -), and its English twin of the same name in `nouveautes/en/` (first line `## YYYY-MM-DD`, then `# title` and its `- …` lines). The app and the release notes read them after `nouveautes.txt` and `nouveautes-en.txt`, in name order: two PRs worked on at the same time never write at the same place, so never a conflict.

Automatic checks (workflow `.github/workflows/origines.yml`, on every pull request):

```sh
python3 .github/scripts/verifier-origines.py          # identifiers, dependencies, patches, ADRs, extensions, English versions and internal links
python3 .github/scripts/verifier-confidentialite.py   # nothing private in the documentation
python3 .github/scripts/reglages.py                   # REGLAGES.md up to date (--ecrire to regenerate it)
python3 .github/scripts/verifier-origines.py --liens  # links in PROJETS.md (weekly robot)
```

## Personal data (DP requirements document)

The repository is public: no personal data of a real person linked to the project is written in it (first name, last name, email address, city, a device described as theirs…), neither in files nor in pull request titles, descriptions and commits. We write "the maintainer"; tests and examples use made-up values (`utilisateur`, `Exemple`, `@example.org`).

The `.github/workflows/donnees-personnelles.yml` robot checks this on every pull request (files; the title, description, branch, commit messages and authors are checked by `.github/workflows/donnees-personnelles-textes.yml`, also whenever the title or description is edited), on every push to main, and every day on everything already published (PRs, issues, comments, reviews, release notes). The names and email addresses to protect come from the repository secret `PARTAGE_NOMS_PRIVES` (comma-separated words), never from the repository, not even hashed; its messages never quote what they found and mask it in the logs. A merge made on the website with a public email address is only reported as a warning: enable "Keep my email addresses private" in the GitHub settings of the account that merges. A PR's code is never checked out with the secret in a privileged context: for a PR from a fork (no secret), files are only checked after review and by the daily run on main.

```sh
PARTAGE_NOMS_PRIVES="Nom1, Nom2" python3 .github/scripts/verifier-donnees-personnelles.py --arbre .
```
