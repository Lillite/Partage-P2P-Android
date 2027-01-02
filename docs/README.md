# Documentation de Partage P2P

*English version: [README.en.md](README.en.md).*

Index de la documentation du dépôt. Elle s'adresse d'abord aux développeurs avancés et aux
spécialistes du pair-à-pair ; les débutants y trouvent aussi un point d'entrée. Chaque document existe
en français et en anglais (`.en.md`), sauf les trois références à source unique (ORIGINES, PROJETS,
REGLAGES), qui ont un guide de lecture en anglais, et les deux documents déjà bilingues ou sans texte
à traduire (INTERDITS, serveurs-emule).

## Disponible

| Document | Contenu |
|---|---|
| [ORIGINES.md](ORIGINES.md) ([guide de lecture en anglais](ORIGINES.en.md)) | Chaque fonction de l'appli (une ligne par identifiant de cahier : ED, MOD, BT, BU, BEP, OPT, P, T, SE, RE, SB, CF, JR, FX, BB, CT, AF, OUT, PR ; comptes et total calculés par le contrôle `verifier-origines`) avec son origine : client eMule ou mod, client BitTorrent, moteur, bibliothèque, protocole, ce qui a été combiné, licence et statut. Fonctions écartées avec leur raison, origines non retrouvées. |
| [PROJETS.md](PROJETS.md) ([guide de lecture en anglais](PROJETS.en.md)) | Tous les projets utilisés, intégrés, compilés, testés ou étudiés : lien, version ou commit, licence, rôle. |
| [INTERDITS.md](INTERDITS.md) | Contributions interdites (triche, usurpation, nuisance aux réseaux et aux communautés) et sanction : blocage définitif. Français et anglais. |
| [ARCHITECTURE.md](ARCHITECTURE.md) | Modules et leurs dépendances, processus, fils d'exécution, flux de données (recherche, téléchargement), persistance, moteurs natifs, frontières de sécurité, où ajouter quoi. |
| [adr/](adr/README.md) | Décisions d'architecture (ADR) : contexte, décision, conséquences, options écartées. |
| [CORRECTIFS.md](CORRECTIFS.md) | Chaque correctif de libtorrent et d'i2pd : problème, correctif, mesure ou test qui le justifie, remontée en amont. |
| [PLAN.md](PLAN.md) ([anglais](PLAN.en.md)) | Le plan de l'appli : chaque page à sa place unique, avec sa route et ses anciennes routes, généré depuis le registre des pages. |
| [REGLAGES.md](REGLAGES.md) ([guide de lecture en anglais](REGLAGES.en.md)) | Chaque réglage (plus de 400), son type, sa valeur par défaut et son effet, généré depuis le code ; profils BitTorrent. |
| [ROBOTS.md](ROBOTS.md) | Compiler et tester en local, adversaires d'interopérabilité, pièges connus, chaque robot de la CI et ce qu'il vérifie. |
| [CONTRIBUER.md](CONTRIBUER.md) | Guide du contributeur : règles du projet, revue et fusion, conventions, recettes (source, réglage, fonction, réseau, dépendance), premières contributions. |
| [DEMARRER.md](DEMARRER.md) | Démarrer : installer, premier lancement, première recherche, premier téléchargement, eMule, réglages utiles, problèmes courants. |
| [SITE.md](SITE.md) | Le site public du projet : pages, sources, publication, contrôles, vie privée, réglages du mainteneur. |
| [COMMUNAUTE.md](COMMUNAUTE.md) | Règles de la communauté : Discord, Discussions, tickets et commentaires du site ; réglages du dépôt à faire par le mainteneur (Discussions, soutien). |
| [TRADUIRE.md](TRADUIRE.md) | Traduire l'appli : où sont les textes, règles, Weblate, pull request ou ticket, contrôles de la CI. |
| [OPENSSF.md](OPENSSF.md) | Scorecard d'OpenSSF et réponses préparées, critère par critère, pour le badge Best Practices. |
| [TABLEAUX.md](TABLEAUX.md) | Tableaux publics mis à jour par la CI : interopérabilité nocturne avec les vrais clients, performances version par version, compilations reproductibles ; badges du README. |
| [REPRODUCTIBLE.md](REPRODUCTIBLE.md) | Compilations reproductibles : recompiler un APK publié au bit près et le comparer, signature mise à part. |
| [DISCORD.md](DISCORD.md) | Serveur Discord : guide pas à pas du mainteneur (salons, rôles, AutoMod, invitation, widget, webhooks du robot). |
| [FONCTIONS.md](FONCTIONS.md) | Fonctions par réseau et par écran, avec renvoi aux identifiants d'ORIGINES.md. |
| [PROTOCOLES.md](PROTOCOLES.md) | Protocoles parlés (eD2k, Kad, BitTorrent et ses BEP, I2P, STUN…), moteur et preuve de chacun. |
| [specs/](specs/README.md) | Spécifications publiques, octet par octet, des extensions de protocole de Partage P2P (exemples vérifiés en CI). |
| [SECURITE.md](SECURITE.md) | Sécurité et vie privée : torrents et trackers privés, secrets, rapports, réseau, mises à jour, alertes expliquées. |
| [PROBLEMES-OUVERTS.md](PROBLEMES-OUVERTS.md) | Problèmes connus et difficiles, avec des pistes. |
| [sources-publiques.md](sources-publiques.md) | Sites publics de recherche de tous les pays : d'où ils viennent, lesquels sont allumés, sonde du lundi, fausses copies, politesse. |
| [serveurs-emule.md](serveurs-emule.md) | Recensement des serveurs eD2k publics et des sources d'amorçage Kad. |
| [../native/README.md](../native/README.md) | Moteurs natifs (libtorrent, Boost, OpenSSL, i2pd), compilation et correctifs maison. |
| [../extension-rar/README.md](../extension-rar/README.md) | Extension RAR séparée (UnRAR), licences. |
| [../relais/README.md](../relais/README.md) | Relais des rapports de bug (Cloudflare Worker). |

## Fichiers de la communauté (hors de docs/)

- [README.md](../README.md) et [README.en.md](../README.en.md) : présentation du projet.
- [Modèle de pull request](../.github/pull_request_template.md) avec la case
  « contribution conforme à INTERDITS.md » (vérifiée à la relecture), la case « rien retiré » et le rappel des règles de mise
  à jour ci-dessous.
- [Formulaires de ticket](../.github/ISSUE_TEMPLATE/) (huit, chacun avec sa case de
  confidentialité ; ticket libre désactivé) et [formulaires de discussion](../.github/DISCUSSION_TEMPLATE/).
- [CONTRIBUTING](../.github/CONTRIBUTING.md), [CODE_OF_CONDUCT](../.github/CODE_OF_CONDUCT.md),
  [SUPPORT](../.github/SUPPORT.md) (reconnus par GitHub, renvoient à ces documents),
  [SECURITY.md](../SECURITY.md), [FUNDING.yml](../.github/FUNDING.yml).
- Contrôle : `.github/scripts/verifier-communaute.py` (robot « Origines et confidentialité de la
  doc ») vérifie ces fichiers, et que chaque robot de `.github/workflows/` est décrit dans
  [ROBOTS.md](ROBOTS.md).

## Signaler un manque

Une fonction, un mod eMule, un client BitTorrent ou un projet absent de ces documents se signale
avec le formulaire de ticket « Fonction, mod ou client manquant ». Une origine introuvable n'est
jamais inventée : elle est listée dans la section « Origine non retrouvée » d'ORIGINES.md.

## Règles de mise à jour (pour chaque pull request)

1. Toute fonction ajoutée ou modifiée a sa ligne dans [ORIGINES.md](ORIGINES.md), écrite dans le fichier de sa
   famille (`docs/origines/XX.md`), avec son identifiant de cahier. Tout identifiant cité dans le code doit y figurer.
2. Toute dépendance, action GitHub, image Docker ou composant natif ajouté ou mis à jour est
   reporté dans [PROJETS.md](PROJETS.md) ; tout correctif natif dans [CORRECTIFS.md](CORRECTIFS.md) ;
   tout réglage dans [REGLAGES.md](REGLAGES.md) (régénéré) ; tout grand choix dans un [ADR](adr/README.md) ;
   toute extension de protocole (tag `PP…`, opcode privé, paquet UDP) dans [specs/](specs/README.md),
   avec un exemple hexadécimal vérifié par `SpecExamplesTest`.
3. Chaque document français a sa version anglaise (`.en.md`), tenue à jour avec lui, sauf les
   références à source unique et les documents bilingues cités plus haut.
4. Aucune information sur les communautés privées dans la documentation : ni nom, ni domaine,
   ni adresse, ni capture de compte, de passkey ou de résultat privé ; exemples avec des adresses
   IP de documentation (192.0.2.x, 198.51.100.x, 203.0.113.x), des pseudos et des empreintes
   inventés.
5. Un changement visible de l'appli a son propre fichier de nouveautés,
   `app/src/main/assets/nouveautes/fr/AAAA-MM-JJ-sujet.txt` (sujet en minuscules sans accent : a-z, 0-9, -), et son jumeau anglais du même nom dans
   `nouveautes/en/` (première ligne `## AAAA-MM-JJ`, puis `# titre` et ses lignes `- …`). L'appli et les
   notes de release les lisent après `nouveautes.txt` et `nouveautes-en.txt`, dans l'ordre des noms :
   deux PR menées en même temps n'écrivent jamais au même endroit, donc jamais de conflit.

Contrôles automatiques (workflow `.github/workflows/origines.yml`, à chaque pull request) :

```sh
python3 .github/scripts/verifier-origines.py          # identifiants, dépendances, correctifs, ADR, extensions, versions anglaises et liens internes
python3 .github/scripts/verifier-confidentialite.py   # rien de privé dans la documentation
python3 .github/scripts/reglages.py                   # REGLAGES.md à jour (--ecrire pour le régénérer)
python3 .github/scripts/verifier-origines.py --liens  # liens de PROJETS.md (robot hebdomadaire)
```

## Données personnelles (cahier DP)

Le dépôt est public : aucune donnée personnelle d'une personne réelle liée au projet n'y est
écrite (prénom, nom, adresse mail, ville, appareil décrit comme le sien…), ni dans les fichiers,
ni dans les titres, descriptions et commits des pull requests. On écrit « le mainteneur » ; les
tests et exemples utilisent des valeurs inventées (`utilisateur`, `Exemple`, `@example.org`).

Le robot `.github/workflows/donnees-personnelles.yml` le vérifie à chaque pull request (fichiers ;
le titre, la description, la branche, les messages et les auteurs des commits sont relus par
`.github/workflows/donnees-personnelles-textes.yml`, aussi quand le titre ou la description change), à chaque poussée sur main et
chaque jour sur tout ce qui est déjà publié (PR, tickets, commentaires, avis, notes de release).
Les noms et adresses mail à protéger viennent du secret du dépôt `PARTAGE_NOMS_PRIVES` (mots
séparés par des virgules), jamais du dépôt, pas même hachés ; ses messages ne citent jamais la
donnée trouvée et la masquent dans les journaux. Une fusion faite sur le site avec une adresse
mail publique n'est signalée qu'en avertissement : activer « Keep my email addresses private »
dans les réglages GitHub du compte qui fusionne. Le code d'une PR n'est jamais récupéré avec le secret dans
un contexte privilégié : pour une PR venue d'un fork (sans secret), les fichiers ne sont
vérifiés qu'après relecture et par le passage quotidien sur main.

```sh
PARTAGE_NOMS_PRIVES="Nom1, Nom2" python3 .github/scripts/verifier-donnees-personnelles.py --arbre .
```
