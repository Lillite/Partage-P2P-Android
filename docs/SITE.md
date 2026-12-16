# Site du projet

*English version: [SITE.en.md](SITE.en.md).*

Le site public <https://lillite.github.io/Partage-P2P-Android/> est entièrement produit par les robots du dépôt : rien ne s'y écrit à la main. Il reprend les tableaux publics ([TABLEAUX.md](TABLEAUX.md)) et y ajoute la vitrine du projet, en français à la racine et en anglais sous `en/`. Exigences : cahier SI, lignes SI-1 à SI-65 de [ORIGINES.md](ORIGINES.md#si).

## Pages

| Page | Contenu | Source |
|---|---|---|
| Accueil | accroche, bouton Télécharger, chiffres vivants, réseaux, confiance, appel à contribuer | `site/contenu.json`, releases, ORIGINES, REGLAGES, branche `tableaux` |
| Télécharger | fichiers de la dernière version, tailles, SHA-256, vérification pas à pas (empreinte, signature, attestation, recompilation) | API GitHub Releases, [REPRODUCTIBLE.md](REPRODUCTIBLE.md) |
| Versions, Nouveautés, flux Atom | toutes les versions ; notes des trois dernières ; `versions.xml` et `en/versions.xml` | API GitHub Releases |
| Fonctions | [FONCTIONS.md](FONCTIONS.md), liens vers ORIGINES, PROJETS, REGLAGES | docs/ |
| Preuves | interopérabilité, performances, compilations reproductibles, sécurité, OpenSSF | branche `tableaux` |
| Documentation | index par public, recherche locale, tous les documents de `docs/` en HTML | docs/ |
| Communauté | Discussions, Discord, contribuer, soutien, boutons vers chaque formulaire de ticket | `.github/ISSUE_TEMPLATE/`, `.github/FUNDING.yml`, variables |
| Feuille de route | frise des chantiers, PR ouvertes des branches du dépôt (ni Dependabot, ni forks) | `site/contenu.json`, API GitHub |
| Comparatif, FAQ, Vie privée | critères vérifiables et sourcés ; questions fréquentes ; ce que le site ne collecte pas | `site/contenu.json` |

Le guide de démarrage est [DEMARRER.md](DEMARRER.md).

## Fichiers

- `.github/scripts/site.py` : le générateur (Python standard), lancé après `tableaux.py site`.
- `.github/scripts/markdown_site.py` : le convertisseur Markdown vers HTML de la documentation (ancres identiques à celles de GitHub, HTML échappé sauf quelques balises sûres).
- `site/` : textes (`contenu.json`), feuille de style, script, icône, image d'aperçu.
- `.github/workflows/publier-tableaux.yml` : seul robot qui publie sur GitHub Pages.
- `.github/workflows/site.yml` : aperçu sur chaque PR, sans rien publier.
- `.github/scripts/captures-site/` : captures Playwright des pages (dépendance verrouillée, suivie par Dependabot).

## Publication

Le site est publié à chaque mise à jour des tableaux, à chaque fusion dans `main` qui touche `docs/`, `site/` ou le générateur, chaque heure (pour montrer une nouvelle release ; rien n'est refait si la dernière release, les PR ouvertes et le commit de `main` sont ceux du fichier `etat.txt` déjà en ligne) et à la main (Actions › Tableaux publics › Run workflow). Avant la mise en ligne, `site.py --verifier` contrôle les liens internes, la politique de sécurité du contenu, la présence de chaque page en français et en anglais, le poids des pages, l'absence de ressource externe chargée sans clic, les titres et les textes alternatifs ; puis `verifier-confidentialite.py --dossier _site` et `verifier-donnees-personnelles.py --arbre _site` relisent tout le site. Un échec bloque la publication : l'ancien site reste en ligne. Les liens des documents et des notes de release ne gardent que http, https, mailto, les liens relatifs et les ancres ; les notes trop longues sont coupées avec un lien vers la suite sur GitHub ; aucune page ne contient de style en ligne (refusé par la CSP), le style des tableaux est dans `assets/tableaux.css`.

Sur une PR, le robot « Site du projet » produit le même site, fait les mêmes contrôles, joint le site complet (artefact `site-apercu`) et des captures clair, sombre et mobile (artefact `site-captures`).

## Vie privée et sécurité

- Aucun cookie, aucune mesure d'audience, aucune police ni image externe.
- Une politique de sécurité du contenu identique dans chaque page n'autorise que Giscus et Discord, chargés seulement après un clic.
- Le HTML venu des documents est échappé ; seules `<br>`, `<sub>`, `<sup>`, `<kbd>`, `<a id>`, `<details>` et `<summary>` passent.
- Rien de privé : mêmes règles que la documentation ([INTERDITS.md](INTERDITS.md)).

## Réglages du mainteneur

Variables du dépôt (Settings › Secrets and variables › Actions › Variables), toutes facultatives : sans elles, les blocs n'apparaissent pas.

| Variable | Rôle |
|---|---|
| `SITE_GISCUS_REPO_ID`, `SITE_GISCUS_CATEGORIE_ID`, `SITE_GISCUS_CATEGORIE` | commentaires Giscus (après activation de Discussions et installation de l'application Giscus) |
| `SITE_DISCORD_INVITATION` | adresse d'invitation permanente `https://discord.gg/…` |
| `SITE_DISCORD_ID` | identifiant du serveur, pour le widget (à activer dans les paramètres du serveur Discord) |

## Modifier un texte

Les textes de l'accueil, de la FAQ, du comparatif et de la feuille de route sont dans `site/contenu.json`, en français et en anglais. Le comparatif ne contient que des critères vérifiables, chacun avec sa source et la date du relevé. Tester en local :

```sh
python3 .github/scripts/tableaux.py site --donnees /tmp/vide --sortie /tmp/site
python3 .github/scripts/site.py --sortie /tmp/site --verifier
python3 -m unittest discover -v -s .github/scripts/tests -p test_site.py
```
