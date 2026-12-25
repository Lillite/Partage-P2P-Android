# Guide du contributeur

*English version: [CONTRIBUER.en.md](CONTRIBUER.en.md).*

Ce guide s'adresse aux développeurs qui veulent comprendre et modifier Partage P2P. Il complète
[ARCHITECTURE.md](ARCHITECTURE.md) (la carte du code) et [ROBOTS.md](ROBOTS.md) (compiler,
tester, CI). Les contributions interdites et leur sanction sont dans [INTERDITS.md](INTERDITS.md) :
lisez-le avant tout.

## Démarrage rapide

```sh
git clone https://github.com/Lillite/Partage-P2P-Android.git && cd Partage-P2P-Android
native/build-native.sh linux-x86_64     # moteur natif pour les tests (une fois)
./gradlew test                          # tous les tests JVM
./gradlew :app:assembleDebug            # APK (après les cibles Android du moteur natif)
```

Détails, prérequis et adversaires d'interopérabilité (aMule, i2psnark, i2pd, eMuleAI) :
[ROBOTS.md](ROBOTS.md).

## Règles du projet

1. **Uniquement des ajouts et des améliorations.** Une fonction existante n'est jamais retirée ni
   remplacée par une version plus pauvre. Un renommage se justifie dans la PR.
2. **Un cahier des charges avant le code** pour toute fonction notable : chaque ligne a un
   identifiant (familles d'[ORIGINES.md](ORIGINES.md)) et son origine (client, mod, protocole).
3. **Un test automatique par ligne du cahier**, et dans la description de la PR un tableau
   « ligne du cahier / test / résultat ».
4. **Documentation à jour dans la même PR** : [ORIGINES.md](ORIGINES.md) pour chaque fonction (sa ligne dans `docs/origines/XX.md`, le fichier de sa famille),
   [PROJETS.md](PROJETS.md) pour chaque dépendance, [CORRECTIFS.md](CORRECTIFS.md) pour chaque
   correctif natif, [REGLAGES.md](REGLAGES.md) régénéré pour chaque réglage, un
   [ADR](adr/README.md) pour chaque grand choix technique, une [spécification](specs/README.md)
   pour chaque extension de protocole (tag `PP…`, opcode privé, paquet UDP maison) avec son
   exemple hexadécimal vérifié par `SpecExamplesTest`. Les contrôles de `origines.yml` bloquent
   sinon. Chaque document français a sa version anglaise (`.en.md`), tenue à jour avec
   lui, sauf les exceptions listées dans [docs/README.md](README.md).
5. **Rien de privé dans la documentation** : aucun nom, domaine, adresse ni capture de tracker
   privé ou de communauté discrète ; aucune passkey ; exemples avec des adresses de documentation
   (192.0.2.x, 198.51.100.x, 203.0.113.x, 2001:db8::), des pseudos et des empreintes inventés.
   Aucune information personnelle sur qui que ce soit (nom, prénom, adresse mail) : dans le
   code, les commits, les PR et la documentation, on écrit « le mainteneur ».
6. **Respect des réseaux** : réglages par défaut au maximum utile, mais jamais au point de
   surcharger un serveur, un tracker, un site ou un nœud ; respect des délais demandés par les
   serveurs et trackers ; trackers privés en recherche seule (ADR 0008).
7. **Vie privée de l'utilisateur** : une fonction qui écrit à d'autres ou envoie des données à un
   service extérieur est coupée par défaut ; aucun secret dans les journaux.
8. **Écran de saisie d'une clé** (API, passkey, identifiant) : il explique en étapes simples
   comment obtenir la clé, avec un lien direct vérifié vers la bonne page du site.
9. **Jamais de chemin de dossier à taper** : sélecteur visuel (SAF ou explorateur intégré),
   saisie manuelle seulement en option secondaire.
10. **Moteurs sans Android** : `core`, `search` et `net-*` n'importent aucune API Android
    (ADR 0004).

## Revue et fusion

- Les pull requests de contributeurs extérieurs **ne sont jamais fusionnées automatiquement**.
  Elles sont relues, y compris sous l'angle de la sécurité (dépendances ajoutées, réseau,
  permissions, données envoyées), puis le mainteneur décide.
- Une PR doit passer tous les robots (voir [ROBOTS.md](ROBOTS.md)). Un test n'est jamais coupé ni
  affaibli pour obtenir du vert.
- Toute contribution de triche, d'usurpation ou de nuisance entraîne la fermeture de la PR et le
  blocage définitif de son auteur ([INTERDITS.md](INTERDITS.md)).

## Conventions de code

- **Kotlin** pour tout le code nouveau ; Java seulement dans `third-party/` (jed2k, libtorrent4j).
- **Noms et commentaires du code en anglais** ; **textes de l'appli en français**, en tutoiement
  (« Ton fichier est prêt »). La traduction des textes de l'appli est prévue (extraction des
  chaînes, puis traduction collaborative).
- Commentaires KDoc sur chaque réglage : ils alimentent [REGLAGES.md](REGLAGES.md).
- Citer l'identifiant de cahier dans le code quand il éclaire (`// CF-34: …`) : le contrôle vérifie
  qu'il existe dans ORIGINES.md.
- Coroutines : jamais d'appel réseau ou disque sur le fil principal ; une portée par moteur.
- Messages de commit et descriptions de PR en français.

## Recettes

### Ajouter une source de recherche

1. Implémenter `SearchSource` (ou `PagedSearchSource` si la source pagine) dans `search/`.
2. Respecter `SitePolicy` (une requête à la fois pour un site à compte, pauses sur 429 et 503) et
   les rythmes de `LiveSearch`.
3. Enregistrer la source dans `app/…/Engines.kt` ; ajouter un test avec `mockwebserver3`.
4. Ligne RE dans ORIGINES.md ; si le site demande une clé, guide de clé (`KeyGuides`).

### Ajouter un réglage

1. Ajouter le champ, avec sa valeur par défaut et un commentaire KDoc, dans la classe de réglages
   concernée (`UserSettings`, `EmuleSettings`, `BtSettings`, `FilesSettings`…).
2. Pour BitTorrent, ajouter l'entrée du catalogue (`BtSettingsCatalog` : section, libellé, aide).
3. Brancher l'écran, puis `python3 .github/scripts/reglages.py --ecrire`.
4. Test qui vérifie que le réglage agit vraiment (voir `EverySettingActsTest` pour BitTorrent).

### Ajouter une fonction eMule ou BitTorrent

- eMule : `net-ed2k/` ; test contre aMule si la fonction touche le protocole (`Amule*Test`).
- BitTorrent : `net-bittorrent/` ; tests contre la vraie libtorrent native (`linux-x86_64`).
- Si le moteur natif doit changer : correctif dans `native/patches/`, justifié par un test ou une
  mesure, décrit dans [CORRECTIFS.md](CORRECTIFS.md).

### Ajouter un réseau

Un module `net-<réseau>` qui dépend de `core` seulement, branché dans `Engines.kt` ; ses
résultats de recherche passent par `SearchSource`, ses transferts par l'interface commune des
transferts. Ouvrir d'abord une discussion avec un cahier des charges : le projet n'ajoute un
réseau qu'une fois eMule et BitTorrent jugés complets.

### Ajouter une dépendance

Une ligne dans `gradle/libs.versions.toml`, une ligne dans [PROJETS.md](PROJETS.md) (lien, version,
licence, rôle), une licence compatible GPL-3.0. Le robot « Dépendances » refuse une bibliothèque
qui porte une vulnérabilité de gravité haute ou critique ; une gravité plus faible est signalée
à la relecture.

## Bonnes premières contributions

- Compléter une origine marquée « non retrouvée » dans [ORIGINES.md](ORIGINES.md), source publique
  à l'appui.
- Ajouter un commentaire KDoc à un réglage qui n'en a pas (colonne « — » de
  [REGLAGES.md](REGLAGES.md)).
- Confirmer une licence marquée « à confirmer » dans [PROJETS.md](PROJETS.md).
- Ajouter un test sur un analyseur de protocole ou une cible de fuzzing (`fuzz/`).
- Signaler un mod, un client ou une fonction manquante avec le formulaire de ticket dédié.

## Pour aller plus loin

- [ARCHITECTURE.md](ARCHITECTURE.md) : modules, fils, flux de données, persistance.
- [adr/](adr/README.md) : pourquoi le projet est construit ainsi.
- [CORRECTIFS.md](CORRECTIFS.md) : ce que nous changeons dans libtorrent et i2pd, et pourquoi.
- [REGLAGES.md](REGLAGES.md) : chaque réglage et sa valeur par défaut.
- [ORIGINES.md](ORIGINES.md) et [PROJETS.md](PROJETS.md) : d'où vient chaque fonction, sur quels
  projets nous nous appuyons.
