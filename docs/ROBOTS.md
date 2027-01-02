# Compiler, tester et les robots du dépôt

*English version: [ROBOTS.en.md](ROBOTS.en.md).*

## Compiler en local

Prérequis : Linux x86-64 (les tests natifs et d'interopérabilité ne tournent que là), JDK 25 (celui de la CI ; 21, celui de l'environnement figé qui compile l'APK publié, convient aussi),
SDK Android (plateforme indiquée par `compileSdk` dans les fichiers `build.gradle.kts`), `git`,
`curl`, `perl`, `make`, un compilateur C++ et Python 3. Le NDK, Boost, OpenSSL et les sources de
libtorrent et d'i2pd sont téléchargés et vérifiés par le script natif.

```sh
# 1. Moteur natif pour les tests JVM (long la première fois ; native/work garde les sources)
native/build-native.sh linux-x86_64
# 2. Pour l'APK : les trois architectures Android
for c in android-arm64 android-arm android-x86_64; do native/build-native.sh "$c"; done
# 3. Tests des modules (modèle, recherche, BitTorrent réel en local, eD2k)
./gradlew test
# 4. APK de débogage (et l'extension RAR)
./gradlew :app:assembleDebug :extension-rar:assembleDebug
```

Sans `native/out/linux-x86_64/libtorrent4j.so`, les tests de `net-bittorrent` s'arrêtent avec le
message « Moteur natif absent ». La CI ne recompile le moteur que si le script natif, `native/versions.properties`, les correctifs, `native/i2pd/` ou les fichiers SWIG de libtorrent4j changent (clé de cache).

### Vérification rapide sans le SDK Android

Là où Google Maven est inaccessible (conteneurs, proxy), le build complet ne se configure pas.
`scripts/verifier-local.py` construit à part un miroir JVM des modules qui n'ont besoin que de la
JVM (core, search, net-i2p, net-ed2k, net-bittorrent, jed2k, libtorrent4j), avec les dépendances
lues dans leurs `build.gradle.kts` et `gradle/libs.versions.toml`, et lance les contrôles Python,
la compilation, les tests JVM et Detekt (règles ktlint, ligne de base du dépôt : seuls les
nouveaux défauts comptent). Il lui faut une commande `gradle` (8.14 ou plus) et Python 3.11.
Limite : les bibliothèques AndroidX, même dans leur version JVM (`androidx.sqlite:sqlite-bundled`
de core, depuis la PR 80), ne sont publiées que sur Google Maven. Sans accès à `dl.google.com`,
core et tous les modules qui en dépendent ne compilent pas en local ; le bilan nomme alors la
dépendance manquante, et la vérification de ces modules se fait en CI.

```sh
python3 scripts/verifier-local.py                  # modules touchés par rapport à origin/main
python3 scripts/verifier-local.py --tout           # tous les modules JVM
python3 scripts/verifier-local.py core --tests '*CatalogFetchTest*'
```

La CI reste la référence (émulateurs, Lint, APK, natif Android, aMule) : ce script évite seulement
un aller-retour pour une erreur visible avant de pousser.

### Tests d'interopérabilité en local

Les tests contre de vrais clients s'ignorent eux-mêmes (`assumeTrue`) si leur adversaire manque :

| Adversaire | Préparer | Tests |
|---|---|---|
| aMule 2.3.3 | `sudo apt-get install amule-daemon amule-utils` puis `for i in 1 2 3 4; do sudo ip addr add 10.77.0.$i/32 dev lo; done` (aMule refuse 127/8 comme source ou serveur) | `net-ed2k/…/Amule*Test.kt` |
| i2psnark | `net-bittorrent/interop/i2psnark.sh` (clone `i2p.i2p` à la version de `libs.versions.toml`) | `I2psnarkInteropTest` |
| BiglyBT (DHT Vuze) | `net-bittorrent/interop/biglybt-dht.sh` (clone BiglyBT à la version de `libs.versions.toml`, compile son cœur et le pilote `BbtNode`) | `VuzeBiglyBtInteropTest` |
| i2pd | vrai routeur i2pd compilé dans le dépôt | `I2pRouterTest` (seul test qui démarre i2pd) ; `I2pDhtSamTest` utilise un pont SAM simulé et `I2pUdpTrackerTest` un tracker simulé |
| eMuleAI 1.6 | Docker et Wine (`.github/workflows/interop-emuleai.yml`) | `EmuleAiInteropTest` (~30 min) |

La mesure uTP de `PerformanceTest` dépend du plafond des tampons de socket du système :
`sudo sysctl -w net.core.rmem_max=4194304 net.core.wmem_max=4194304`, comme en CI.

### Pièges connus

- **aMule 2.3.3 cesse de lire une connexion sous forte charge du processeur** (file de réception
  figée, visible dans `/proc/net/tcp`). Les tests le détectent (`AmuleStallWatch`, 10 s) et
  relancent aMule. Les tests aMule de `net-ed2k` évitent de tourner en même temps que la
  compilation Kotlin de `app`.
- **aMule peut rester bloqué à « Completing »** à 100 % (course dans son `ThreadScheduler`) : le
  fichier n'arrive jamais dans `Incoming`. Correctif de test en cours dans le chantier eMule.
- **Rappel d'une ID basse** : aMule et eMule ignorent un rappel qui arrive alors qu'ils croient
  la connexion précédente encore ouverte (`CLOSE_WAIT`). Le moteur attend 10 s après une
  fermeture avant tout rappel, puis réessaie à 20 s.
- **libtorrent et les signaux** : son gestionnaire `SIGSEGV`/`SIGBUS` ne chaîne pas ; les tests
  JVM préchargent `libjsig.so` (configuré dans `net-bittorrent/build.gradle.kts`). Un plantage
  natif laisse un rapport `hs_err` dans `build/hs_err/`. En CI (« Compilation et tests » et
  « Couverture des tests »), `.github/scripts/plantage-natif.sh` en écrit le début dans le journal
  et traduit chaque adresse `libtorrent4j.so+0x…` en fonction de libtorrent grâce aux symboles du
  moteur (tickets #110 et #114).
- **Detekt `--auto-correct`** : ne jamais le lancer sur tout le dépôt. Les défauts de forme anciens
  sont rangés dans la ligne de base, et la correction automatique les réécrit quand même : environ
  250 fichiers reformatés (imports réordonnés, `Engines.kt`, `EmuleSettingsScreen.kt`…), un diff
  illisible et des conflits avec tous les fils. Corriger à la main le nouveau défaut signalé, ou
  appliquer le correctif du robot « Corrections de forme », limité aux lignes de la PR.
- **Nouvelle version de Detekt** : elle peut signaler d'un coup des milliers de défauts anciens
  (alpha.8 : la règle `NoSemicolons` vise aussi le `;` qui sépare deux instructions sur une ligne,
  3 067 cas). Refaire la ligne de base avec `./gradlew detektBaseline`, puis garder l'UNION avec
  l'ancienne (aucune ligne retirée), pour que le nouveau code reste contrôlé sans reformater le dépôt.
- **`gradlew.bat`** est rangé en fins de ligne Windows (CRLF) et marqué `-text` dans
  `.gitattributes` : sinon Git le voyait modifié dans chaque copie de travail.
- **Singe arrêté par un autre processus** : le singe s'arrête au premier gel ou plantage, même
  s'il vient d'un processus du système (16 déc., Android 17 : capture d'écran de `systemui`).
  `.github/scripts/singe-verdict.sh` lit quel processus est en cause. Si c'est l'appli, ou si c'est
  illisible, le job échoue comme avant. Sinon un avertissement est affiché et la même graine est
  rejouée une seule fois. Si ce second essai s'arrête encore sur un autre processus, le job
  réussit avec un avertissement « passe partielle ». Il suffit qu'une ligne d'incident désigne
  l'appli pour que le job échoue.
- **Manque de mémoire pendant le singe** (#192, #326) : l'appli est morte et son tas avec elle.
  Pendant chaque passage du singe, dès le premier, le job relève donc le tas Java toutes les 3 s
  (`dumpsys meminfo`, ligne « Dalvik Heap »). Il le vide (`am dumpheap`) dès qu'il dépasse 75 % de
  la limite, ce qui est signalé même si l'appli tient. Le vidage fige l'appli quelques secondes :
  un gel juste après vient probablement de lui, et c'est dit, mais l'échec reste compté, le tas
  plein étant le défaut. Après un manque de mémoire sans vidage récupéré, la même graine est
  rejouée une fois, pour le diagnostic seulement. Le job affiche ensuite
  dans le journal les classes et les plus gros objets du tas de l'appli
  (`.github/scripts/releve-tas.py`), puis qui les garde en vie, champ par champ jusqu'à un champ
  statique ou une racine (`.github/scripts/resume-tas-gardiens.py`). Le vidage compressé reste dans l'artefact. Un second passage
  ne sert qu'au diagnostic : l'échec du premier reste compté.
  Un tas qui se remplit entre deux relevés échappe à ce relevé : l'appli de débogage vide donc
  elle-même son tas au moment du manque de mémoire, avant d'écrire son rapport (`diag/OomDump.kt`).
  Elle ne le fait qu'à la demande du robot, qui pose un fichier témoin dans son dossier avant chaque
  passage. Le job récupère ce vidage et l'analyse de la même façon, sans rejouer la graine. Le pic du tas relevé est
  écrit pour chaque graine. Pour provoquer un défaut intermittent, `tests-android.yml` lancé à la
  main accepte une graine et un nombre de passages (20 au plus) : la graine est rejouée autant de
  fois, sans les tests.
- **Liaisons SWIG** : après une montée de libtorrent ou un correctif qui ajoute une fonction,
  régénérer `third-party/libtorrent4j` (`third-party/libtorrent4j/swig/run-swig.sh`) ; le job « Liaisons SWIG à jour »
  échoue sinon.
- **Pas d'IPv6 sur les machines GitHub** : un nœud qui n'a qu'une adresse IPv6 (`router.silotis.us`)
  ne peut pas y être pingué. La « Veille nœuds DHT » l'affiche « NON TESTABLE » au lieu de « SILENCE ».
  Un nœud muet plusieurs lundis de suite est ajouté à `MUETS_CONNUS` (`.github/scripts/dht_amorcage.py`)
  et à `DhtBootstrap.CATALOGUE_MUTE` (l'auto-test vérifie qu'ils concordent) avec son constat : il reste
  dans l'appli, sauté au démarrage (RS-38), apparaît chaque lundi comme « MUET CONNU », et seul un
  nouveau nœud muet ouvre un ticket (#104). Il sort aussi de `DhtBootstrap.CATALOGUE_ALIVE` s'il y était :
  le tableau marque un nœud de ce catalogue qui ne répond plus, et l'auto-test vérifie que chacun est
  dans `DHT_ROUTERS` (donc pingué chaque lundi) et n'est pas un muet connu.
- **Artefact à plusieurs chemins** : `upload-artifact` range les fichiers sous l'ancêtre commun
  de ses chemins (`resultats/junit/…` avec `eai-logs/…` pour eMuleAI, ou avec `journaux/…` pour
  BitTorrent), pas à la racine. Un script qui
  lit l'artefact cherche donc ses fichiers à toute profondeur (`interop-sans-resultat.sh`, #165 :
  une fausse case « Exécution du test » en échec s'ajoutait chaque nuit alors que le test réussissait).

## Les robots (GitHub Actions)

Tous les robots sont dans `.github/workflows/`. Règles du projet : un robot doit réellement
servir ; une vérification n'est jamais allégée ni un test coupé pour obtenir du vert ; une panne
passagère d'infrastructure peut être relancée, jamais un vrai échec. Les 12 robots lourds ne
tournent que sur les PR prêtes, pas en brouillon (voir « Robots lourds seulement sur les PR
prêtes ») ; la colonne « Déclenchement » vaut pour une PR prête.

Le tableau est rangé par nom de fichier, dans le même ordre qu'en anglais (contrôlé par `verifier-communaute.py`) : un nouveau robot s'insère à sa place, jamais en fin de tableau.

| Robot | Fichier | Déclenchement | Ce qu'il vérifie ou produit |
|---|---|---|---|
| AddressSanitizer | `asan.yml` | chaque nuit, manuel (tests choisis), PR prêtes qui changent le code natif (libtorrent, i2pd, leurs correctifs, les liaisons JNI, `native/build-native.sh`) | compile `libtorrent4j.so` et `libi2pd4j.so` (routeur I2P) avec le détecteur d'erreurs mémoire de GCC (`SANITIZER=address native/build-native.sh linux-x86_64`, dans `native/out-address`, jamais dans l'APK), puis lance tous les tests de net-bittorrent et de net-i2p dessus, et la nuit le banc des vrais réseaux (6 min, seul à reproduire le plantage d'i2pd du 31 déc.) ; une faute (lecture après libération, débordement, double libération) fait échouer le robot et son rapport complet est affiché (`asan-rapports.sh`, `tests/test_asan.py`) ; le moteur des tunnels (Rust) n'est pas instrumenté |
| Audit de l'APK | `audit-apk.yml` | push sur `main`, chaque lundi, PR qui touchent ce robot | MobSF : manifeste final, composants exportés, permissions |
| Compilation et tests | `build.yml` | chaque push et PR | moteur natif (4 cibles, en cache), tous les tests JVM dont l'interopérabilité aMule et i2psnark (les tests eD2k et BitTorrent en parties sur des machines à part, voir « Tests en parties »), tests natifs d'UnRAR, signature des APK par la clé fixe dans un job à part, liste des composants (SBOM) dans un autre ; pré-release à chaque push sur `main` ; aucune étiquette n'en publie (voir « Publier la version finale ») |
| Essais de la candidate | `candidate.yml` | à la main | VE-1, VE-19 à VE-23, VE-26, VE-32 et VE-33 : l'APK publié de la version candidate, sans rien recompiler, sur émulateur : première installation, autorisations refusées, réseau coupé 20 fois, appli tuée 20 fois, stockage plein, singe, arrêts et redémarrages, sauvegarde et restauration, toutes les pages, mise à jour intégrée, carte SD retirée, WebTorrent, boutons rapides et film de 25 minutes ; puis une marche de 5 heures, réseaux et routeur I2P allumés, mémoire relevée toutes les 5 minutes |
| Catalogue des trackers publics | `catalogue-trackers.yml` | chaque jour | lit les listes publiques, teste les trackers, publie le catalogue embarqué |
| Clé de signature | `cle-signature.yml` | manuel, une fois | crée la clé fixe de l'appli dans les secrets du dépôt |
| CodeQL | `codeql.yml` | push sur `main`, PR vers `main`, chaque lundi | analyse de sécurité (Java/Kotlin, actions) |
| Conflits des PR | `conflits-pr.yml` | push sur `main`, fin de chaque « Verdict des robots », toutes les 30 min (rattrapage), à la main | chaque PR vers `main`, brouillon compris, que `main` a mise en conflit reçoit un commentaire (un seul par conflit, marque de la tête de la PR) avec les fichiers changés des deux côtés, pour que le fil qui la suit le sache aussitôt ; puis `veille-blocages.py` signale aussi, une fois par cas et par tête, tout ce qui s'arrête : un identifiant de `docs/origines/` ajouté par deux PR ouvertes (à la plus récente seulement, qui change de numéro : `python3 .github/scripts/prochain-identifiant.py XX`), une PR prête toute verte et fusionnable mais pas fusionnée 45 min après son verdict (3 h si sa fusion automatique est activée), une PR prête sans conflit dont aucun contrôle ne tourne depuis 30 min sans verdict final, un contrôle en file ou en cours depuis plus de 3 h, un verdict rouge (sauf « à retester ») ; après un verdict, seule la PR de ce commit est relue, pour ménager la limite d'appels à l'API ; quand la dernière compilation de `main` échoue, est annulée ou dure plus de 3 h, il ouvre ou complète le ticket « Compilation de main arrêtée » et le ferme quand `main` redevient verte ; les PR de fork sont laissées à la relecture du mainteneur ; le robot lit, commente et tient son ticket seulement, il ne fusionne, ne relance ni ne résout rien |
| Dependabot auto-fusion | `dependabot-auto.yml` | PR de Dependabot | fusion une fois la CI verte : versions correctives toujours (sauf libtorrent4j), mineures sauf plugin Android, Kotlin et libtorrent4j, majeures jamais (relues) |
| Dépendances | `dependances.yml` | push sur `main`, PR vers `main` | graphe complet pour Dependabot ; refus d'une bibliothèque ajoutée qui porte une vulnérabilité de gravité haute ou critique ; essai « une bibliothèque modifiée est refusée » (`essai-empreintes.sh`) |
| Discord | `discord.yml` | fin de « Compilation et tests » sur `main` (release publiée), release publiée à la main, push sur `main`, ticket ouvert, chaque jour à 08:15 UTC | annonce des releases (FR et EN, empreintes) et, dans le salon des robots, PR fusionnées, nouveaux tickets, régressions des tableaux ; sans mention ; rien sans les secrets (voir [DISCORD.md](DISCORD.md)) |
| Données personnelles (textes de la PR) | `donnees-personnelles-textes.yml` | PR ouverte, modifiée ou mise à jour | même contrôle sur le titre, la description, la branche, les messages et auteurs des commits, lus par l'API (aucun fichier de la PR exécuté) |
| Données personnelles | `donnees-personnelles.yml` | push sur `main`, PR, file de fusion, chaque jour | aucun nom ou mot privé (secret `PARTAGE_NOMS_PRIVES`), aucune adresse mail personnelle ni ligne « Requested by » dans les fichiers ; chaque jour, relit aussi tout ce qui est déjà publié |
| Étiquettes des PR | `etiquettes.yml` | PR ouverte ou mise à jour | étiquettes (`bittorrent`, `emule`, `recherche`…) selon les fichiers touchés (`.github/labeler.yml`), pour ranger le journal des releases |
| Corrections de forme | `forme.yml` | chaque PR du dépôt (jamais un fork ni Dependabot) | correctif de forme seulement, posté dans un seul commentaire tenu à jour : `docs/REGLAGES.md` régénéré, style ktlint (Detekt `--auto-correct`, réglages propres au robot dans `.github/forme-detekt.yml`) des seules lignes Kotlin que la PR change, dans le périmètre de « Qualité du code » (sources des modules de `kotlinSources`, jamais les scripts Gradle ni third-party), jamais les défauts anciens, et seulement les blocs qui ne changent que la forme (même code dans le même ordre, bloc par bloc puis sur tout le fichier : une accolade déplacée est écartée, un ordre des modificateurs aussi : seuls les imports peuvent changer d'ordre) ; le fil l'applique (`git apply forme.patch`), aucun robot ne pousse de code ; hors du verdict, ne bloque jamais |
| Fuzzing | `fuzzing.yml` | chaque lundi, PR qui touchent `fuzz/` ou ce robot | Jazzer sur les paquets eD2k et Kad, liens magnet et ed2k, expressions de recherche, trames de messagerie (`PartageFuzzTest.chatFrames`), index partagé (`PartageFuzzTest.sharedIndex`), messages lus par eMule, Kad, Vuze et I2P (`EmuleFuzzTest`, `BitTorrentFuzzTest`), réponses de recherche (`SearchFuzzTest`), fichiers .torrent et listes importées (`ListsFuzzTest`) |
| Interopérabilité eMuleAI | `interop-emuleai.yml` | chaque mardi, PR qui touchent le NAT-T, uTP, le buddy, Kad de jed2k ou ce test | vrai eMuleAI 1.6 sous Wine : buddy Kad, rendez-vous relayé, uTP, téléchargement complet |
| Interopérabilité | `interop.yml` | chaque nuit, à la main, PR prête qui touche ces tests | vrais échanges, sur la machine de la CI, avec qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI, i2psnark et Tribler (sa communauté Content Discovery, et ses tunnels anonymes contre trois vrais nœuds py-ipv8 : circuits, sortie, téléchargement anonyme) ; tableau public, badge, ticket si une case réussie la veille échoue |
| Android Lint | `lint.yml` | push sur `main`, PR vers `main` | permissions, API trop récentes, fuites, accessibilité ; une erreur bloque la fusion, un avertissement non (PN-33) |
| Listes publiques | `listes-publiques.yml` | chaque lundi, à la main, PR qui touchent le catalogue, son script ou ce robot (forme seulement) | vérifie que chaque liste du catalogue de listes publiques (RS-100, RS-108) répond encore, ouvre un ticket sinon |
| Mesures des sources (banc RS) | `mesures-sources.yml` | chaque jeudi, à la main, PR prête qui touche les tests du banc | variante A contre variante B sur les vrais réseaux (DHT, Kad, serveurs eD2k), en ordre alterné ; un ajout n'est gardé que s'il gagne au moins 10 % ; charge d'un client normal ; à la main, banc « tableau » : les torrents, fichiers eMule et recherches de `config/mesures-fixes.txt`, toujours les mêmes, pour comparer personnes trouvées et jointes, mémoire et processeur avant et après une étape |
| Mise à jour par-dessus | `mise-a-jour.yml` | fin de « Compilation et tests » sur `main` quand une version est publiée, à la main, PR prête qui le touche | OUT-8 : sur émulateurs Android 9 et 17 en mode avion, les APK publiés (optimisés, signés) de la version précédente et d'une plus ancienne sont installés et utilisés (torrent d'essai, identité eMule), puis la nouvelle version est posée par-dessus : même signature, numéro plus grand, liste, réglages et identité gardés, aucun plantage, puis un second lancement à froid ; les appels à GitHub attendent le renouvellement de la limite d'appels (20 min au plus, `gh-patient.sh`) ; ticket en cas d'échec, distinct quand seul le choix des versions a échoué (aucun essai lancé), et `publier-version.yml` refuse une candidate sans cet essai réussi |
| Moteur natif | `moteur-natif.yml` | appelé par `build.yml` | compilation de libtorrent et d'i2pd pour 4 cibles ; liaisons SWIG à jour ; job « Décodeurs » : FFmpeg, dav1d et leurs enveloppes JNI pour les 3 cibles Android, dans l'environnement figé, avec la taille des bibliothèques dans le résumé |
| Origines et confidentialité | `origines.yml` | push sur `main`, PR, file de fusion, à la main ; liens chaque lundi | identifiants et dépendances documentés (familles d'ORIGINES dans `docs/origines/`, rangées par ordre alphabétique), versions minimales forcées de `PROJETS.md` égales à celles du build, aucune fonction de Java absente d'Android 9 dans les moteurs (`verifier-api-android.py`, Android Lint ne lit pas les modules purement JVM), correctifs, ADR et extensions de protocole documentés, version anglaise de chaque document, liens internes valides, réglages à jour, rien de privé dans la documentation, aucune suppression récursive qui suive un lien ou puisse devenir « / » (`verifier-suppressions.py`) ; fichiers de la communauté (`verifier-communaute.py` : README, modèle de PR, formulaires, chaque robot décrit ici, index de docs/, traduction, OpenSSF) |
| Parité de la version optimisée | `parite-optimisee.yml` | push sur `main`, PR prête, à la main | version optimisée (R8, non débogable) parcourue comme un utilisateur sur Android 9 et 17, puis le singe ; échoue aussi sur toute erreur de classe, de méthode, de champ, de sérialisation ou JNI que l'appli a rattrapée sans planter (`erreurs-r8.py`, exceptions expliquées dans `.github/parite-erreurs-connues.txt`) ; compte pour la bascule de l'APK publié (PF-A15) |
| Performances | `performances.yml` | push sur `main`, file de fusion, PR prête, chaque lundi | version optimisée (R8) sur émulateur Android 16 : profil de démarrage, démarrage à froid avec et sans profil, fluidité, mémoire ; comparaison avec `main`, avertissement au-delà de 25 %, jamais bloquant ; la référence (main) est mesurée juste après sur le même émulateur (PF-H9) : toutes les mesures sur `main`, seulement les mesures suspectes sur une PR et dans la file de fusion ; le lundi, la référence est le commit du lundi précédent, toutes les mesures (#368) ; bancs de vitesse BitTorrent et eMule contre de fausses sources, bloquants : une baisse sous `config/vitesse.txt`, confirmée par une seconde mesure, est refusée (VT-M4) |
| Tableaux publics et site | `publier-tableaux.yml` | appelé par l'interopérabilité, les performances et la compilation reproductible ; push sur `main` (docs, site) ; chaque heure si quelque chose a changé ; à la main | seul robot qui publie sur GitHub Pages : tableaux puis site du projet, publication bloquée si un contrôle échoue |
| Publier la version finale | `publier-version.yml` | à la main, par le propriétaire du dépôt seulement | ne compile rien : prend une pré-version déjà essayée (`vX.Y.Z-build.NNNNN`, sans « -alpha »), contrôle ses fichiers, empreintes, signature, attestations, numéro de version, la présence de la version optimisée et tous les robots lancés par son arrivée sur `main`, puis la marque « Latest » ; sans la version recopiée dans « confirmer », c'est un essai et rien n'est publié. Une fusion pendant que les robots tournent en coupe la plupart : laisser `main` au repos jusqu'à leur fin (environ 2 h), ou relancer par « Re-run » l'exécution coupée ; un lancement manuel ne compte pas |
| Qualité du code | `qualite.yml` | push sur `main`, file de fusion, PR prête, à la main | Detekt avec les règles ktlint (seuls les nouveaux défauts échouent, ligne de base `config/detekt/baseline.xml`), couverture des tests par Kover module par module (mêmes parties que les tests, relevés fusionnés), pages mémoire de 16 Ko des bibliothèques natives de l'APK |
| Relais des rapports | `relais.yml` | PR qui touchent `relais/` | tests du Worker ; déploiement sur `main` quand les secrets existent |
| Relance des robots | `relance.yml` | fin d'un robot de sa liste (compilation, tests sur Android, parité, performances, qualité, lint, CodeQL, audit de l'APK, fuzzing, sécurité de la CI, dépendances, Scorecard, origines, données personnelles, eMuleAI, relais, veille DHT, releases, banc RS) | relance seulement les jobs tombés pour une panne d'infrastructure (machine de GitHub perdue, coupure réseau, Maven Central saturé, émulateur qui ne démarre jamais), deux fois au plus ; un vrai échec (test, compilation, constat d'un outil) n'est jamais relancé et reste rouge ; un arrêt natif (messages de la glibc comme « malloc(): » ou « double free », SIGSEGV, SIGABRT, codes de sortie 132 à 134, 136 et 139, sanitizers, ctest, Rust, plantage de la JVM) est toujours un vrai échec, même si le journal montre aussi une coupure réseau ; le script recopié dans le journal n'est pas lu, et dans les journaux système de l'émulateur (logcat) seul un plantage qui nomme l'appli compte, aucun signe de panne n'y est lu (`test_relance_plantages.py`) ; les journaux sont lus par `journal_job` (`.github/scripts/journal-job.sh`), qui marche avec toutes les versions de gh, y compris celles qui refusent un journal contenant des séquences de terminal |
| Notes et ordre des releases | `releases.yml` | PR, file de fusion, push sur `main` (notes, script), chaque jour, à la main | tests de `releases.py`, essai à blanc ; sur `main`, remet les releases dans l'ordre et écrit leurs notes complètes FR et EN ; avertit si une nouveauté n'a pas sa traduction anglaise |
| Relevé des pages de sites | `releve-sites.yml` | à la main, PR qui touchent sa liste ou son script | relève une fois de vraies pages des sites publics à lire (une demande à la fois, trois secondes d'écart, aucun défi contourné) pour écrire et tester les lecteurs de l'appli (RS-151 à RS-156, RS-160) ; pages dans l'artefact de l'exécution, rien de publié |
| Compilations reproductibles | `reproductibilite.yml` | chaque dimanche, à la main, fin de « Compilation et tests », PR prête qui touche la compilation | double compilation dans des conditions différentes comparée fichier par fichier ; chaque release recompilée par `scripts/verifier-reproductible.sh` et comparée au bit près ; tableau public ; en cas d'écart d'un dex, `diagnostic-dex.py` nomme les classes qui changent (dexdump, décalages retirés) et compare les `mapping.txt` de R8 des deux passes (#332) |
| Scorecard | `scorecard.yml` | push sur `main`, chaque lundi | pratiques de sécurité du dépôt (OpenSSF) |
| Tests des scripts | `scripts-python.yml` | push et PR qui touchent `.github/scripts/`, la compilation reproductible, les extensions Python, les workflows ou le site | tests Python des scripts des tableaux, du site, de la vitrine, du même JDK dans tous les workflows, des extensions Python |
| Sécurité de la CI | `securite-ci.yml` | push sur `main`, PR, file de fusion, chaque lundi, à la main | actionlint (erreurs des workflows et de leurs scripts shell), zizmor (failles des workflows), Gitleaks (secrets écrits par erreur, historique compris) |
| Site du projet | `site.yml` | PR qui touchent `docs/`, `site/`, le générateur ou ses contrôles | site produit comme en ligne, contrôles (liens, CSP, langues, poids, confidentialité, données personnelles), captures clair, sombre et mobile ; rien n'est publié (voir [SITE.md](SITE.md)) |
| Sites publics | `sites-publics.yml` | chaque lundi, à la main, PR qui touchent son script ou ce robot (tests seulement) | essaie chaque site public de recherche de la liste de Prowlarr (trois demandes au plus), publie sites-publics.json sur la branche donnees-sites (sites conseillés, fausses copies, RS-159, RS-162, RS-164), ouvre un ticket si un site conseillé meurt ; donne la part des textes des sites en français et ceux des sites publics qui en manquent (RS-206, RS-207) |
| Tests sur Android | `tests-android.yml` | push sur `main`, file de fusion, PR prête (brouillon : sauté), à la main | appli installée et manipulée sur émulateurs Android 9 (API 28) et 17 (API 37) en mode avion, téléphone mis en français (`attendre-android.sh`) : onglets, rotation, liens venus d'une autre appli, fuite de l'écran principal, singe (milliers de gestes au hasard), captures clair et sombre (TestStorage) ; série bloquée : `etape-bloquee.py` dit si l'installation, le lancement ou les tests attendaient, piles de Gradle dans l'artefact ; installation perdue par adb (la machine attend « adb install », l'émulateur n'installe rien) : adb relancé et seconde série, avertissement si elle passe (#401) |
| Tests instables signalés | `tests-instables.yml` | fin de chaque robot qui lance les tests de net-bittorrent ou net-ed2k (compilation, qualité, performances, interopérabilité, eMuleAI, banc RS), sur main, la nuit et dans la file de fusion ; sur une PR, c'est le verdict final (`verdict.yml`) qui fait ce signalement | commentaire sur le ticket de chaque test instable connu retombé (voir « Tests instables connus »), ticket rouvert s'il était fermé |
| Veille des bases de médias | `veille-bases-medias.yml` | chaque nuit, à la main, PR qui touchent la recherche d'œuvres | chaque base sans clé (TVmaze, AniList, Kitsu, Jikan, MusicBrainz, Open Library, Wikidata…) interrogée pour de vrai et sa réponse lue par le code de l'appli ; un ticket à la fois, fermé quand tout répond |
| Veille nœuds DHT | `veille-dht-amorcage.yml` | chaque lundi, file de fusion, à la main, PR qui touchent la liste ou le script | chaque nœud d'amorçage de la DHT (`BtSettings.DHT_ROUTERS`) résolu et pingé (BEP 5) ; ticket si un nœud ne répond plus ; sur une PR, auto-test hors réseau seulement |
| Veille réamorçage I2P | `veille-i2p-reamorcage.yml` | chaque mardi, file de fusion, à la main, PR qui touchent le robot, son script ou la version d'i2pd | liste de réamorçage d'i2pd (version épinglée) comparée à celle du client I2P officiel, chaque serveur essayé comme un routeur (IP-9) ; ticket si un serveur du client officiel absent d'i2pd répond ; sur une PR, auto-test hors réseau seulement |
| Veille des listes de trackers | `veille-listes-trackers.yml` | chaque mercredi ; auto-test sur les PR qui touchent ce robot | cherche sur GitHub les listes de trackers publics que le catalogue ne lit pas (cahier BD-20), compte par liste les trackers inconnus du catalogue et ceux qui répondent (connexion UDP, annonce HTTP retirée aussitôt, jamais vers une adresse privée ; 200 sondes et 12 min au plus), écarte d'office une liste qui contient des trackers privés sans recopier ses adresses ; ticket « ci » seulement quand une liste apporte des trackers vivants, l'ajout reste relu |
| Veille moteur natif | `veille-natif.yml` | chaque jour | ticket si libtorrent, Boost, OpenSSL, SWIG, le NDK, i2pd ou UnRAR ont une nouvelle version, si libtorrent4j a de nouveaux commits, si une image Docker des robots et des tests (MobSF, eMuleAI, actionlint, Gitleaks) a une nouvelle version, si les décodeurs du lecteur (FFmpeg, dav1d, cpu_features), le moteur des tunnels (ipv8-rust-tunnels), Rust, rustup, Tribler ou BiglyBT des tests d'interop ont une nouvelle version, si les décodeurs Media3 sont décalés de l'appli, si le JDK de l'environnement figé est plus vieux que celui de la CI, ou si la base RustSec signale un paquet de `native/tunnels/Cargo.lock` (faille ou paquet abandonné ; `audit_rustsec.py`), si une caisse Rust choisie par nous (`native/tunnels/Cargo.toml`, `native/bencode/Cargo.toml`) a une nouvelle version (`veille_caisses.py`), ou si Rust diffère entre `rust-toolchain.toml` et l'environnement figé |
| Veille des réseaux | `veille-reseaux.yml` | chaque lundi ; auto-test sur les PR qui touchent ce robot | rapport dans un seul ticket « ci » tenu ouvert (cahier RS-39), en lecture seule et au rythme d'un client : taille estimée de la DHT et part des nœuds IPv6 annoncés (BEP 32), poignée de main de chaque tracker WebTorrent de l'appli et ceux de la liste communautaire qui manquent, dernière version de Tribler, BEP publiés absents de `.github/veille/beps-connus.txt`, réponse du serveur STUN de l'appli et de ses serveurs de repli (BD-7) ; le premier lundi du mois, fichiers publiés de MagnetDB comparés à `.github/veille/magnetdb-connu.txt` (RS-106) |
| Veille SDK Android | `veille-sdk.yml` | chaque jour | ticket si une plateforme Android plus récente est publiée, si le NDK ou le CMake de l'extension RAR ont une version plus récente, ou si un JDK LTS plus récent que celui de la CI sort |
| Veille sources eMule | `veille-sources-emule.yml` | chaque lundi | ticket si une liste de serveurs, un nodes.dat ou le filtre IP ne répond plus |
| Veille trackers privés | `veille-trackers-prives.yml` | chaque lundi | ticket (nombres seulement) si la liste des trackers privés de Prowlarr a changé |
| Verdict des robots | `verdict.yml` | fin de chaque robot d'une PR ou de la file de fusion | statut unique « Tous les robots » : vert seulement quand tous les robots du commit sont verts, tests lourds compris ; relit la liste des exécutions tant que l'API ne montre pas fini le robot qui l'a déclenché (cinq lectures au plus, sinon échec visible sans statut posé) ; sur la limite d'appels du dépôt (1 000 par heure pour tous les robots), attend son renouvellement au lieu d'échouer (15 min au plus) ; attend la décision de `relance.yml` avant de déclarer un échec (seulement pour un échec « failure », le seul que `relance.yml` relance : une exécution annulée est un échec tout de suite, sans garder une machine 10 min ; sauf si elle a été annulée avant de lancer le moindre pas et qu'une exécution du même robot sur le même commit, lancée au plus tôt en même temps, a réussi : deux événements à la même seconde, dont le groupe de concurrence annule le premier entré, PR 310 ; jamais pour un robot lourd, jamais par un succès plus ancien, jamais pour une exécution arrêtée en cours de route) ; la fin d'un robot entièrement sauté (brouillon) ne relance pas de verdict. Une PR dont « Qualité du code » a été testé avant un changement des règles de Detekt sur main (`config/detekt/`, version dans `libs.versions.toml`) passe « à retester » et reçoit un commentaire qui dit de reprendre main ; un push sur main qui change ces règles revoit toutes les PR ouvertes. Sur une PR, il tient aussi à jour un seul commentaire « Robots en échec » (`resume-echecs.py`) : chaque robot et job rouge, ses premières lignes d'erreur et annotations, puis « Tous les robots sont verts » une fois réglé (le dernier résumé reste replié dessous) ; « à retester » laisse ce résumé tel quel. Tout robot qui tourne sur une PR doit figurer sous `workflow_run.workflows` de `verdict.yml`, sinon sa fin ne recalcule pas le verdict (contrôlé par `test_verdict.py`). Si un verdict reste en attente alors que tout est vert : relancer la dernière exécution « Verdict des robots » de la tête, ce qui ne relance aucun test |
| Vitrine du site | `vitrine.yml` | le 1er de chaque mois, à la main, PR qui touchent la vitrine | captures de l'appli en clair et en sombre et vidéo du parcours sur un émulateur Android 17, réduites, compressées, sous-titrées FR et EN, contrôlées (poids, formats) ; gardées dans la branche `tableaux`, puis site republié ; rien n'est publié depuis une PR (voir [SITE.md](SITE.md#vitrine--captures-et-vidéo)) |

### Avant une fusion

Une PR fusionne quand le statut « Tous les robots » est vert sur sa tête et que sa relecture est
corrigée. La file de fusion de GitHub n'est pas active : GitHub la réserve aux dépôts d'une
organisation, et celui-ci est personnel. Les workflows gardent leur déclencheur `merge_group`, sans
effet aujourd'hui, pour le jour où elle serait possible ; « file de fusion » dans le tableau
ci-dessus parle de ce déclencheur.

Conséquence : une PR est testée contre `main` tel qu'il était à son dernier envoi. Tous les robots
de `main` repassent donc après chaque fusion, et une version finale n'est acceptée que s'ils sont
verts sur son propre commit (`publier-version.yml`).

Une PR venue d'un fork n'a aucun secret du dépôt. Le mainteneur relit tout son code avant de la
fusionner, jamais d'auto-fusion.

### Tests instables connus

Le greffon test-retry relance un test en échec (2 fois au plus, pour le diagnostic). Un test qui ne
réussit qu'à la relance est un échec intermittent : la tâche de tests échoue, comme avant. Une seule
exception, pour ne plus bloquer toutes les PR sur un défaut déjà suivi :

- un test inscrit dans `config/tests-instables.txt`, avec le ticket qui suit sa cause, qui échoue
  **une** fois puis réussit à sa relance unique ne fait pas échouer la tâche ;
- cette rechute est toujours signalée, quel que soit le robot : message dans le journal de Gradle,
  annotation « Test instable connu » dans le job et la PR (une par tâche de tests), puis commentaire
  sur le ticket par `tests-instables.yml`, ou, sur une PR, par le job de verdict, sans machine de plus
  (l'exécution qui l'a déclenché, puis toutes celles du commit au verdict final) (une fois par job ; ticket rouvert s'il était fermé ; rien
  n'est lancé après un robot entièrement sauté, qui n'a lancé aucun test). Pour
  une PR venue d'un fork, l'annotation reste, sans commentaire ni réouverture du ticket. GitHub ne
  garde que 10 avertissements par étape : un job qui les atteint fait échouer le signalement, pour
  qu'une rechute perdue se voie. Pour ne pas l'atteindre sans raison, la comparaison
  des Performances (`comparer-mesures.py`) donne une annotation par écart jusqu'à 5 écarts ;
  au-delà, 4 annotations seules et une cinquième qui cite tous les autres (tous restent aussi
  dans le tableau du résumé). De même, `r8-retrait.py` (job « Version optimisée (R8) ») ne donne
  qu'une annotation : celle de la classe, ou une seule qui cite toutes les classes. Les tests
  Python des robots tournent dans `sans-commandes.sh` : les « ::warning:: » et « ::error:: » qu'ils
  impriment pour vérifier les scripts ne deviennent jamais de vraies annotations (contrôlé par
  `test_sans_commandes.py`). Une PR du dépôt peut imprimer elle-même une telle annotation : au
  pire un commentaire de trop sur un ticket de la liste de main, jamais une acceptation de test ;
- deux échecs avant la réussite, un test non inscrit, un échec d'une méthode de cycle de vie
  (`@BeforeClass`…) rattrapé par la relance de la classe, ou un rapport JUnit illisible : la tâche
  échoue, comme avant.

Le contrôle est fait à la fin de chaque tâche de tests par `.github/scripts/tests-instables.py`
(lancé par `build.gradle.kts`, à la racine) d'après les rapports JUnit, qui doivent rester actifs et
séparés par essai (`mergeReruns` refusé). Sans `python3` sur la machine (sous Windows, il s'appelle
souvent `python` : mode strict aussi) ou sans le script, rien ne change : chaque test qui ne
réussit qu'à la relance fait échouer la tâche. Un nom de test qui contient une espace (fonction
Kotlin entre accents graves) ne peut pas être inscrit : il reste strict. Une
ligne de la liste se retire dès que la cause est corrigée : le test redevient strict. Inscrire un
test demande un ticket ouvert qui cherche la cause, jamais une raison du type « instable ».

### Tests en parties

Mesure du 2 janv. 2027 sur 7 PR prêtes : le contrôle complet durait environ 1 h 30, dont 76 min
pour une seule étape de « Compilation et tests ». Les tests eD2k contre aMule (42 min) puis les
tests BitTorrent (31 min) y passaient l'un après l'autre, exprès : aMule cale quand la machine est
chargée. « Couverture des tests » refaisait les mêmes tests dans le même ordre (73 à 78 min).

Depuis, ces deux modules tournent en parties, chacune seule sur sa machine : 3 parts pour
`net-ed2k`, 2 pour `net-bittorrent` (jobs `tests-parties` de `build.yml` et `couverture-parties` de
`qualite.yml`). Rien n'est retiré ni allégé :

- `-Ppartie=:module:i/n` (`build.gradle.kts`) ne garde, dans ce module, que les classes de test
  dont le nom de la classe englobante tombe dans la part `i` (CRC32 du nom, reste de la division
  par `n`). Chaque classe tombe dans une seule part, toujours la même ; ses classes internes la
  suivent. Chaque part écrit `build/parties/<tâche>.txt` : classes vues (`=`) et gardées (`+`).
- `.github/scripts/verifier-parties.py` (jobs « Tests en parties, complets » et « Couverture des
  tests ») échoue si une part manque ou a échoué, si les parts n'ont pas vu les mêmes classes, ou
  si une classe n'a pas tourné exactement une fois.
- `.github/scripts/tests/test_parties_workflows.py` refuse une part oubliée dans une matrice, un
  `--attendus` différent ou un module en parties encore lancé par le job des autres modules.
- Toutes les parts ont le même environnement que le job build (`.github/actions/env-tests` :
  NDK, aMule, tampons de socket, i2psnark, BiglyBT, qbittorrent-api).
- Couverture : chaque part dépose ses relevés binaires de Kover ; `fusion-couverture.py` les
  fusionne avec `kover-cli` (même version que le greffon, empreinte contrôlée), puis le rapport
  est fait sans relancer les tests, avec les réglages Kover du projet.
- La release de `main` attend aussi « Tests en parties, complets ».

Ajouter une part : une ligne dans les deux matrices et le nombre dans les deux `--attendus` ;
le test des robots vérifie que tout concorde.

### Robots lourds seulement sur les PR prêtes

Choix du mainteneur (22 déc. 2026) : sur une PR en **brouillon**, seuls les robots légers tournent
(origines, confidentialité, Android Lint, scripts Python, sécurité CI, site…). Les robots lourds
sautent tous leurs jobs : Compilation et tests, Tests sur Android, Qualité du code, Performances,
CodeQL, Parité de la version optimisée, Interopérabilité, Interopérabilité eMuleAI, Compilations
reproductibles, Mesures des sources (banc RS), Audit de l'APK, Fuzzing. Ils se lancent quand la PR passe en **prête**
(`ready_for_review`), puis à chaque nouveau commit, comme avant. La liste exacte est lue dans les
workflows : est lourd tout robot dont les jobs portent la garde
`github.event_name != 'pull_request' || !github.event.pull_request.draft` (un test vérifie que
chaque job en a une et que le robot écoute `ready_for_review`).

Rien n'est perdu avant une fusion : « Tous les robots » reste **en attente** (« PR en brouillon :
robots lourds lancés au passage en prête ») tant que la PR est en brouillon, même si tout le reste
est vert. Une fois la PR prête, une exécution « skipped » d'un robot lourd datant du brouillon ne
compte pas comme verte : le verdict attend sa nouvelle exécution complète. Un état brouillon
illisible laisse aussi le verdict en attente, jamais vert. La file de fusion, les pushes sur main
et les exécutions planifiées ne sont pas concernés. Pour un fil : vérifier en local pendant le
brouillon (`python3 scripts/verifier-local.py`), puis passer la PR en prête pour la suite complète.

Deux cas restent « en attente » sans se débloquer seuls. (1) Une branche ouverte avant ce
changement garde ses anciens workflows, qui n'écoutent pas `ready_for_review` : la passer en prête
ne relance rien ; reprendre main dans la branche (ou pousser un commit) avant ou après. (2) Relancer
à la main une exécution « skipped » ne sert à rien : la relance reprend l'événement d'origine, où la
PR était en brouillon, et saute de nouveau ; repasser la PR en brouillon puis en prête, ou pousser
un commit.

Un commit poussé en brouillon juste avant le passage en prête (PR 216 : 4 s d'écart) crée, pour le
même commit et parfois à la même seconde, une exécution sautée et une vraie. Les robots lourds
mettent donc une PR en brouillon dans un groupe de concurrence à part (suffixe `brouillon` /
`pret`) : une exécution sautée n'annule jamais celle d'une PR prête, et une PR prête annule
toujours sa propre exécution périmée (repassée en brouillon, son exécution en cours va au bout ou
est annulée au passage suivant en prête : du temps de machine seulement, jamais un faux vert). Le verdict, lui, classe une exécution sautée après toute
exécution réelle du même robot, puis par date et, à date égale, par numéro d'exécution. Sur une PR
ouverte avant ce correctif, le contournement reste valable : repasser en brouillon, puis en prête.

Chaque robot lancé sur les PR annule son exécution précédente de la même PR quand un nouveau
commit arrive, pour ne pas garder une machine de la file pour une tête périmée. Une exécution
nocturne (planifiée) n'est jamais annulée par un envoi sur main : elle a son propre groupe. Le test
`.github/scripts/tests/test_concurrence_pr.py` échoue si un robot de PR n'a pas cette annulation,
ou si un envoi sur main peut annuler une exécution nocturne.

La compilation de main (`build.yml`) n'est jamais annulée par une fusion suivante : elle va jusqu'à
la publication de sa release. Les fusions arrivées pendant ce temps attendent, et GitHub ne garde en
attente que la plus récente, qui compile tout d'un coup. Les numéros de build et l'ordre des
releases restent croissants (sauf si l'on relance à la main une ancienne exécution de main : elle garde son ancien numéro). Le même test vérifie ce réglage.

### Verdict « en attente » après la fin du dernier robot

« Tous les robots » se recalcule à la fin de chaque robot, mais ce calcul est lui-même un job qui
attend une machine libre. Le compte a 40 machines en tout pour le dépôt (38 jobs en même temps mesurés le 24 déc. 2026) : quand la file est
pleine (64 exécutions en attente le 22 déc. 2026), le dernier calcul attend son tour comme les
autres, de quelques minutes à plus d'une demi-heure (17 min pour la PR 161). Le statut affiche alors
encore l'avant-dernier état (« 1 robot(s) en cours : … ») alors que ce robot est fini. Rien n'est
perdu : le calcul en attente lit l'état au moment où il démarre et pose le bon verdict. Relancer un
robot pour « débloquer » ne fait qu'ajouter des jobs à la file ; il suffit d'attendre.

### Test figé : piles et blocage connu de libtorrent

Les tests unitaires de `build.yml` et `qualite.yml` passent par `.github/scripts/veille-tests.sh`.
Passé 85 min, puis toutes les 10 min, il écrit dans le journal les piles Java (`jstack`) et
natives (`gdb`) de chaque processus de test. Ce relevé fige les tests une dizaine de secondes :
son délai doit rester au-dessus de la durée normale (62 à 68 min), à relever si elle augmente. Les piles natives sont
lisibles (fonctions et lignes de libtorrent) grâce aux symboles de l'artefact
`symboles-linux-x86_64` du moteur natif, retrouvés par leur identifiant de construction.

Un seul cas est arrêté plus tôt : un fil de test bloqué depuis 10 min dans la fermeture d'une
session libtorrent (`delete_session`), blocage connu dont la cause est recherchée dans le
[ticket #112](https://github.com/Lillite/Partage-P2P-Android/issues/112). Ses piles sont écrites,
l'erreur est annoncée (journal, annotation, résumé du job), puis le processus de test est arrêté :
le job échoue tout de suite au lieu de rester figé jusqu'à son délai de 90 min. Rien n'est masqué
ni relancé en silence ; une fermeture normale prend moins d'une seconde. Avant l'arrêt, gdb lit
aussi, sans rien exécuter dans le processus, l'état interne de chaque session
(`.github/scripts/etat-libtorrent.py`) : sockets uTP restantes (état, bloquées en écriture,
encore attachées), pairs « morts-vivants », requêtes de tracker et sockets UDP en attente
d'écriture, c'est-à-dire tout ce que libtorrent attend avant de finir son arrêt. Il liste enfin
le travail Asio encore en attente sur le contexte de chaque session : chaque opération de socket
(avec la cible de son descripteur dans `/proc`), chaque minuteur et chaque rappel prêt, désignés
par le type exact de l'opération, puis le travail sans opération (gardes des fils disque et des
connexions de pairs encore en vie). Le fil réseau ne s'arrête que lorsque cette liste est vide.
Cet état est lu à la première attache de gdb, avant les piles : attacher un débogueur interrompt
les appels système en cours et a déjà suffi, une fois, à débloquer la fermeture (le fil réseau
n'attendait plus qu'un réveil). Si la fermeture se termine dans les 20 s qui suivent, le
processus de test n'est pas arrêté et les tests continuent, mais l'étape échoue quand même, avec
ce constat. De même, une fermeture vue deux relevés de suite (une minute ou plus) puis terminée
est signalée en erreur : un relevé périodique peut l'avoir débloquée.

### Contrôles de documentation (à lancer avant une PR)

```sh
python3 -m unittest discover -s .github/scripts -p "test_*.py"
python3 .github/scripts/verifier-origines.py
python3 .github/scripts/verifier-confidentialite.py
python3 .github/scripts/reglages.py            # --ecrire pour régénérer docs/REGLAGES.md
python3 .github/scripts/verifier-api-android.py
python3 .github/scripts/textes-en-dur.py       # --detail pour la liste, --ecrire pour baisser le cliquet
```

Le robot « aucun texte en dur » (LG-10) compte, fichier par fichier, les textes d'écran encore
écrits en dur dans `app/src/main/kotlin` et les compare à `config/textes-en-dur.txt`. Un texte
ajouté en dur le fait échouer : il va dans `res/values*/strings_<zone>.xml` et s'affiche par
`appText` ou `stringResource`. Le cliquet ne fait que baisser.

Le contrôle de confidentialité refuse aussi les noms de personnes listés dans la variable
`PARTAGE_NOMS_PRIVES` (secret facultatif du dépôt en CI) ; ces noms ne sont jamais écrits dans le
dépôt, pas même sous forme d'empreinte, car un nom haché se retrouve par dictionnaire.

### Lire un diagnostic complet de l'appli

`lire-journal.py` lit un diagnostic créé par l'appli (`.txt` ou `.txt.gz`, même d'un gigaoctet) et
classe ce qu'il y trouve : plantages et arrêts, mémoire, lenteurs, coupures, opérations jamais finies,
batterie et stockage, erreurs, répétitions. Il travaille sur l'ordinateur, sans rien envoyer.

```bash
python3 -I .github/scripts/lire-journal.py diagnostic.txt.gz --resume resume.json > rapport.md
python3 -I .github/scripts/lire-journal.py nouveau.txt.gz --avant resume.json     # nouveau, en hausse, disparu
python3 -I .github/scripts/lire-journal.py diagnostic.txt.gz --depuis-build 2699  # avant et après un build
```

Noms, sites et adresses sont masqués au mieux. Le rapport et le résumé décrivent quand même l'usage
d'une personne : ils ne vont jamais dans le dépôt, une PR ou un ticket. Les tests n'utilisent que des
journaux inventés. Le script ne voit pas ce que l'appli n'écrit pas : une cause, un affichage faux.

### Empreintes des bibliothèques

`gradle/verification-metadata.xml` porte l'empreinte SHA-256 de chaque bibliothèque et de chaque plugin
téléchargés par Gradle ; un fichier absent de la liste ou différent arrête la compilation (« Dependency
verification failed »). Après un changement de version, lancer `scripts/empreintes.sh` (`rapide` suffit
sauf pour le plugin Android, Detekt et Kover, qui téléchargent leurs outils en route), relire les lignes ajoutées et les joindre à la même PR. Sur une PR de
Dependabot qui touche Gradle, `dependances.yml` prépare le fichier et le joint en artefact
(`empreintes-gradle`) : il reste à le pousser sur la branche de la PR, qui fusionne ensuite comme avant.

### Dependabot

`.github/dependabot.yml` : dépendances Gradle et actions GitHub chaque jour (délai de prudence de 3 jours, sécurité immédiate). Les
composants natifs (libtorrent, Boost, OpenSSL, i2pd, NDK, SWIG, UnRAR, décodeurs, Rust et ses paquets) ne sont pas visibles par
Dependabot : la veille du moteur natif les surveille. Dependabot suit aussi Playwright des captures du site et des tests de
l'interface web, et les correctifs du JDK de l'environnement figé (`reproductible/Dockerfile`, jamais fusionnés seuls) ; le passage à un autre JDK
passe par un ticket de la veille, car il change l'APK publié. Les paquets Python des tests Tribler restent figés sur le
Tribler testé.
