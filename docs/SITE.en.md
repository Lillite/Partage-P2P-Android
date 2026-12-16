# Project website

*Version française : [SITE.md](SITE.md).*

The public site <https://lillite.github.io/Partage-P2P-Android/> is produced entirely by the repository's robots: nothing is written there by hand. It keeps the public dashboards ([TABLEAUX.en.md](TABLEAUX.en.md)) and adds the project's showcase, in French at the root and in English under `en/`. Requirements: SI specification, lines SI-1 to SI-65 of [ORIGINES.md](ORIGINES.md#si).

## Pages

| Page | Content | Source |
|---|---|---|
| Home | tagline, Download button, live figures, networks, trust, call to contribute | `site/contenu.json`, releases, ORIGINES, REGLAGES, `tableaux` branch |
| Download | latest version's files, sizes, SHA-256, step-by-step verification (checksum, signature, attestation, rebuild) | GitHub Releases API, [REPRODUCTIBLE.en.md](REPRODUCTIBLE.en.md) |
| Versions, What is new, Atom feed | every version; notes of the latest three; `versions.xml` and `en/versions.xml` | GitHub Releases API |
| Features | [FONCTIONS.en.md](FONCTIONS.en.md), links to ORIGINES, PROJETS, REGLAGES | docs/ |
| Evidence | interoperability, performance, reproducible builds, security, OpenSSF | `tableaux` branch |
| Documentation | index by audience, local search, every `docs/` document as HTML | docs/ |
| Community | Discussions, Discord, contributing, support, buttons to every issue form | `.github/ISSUE_TEMPLATE/`, `.github/FUNDING.yml`, variables |
| Roadmap | timeline of the work, open PRs from the repository's own branches (no Dependabot, no forks) | `site/contenu.json`, GitHub API |
| Comparison, FAQ, Privacy | verifiable, sourced criteria; frequent questions; what the site does not collect | `site/contenu.json` |

The getting-started guide is [DEMARRER.en.md](DEMARRER.en.md).

## Files

- `.github/scripts/site.py`: the generator (standard Python), run after `tableaux.py site`.
- `.github/scripts/markdown_site.py`: the Markdown to HTML converter for the documentation (same anchors as GitHub, HTML escaped except a few safe tags).
- `site/`: texts (`contenu.json`), stylesheet, script, icon, preview image.
- `.github/workflows/publier-tableaux.yml`: the only robot that publishes to GitHub Pages.
- `.github/workflows/site.yml`: preview on every PR, publishing nothing.
- `.github/scripts/captures-site/`: Playwright screenshots of the pages (locked dependency, watched by Dependabot).

## Publishing

The site is published on every dashboard update, on every merge into `main` touching `docs/`, `site/` or the generator, every hour (to show a new release; nothing is redone when the latest release, open PRs and `main` commit match the `etat.txt` file already online) and by hand (Actions › Tableaux publics › Run workflow). Before going online, `site.py --verifier` checks internal links, the content security policy, that every page exists in French and English, page weight, that no external resource loads without a click, headings and alternative texts; then `verifier-confidentialite.py --dossier _site` and `verifier-donnees-personnelles.py --arbre _site` read the whole site. A failure blocks publishing: the previous site stays online. Links in documents and release notes keep only http, https, mailto, relative links and anchors; overly long notes are cut with a link to the rest on GitHub; no page contains inline style (refused by the CSP), the dashboards' style lives in `assets/tableaux.css`.

On a PR, the "Site du projet" robot builds the same site, runs the same checks, attaches the full site (`site-apercu` artifact) and light, dark and mobile screenshots (`site-captures` artifact).

## Privacy and security

- No cookie, no analytics, no external font or image.
- The same content security policy in every page only allows Giscus and Discord, loaded only after a click.
- HTML coming from documents is escaped; only `<br>`, `<sub>`, `<sup>`, `<kbd>`, `<a id>`, `<details>` and `<summary>` go through.
- Nothing private: same rules as the documentation ([INTERDITS.md](INTERDITS.md)).

## Maintainer settings

Repository variables (Settings › Secrets and variables › Actions › Variables), all optional: without them, the blocks do not appear.

| Variable | Role |
|---|---|
| `SITE_GISCUS_REPO_ID`, `SITE_GISCUS_CATEGORIE_ID`, `SITE_GISCUS_CATEGORIE` | Giscus comments (after enabling Discussions and installing the Giscus app) |
| `SITE_DISCORD_INVITATION` | permanent invite address `https://discord.gg/…` |
| `SITE_DISCORD_ID` | server id, for the widget (enable it in the Discord server settings) |

## Changing a text

The texts of the home page, FAQ, comparison and roadmap are in `site/contenu.json`, in French and English. The comparison only holds verifiable criteria, each with its source and the date it was read. Testing locally:

```sh
python3 .github/scripts/tableaux.py site --donnees /tmp/vide --sortie /tmp/site
python3 .github/scripts/site.py --sortie /tmp/site --verifier
python3 -m unittest discover -v -s .github/scripts/tests -p test_site.py
```
