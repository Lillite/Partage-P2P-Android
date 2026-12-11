# Architecture de Partage P2P

*English version: [ARCHITECTURE.en.md](ARCHITECTURE.en.md).*

Vue technique de l'application pour qui veut lire, modifier ou porter le code. Les choix
structurants sont justifiés dans les [décisions d'architecture](adr/README.md) ; les correctifs
des moteurs natifs dans [CORRECTIFS.md](CORRECTIFS.md) ; chaque réglage dans
[REGLAGES.md](REGLAGES.md) ; l'origine de chaque fonction dans [ORIGINES.md](ORIGINES.md).

## Modules

Une seule application, découpée en modules Gradle (ADR 0001). Les moteurs n'importent aucune
API Android (ADR 0004) : seul `app` en dépend.

| Module | Type | Rôle | Lignes de code (main) | Tests JVM |
|---|---|---|---|---|
| `app` | application Android (Compose) | écrans, service de fond, notifications, widgets, réglages, branchement des moteurs (`Engines.kt`), fichiers terminés, diagnostic, mise à jour | ~21 200 Kotlin | 21 |
| `core` | JVM pur | modèle commun (résultat, identité de contenu, réseau), recherche unifiée, journal, nettoyage des rapports, trackers publics, messagerie (`chat/`), fichiers (`files/`), redirection de ports (`net/`) | ~6 300 | 165 |
| `search` | JVM pur | sources de recherche : sites publics, moteur Cardigann, Torznab, indexeurs natifs, bases de médias, seedbox, RSS, politique d'accès aux sites | ~7 100 | 108 |
| `net-ed2k` | bibliothèque Android, code sans Android | moteur eD2k et Kad au-dessus de jed2k : serveurs, Kad 2, sources, files d'envoi, crédits, sécurité, communauté, NAT-T, extensions Partage P2P | ~16 800 | 202 |
| `net-bittorrent` | bibliothèque Android, code sans Android | moteur BitTorrent au-dessus de libtorrent : session, réglages, trackers, DHT I2P, index DHT, interface web, lecture en continu | ~6 700 | 80 |
| `net-i2p` | JVM pur | routeur i2pd embarqué (JNI) | ~130 | 2 |
| `third-party/jed2k` | Java | moteur eD2k/Kad d'origine, modifié (Apache-2.0) | ~28 600 | — |
| `third-party/libtorrent4j` | Java + SWIG | liaisons Java de libtorrent, régénérées (MIT) | ~51 200 (dont code généré) | — |
| `fuzz` | JVM | fuzzing des analyseurs de protocoles (Jazzer) | — | cibles Jazzer |
| `extension-rar`, `extension-rar-contrat` | APK séparé, contrat | ouverture des RAR chiffrés par UnRAR (ADR 0006) | ~460 Kotlin + ~700 C++ (pont JNI et tests, hors UnRAR) | 3 |
| `native/` | C++ (scripts) | compilation de libtorrent, Boost, OpenSSL, i2pd pour 4 cibles, correctifs | — | tests C++ du moteur |
| `relais/` | JavaScript (Cloudflare Worker) | relais des rapports de bug (ADR 0007) | — | `test.mjs` |

Chiffres relevés le 10 déc. 2026 (`find … | xargs cat | wc -l`, nombre d'annotations `@Test`).

### Dépendances entre modules

```mermaid
graph TD
  app --> core
  app --> search
  app --> net-ed2k
  app --> net-bittorrent
  app --> net-i2p
  app --> extension-rar-contrat
  search --> core
  net-ed2k --> core
  net-ed2k --> jed2k[third-party/jed2k]
  net-bittorrent --> core
  net-bittorrent --> lt4j[third-party/libtorrent4j]
  lt4j -. JNI .-> libtorrent[(libtorrent4j.so : libtorrent 2.1.3 + Boost + OpenSSL + libdatachannel)]
  net-i2p --> core
  net-i2p -. JNI .-> i2pd[(libi2pd4j.so : i2pd 3.0.0.1)]
  fuzz --> core
  fuzz --> jed2k
  extension-rar -. service lié, signature commune .-> app
```

`core` ne dépend d'aucun autre module du projet. Aucun module réseau ne dépend d'un autre :
les échanges entre réseaux (téléchargement croisé, recherche unifiée) passent par `core` et sont
orchestrés par `app`.

## Processus et cycle de vie

- **Deux processus.** Le processus principal porte l'interface et les moteurs eD2k et
  BitTorrent ; le routeur I2P tourne à part, dans le processus `:i2p` (`I2pService`), pour qu'un
  plantage natif d'i2pd n'emporte pas l'appli. `PartageApp` (Application) crée au démarrage le
  journal et les préférences. `Engines` possède tous les moteurs, une seule instance par
  processus principal ; son
  `CoroutineScope` (`SupervisorJob` + `Dispatchers.Default`) porte tout ce qui tourne en fond.
- **Démarrage des réseaux.** Par défaut dès l'ouverture de l'appli (`startOnOpen`), sinon à la
  première recherche ou au premier téléchargement ; au démarrage du téléphone si `startOnBoot`
  (`BootReceiver`).
- **Service de premier plan.** `TransferService` (`foregroundServiceType="specialUse"`) garde
  les moteurs en vie écran éteint. Il ne tient le verrou de veille du processeur et le verrou
  Wi-Fi **que pendant un transfert effectif**, pour ne pas vider la batterie au repos.
- **Interface.** `MainActivity` + `MainViewModel` (Jetpack Compose, Material 3). L'interface lit
  l'état des moteurs par des `StateFlow`. But visé : aucun appel de moteur sur le fil principal.
  Exception connue : l'aperçu d'un `.torrent` à l'ouverture d'un fichier
  (`MainViewModel.openAddFile` appelle `preview` directement) ; signalée dans les problèmes
  ouverts.

## Fils d'exécution

| Où | Fils | Remarque |
|---|---|---|
| Interface | fil principal Android | Compose ; pas d'appel réseau, et pas de disque hors l'exception ci-dessus |
| Orchestration (`Engines`, ViewModel) | coroutines `Dispatchers.Default` et `Dispatchers.IO` | une erreur avalée est journalisée (`CoroutineErrors`) |
| libtorrent | fils natifs propres : réseau, disque (`aio_threads`), hachage (`hashing_threads`) | réglables (profils BitTorrent, voir REGLAGES.md) ; alertes lues par `AlertJournal` |
| jed2k | sélecteur NIO de `Session` et de la DHT Kad | plus des fils courts nommés (`ed2k-unmap`…) |
| i2pd | fils natifs du routeur, dans le processus `:i2p` | démarré une fois par ce processus (`I2pRouter`) |
| Journal | un fil d'écriture en arrière-plan | un appel ne bloque jamais l'appelant ; secrets reconnus masqués avant écriture |

## Flux de données

### Recherche

1. L'écran envoie une requête à `UnifiedSearch` (`core`), qui l'envoie **en même temps** à
   chaque `SearchSource` : serveurs eD2k, Kad, sites publics, moteur Cardigann, Torznab, index
   DHT local et partagé, bases de médias.
2. Une source lente ou en échec ne bloque jamais les autres (`SourceState` par source). Les
   sources paginées (`PagedSearchSource`) ne donnent la page suivante que si l'écran en a besoin.
3. `Merger` fusionne les réponses par identité de contenu (`ContentId` : empreinte BitTorrent v1
   ou empreinte ed2k ; l'empreinte v2 et l'AICH ne servent pas encore de clé de fusion) ; un résultat garde la liste des réseaux et sites qui l'ont donné.
4. `HitInspector` marque chaque résultat (déjà téléchargé, en partage, faux connu, suspect).
5. Les sites qui demandent une vérification humaine lèvent `NeedsVerification` : l'appli ouvre la
   page, l'utilisateur passe la vérification une fois, les cookies sont réutilisés. Les règles
   d'accès par site (`SitePolicy` : une requête à la fois pour un site à compte, pauses sur 429 et
   503) protègent les sites et le compte de l'utilisateur (ADR 0008).

### Téléchargement

Un lien (magnet, `.torrent`, `ed2k://`) passe par `Engines`, qui choisit le moteur. Les fichiers
terminés passent ensuite par la chaîne de `app/files` : nettoyage du nom, rangement, extraction
d'archives, contrôle de danger et, si l'utilisateur l'a activé, VirusTotal (par empreinte, avec sa
clé). La corbeille est un dossier caché, jamais partagé.

### Persistance

| Donnée | Où | Format |
|---|---|---|
| Réglages | préférences privées, clé `v1` | JSON de `UserSettings`, clés inconnues conservées |
| Reprise BitTorrent, table DHT | dossier privé de l'appli | données de reprise et état de session de libtorrent : redémarrage sans revérification |
| eMule : identité, crédits, fichiers connus, sources | dossier privé | formats compatibles eMule (`clients.met`, `known.met`, `.part.met`) |
| Conversations, notes, listes (spam, confiance, blocages) | dossier privé | fichiers TSV ou texte |
| Clés de sites, de bases de médias, de VirusTotal, adresses de flux RSS privés, accès seedbox | coffre Android (`KeystoreSealer`) | scellées |
| Clé API d'un indexeur Torznab (`Indexer.apiKey`), mots de passe de proxy et de l'interface web | réglages (`UserSettings`) | **en clair** dans les préférences privées ; scellement prévu (problème ouvert) |
| Journal | dossier privé | JSON Lines tournants, compressés |

## Moteurs natifs

- **libtorrent 2.1.3** compilé dans le dépôt avec Boost 1.92, OpenSSL 4.1.1 et libdatachannel
  (WebTorrent), sept correctifs (ADR 0002, [CORRECTIFS.md](CORRECTIFS.md)). Les liaisons Java sont
  générées par SWIG 4.5.1 ; une API ajoutée par un correctif est exposée en fonction libre
  (`remove_tracker_ex`, `pop_tex_trackers_ex`).
- **i2pd 3.0.0.1** compilé par le même script en `libi2pd4j.so`, piloté par SAM 3.3 ; DHT I2P
  écrite en Kotlin (`net-bittorrent/…/i2p/`).
- Cibles : `android-arm64`, `android-arm`, `android-x86_64` (APK) et `linux-x86_64` (tests JVM :
  les tests des moteurs tournent contre la vraie bibliothèque native, sans émulateur).
- Chaque source est vérifiée (SHA-256 des archives, commit des étiquettes git).

## Frontières de sécurité et de vie privée

- **Journal** : les secrets reconnus (clés, passkeys, mots de passe) sont masqués à l'écriture.
  Les valeurs marquées privées (clés commençant par `!`) restent dans le journal local et sont
  retirées des rapports. Le journal ne quitte le téléphone que dans un rapport accepté par
  l'utilisateur.
- **Rapports** : `ReportScrubber` retire clés, passkeys, mots de passe, adresses IP, noms de
  fichiers, empreintes, pseudos, identifiants d'amis et contenus de messages ; tests de fuite.
  Envoi seulement avec l'accord de l'utilisateur, après aperçu (ADR 0007).
- **Torrents privés** : DHT, PEX, LSD, perçage de NAT et ajout de trackers coupés (BEP 27 et
  correctif 0005), y compris pour un torrent reconnu privé par son tracker.
- **Fonctions qui écrivent à d'autres ou envoient à un service extérieur** (message d'absence,
  VirusTotal, liste de spam partagée, salons IRC, annuaire) : coupées par défaut.
- **Extension RAR** : processus séparé, l'appli crée chaque fichier ; mot de passe jamais
  journalisé.

## Interopérabilité et vérification

Les moteurs sont testés contre de **vrais clients** en CI : aMule 2.3.3 (eD2k et Kad, dans les
deux sens), eMuleAI 1.6 sous Wine (NAT-T, uTP), i2psnark (DHT I2P), i2pd (SAM). Une partie des
analyseurs est fuzzée (Jazzer, module `fuzz` : combinateurs de jed2k, liens, expressions de
recherche, ChatCodec et SharedIndex ; l'annuaire, l'annonce locale, STUN et les trames NAT-T,
dans `net-ed2k` que le module JVM `fuzz` ne peut pas importer, reçoivent des entrées aléatoires
dans son `FuzzTest`). Les robots et ce qu'ils vérifient sont décrits dans
[ROBOTS.md](ROBOTS.md). Les tableaux publics d'interopérabilité, de performances et de
compilations reproductibles sont publiés par un chantier dédié ; ce document y renverra dès leur
mise en ligne.

## Où ajouter quoi

| Je veux… | Où |
|---|---|
| une source de recherche | `search/` (implémenter `SearchSource` ou `PagedSearchSource` de `core`), puis l'enregistrer dans `app/…/Engines.kt` |
| une fonction eMule | `net-ed2k/` (Kotlin) ; `third-party/jed2k` seulement si le protocole de base doit changer |
| une fonction BitTorrent | `net-bittorrent/` ; un correctif libtorrent seulement avec test ou mesure ([CORRECTIFS.md](CORRECTIFS.md)) |
| un réglage | la classe de réglages concernée (voir [REGLAGES.md](REGLAGES.md)), l'écran, puis `reglages.py --ecrire` |
| un réseau | un module `net-<réseau>` dépendant de `core` seulement, branché dans `Engines.kt` |
| un écran | `app/…/ui/` |
| une fonction ou une dépendance | sa ligne dans [ORIGINES.md](ORIGINES.md) et [PROJETS.md](PROJETS.md) : la tâche Gradle `docsOrigines` les copie dans l'appli, lues par `core/…/origins/Origins.kt` (page « Origines, projets et licences ») |

Le guide complet du contributeur est [CONTRIBUER.md](CONTRIBUER.md).
