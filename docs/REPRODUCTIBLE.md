# Compilations reproductibles

*English: [REPRODUCTIBLE.en.md](REPRODUCTIBLE.en.md).*

N'importe qui peut recompiler un APK publié de Partage P2P et obtenir **les mêmes octets**, signature mise à part. C'est la preuve que l'APK vient bien du code public, sans rien d'ajouté.

## Vérifier soi-même (une commande)

Il faut Linux (ou WSL2, ou macOS avec Docker), Docker, git, curl, python3 et unzip, environ 25 Go de disque et 1 à 3 heures (le moteur natif est recompilé pour les trois familles de processeurs).

```sh
git clone https://github.com/Lillite/Partage-P2P-Android
cd Partage-P2P-Android
scripts/verifier-reproductible.sh v1.0.0-alpha1-build.00500   # l'étiquette d'une release
```

Le script télécharge la release et son **kit de reproduction** (`PartageP2P-<étiquette>-reproduction.zip`), reprend le code exact du commit, recompile tout dans l'environnement figé de ce commit, puis compare chaque APK de deux façons :

1. `.github/scripts/comparer-apk.py` : entrée par entrée (ordre, noms, compression, dates, alignement, contenu), signature exclue, chaque différence nommée ;
2. [`apksigcopier compare`](https://github.com/obfusk/apksigcopier) : la signature publiée est copiée sur l'APK recompilé, puis `apksigner` vérifie le résultat. S'il passe, les deux APK sont identiques au bit près hors signature.

Il affiche `REPRODUCTIBLE` (code 0) ou les différences (code 1). En cas d'écart, `diffoscope` donne le détail.

## Ce qui est figé

| Élément | Comment |
|---|---|
| JDK | Temurin version 25.0.5.1+2, image Docker épinglée par son empreinte (`reproductible/Dockerfile`) |
| Paquets Ubuntu | figés à une date par snapshot.ubuntu.com (chaque fichier redemandé jusqu'à 10 fois) |
| Outils en ligne de commande d'Android | version fixe, vérifiée par sha256 |
| Gradle | version du wrapper, distribution vérifiée par sa somme sha256 |
| Bibliothèques Java/Kotlin | versions exactes de `gradle/libs.versions.toml` |
| Outils Android | NDK, CMake : versions exactes du projet, installées dans l'environnement ; plateforme et build-tools fixés par AGP |
| Moteur natif (libtorrent, Boost, OpenSSL, i2pd) | sources vérifiées par sha256 ou commit (`native/versions.properties`), NDK r30 vérifié par sha256, chemins effacés (`-ffile-prefix-map`), date fixe (`source_date_epoch`), fuseau UTC, langue C |
| Décodeurs du lecteur (FFmpeg, dav1d, cpu_features, enveloppes JNI de Media3) | `native/build-decodeurs.sh` dans le même environnement : commits vérifiés (`native/decodeurs/versions.properties`), même NDK, mêmes chemins effacés, même date fixe ; Meson et NASM viennent des paquets Ubuntu figés |
| Chemin du dépôt | toujours monté sur `/src` dans l'environnement : le dossier de la machine ne compte pas |
| Ordre des fichiers d'un dossier | toujours trié par nom dans l'environnement (`reproductible/tri-dossiers.c`, chargé par `LD_PRELOAD` : le JDK, donc Gradle, AGP et R8, ainsi que Python, Rust, CMake, make et ls) : l'ordre rendu par le système de fichiers change d'une machine à l'autre, et les règles R8 d'une même bibliothèque arrivaient alors dans un autre ordre (#332) |

La CI publie ses APK depuis ce même environnement (`reproductible/compiler.sh`, appelé par `build.yml` et `moteur-natif.yml`).

## Ce qui vient du kit

Quelques entrées changent d'une compilation à l'autre et sont donc publiées avec chaque release, dans le kit : le numéro de build (versionCode), l'adresse du relais des rapports de bug, le catalogue des trackers publics du jour, `server.met` et `nodes.dat` du jour, et le profil de démarrage de la version optimisée (`baseline-prof.txt`, `startup-prof.txt`, produits par les mesures de main). Le manifeste du kit donne aussi les empreintes sha256 des APK avant leur signature par la clé de l'appli (celles des APK publiés sont sur la page de la release), des bibliothèques natives et de chaque entrée. Le script de vérification n'accepte du kit que ces cinq fichiers d'entrée, chacun avec l'empreinte notée dans le manifeste, et n'exécute jamais rien qui vienne de la release : il compare avec ses propres scripts. Il sort avec 0 si tout est identique, 1 si un APK diffère (selon l'une ou l'autre comparaison), 2 en cas d'erreur technique (réseau, compilation, aucun APK reconnu).

Depuis la bascule du cahier PF (PF-A15), l'APK publié sous les noms habituels est la version optimisée (R8), et l'APK de débogage est publié à côté en « -debug.apk ». Les deux sont compilés dans l'environnement figé et recompilés au bit près par `scripts/verifier-reproductible.sh` ; le profil de démarrage entré dans la version optimisée fait partie du kit. Une release d'avant la bascule (aucun APK « -release » dans son kit) est vérifiée comme avant, avec l'APK de débogage sous les noms habituels.

## Contrôles automatiques

`.github/workflows/reproductibilite.yml` :

- après chaque release, il la recompile avec `scripts/verifier-reproductible.sh` et la compare (résultat dans le [tableau public](https://lillite.github.io/Partage-P2P-Android/reproductible/) et le badge du README, ticket si elle n'est pas reproductible). Quand la version optimisée diffère, le journal dit quelles classes des dex changent et compare les noms raccourcis choisis par R8 avec le `mapping.txt` de la compilation publiée quand il est disponible (artefact gardé 90 jours ; option `--mapping-publie` du script ; ticket #366). Ce diagnostic ne change pas le verdict ;
- chaque semaine et sur les PR qui touchent la compilation, il compile tout deux fois (Ubuntu 24.04 puis 26.04, autre dossier, autre utilisateur, autre masque de droits, 2 cœurs au lieu de tous) et compare tous les fichiers ;
- il vérifie la somme de la distribution Gradle.

## Limites connues

- Les releases publiées avant la mise en place (sans kit de reproduction) ne sont pas vérifiables.
- La plateforme Android et les build-tools sont choisis par AGP à leur version exacte ; Google ne republie pas une révision déjà publiée, mais ce n'est pas contrôlé par une somme.

## F-Droid

Ce travail est la base d'une publication sur F-Droid avec **notre** signature (« reproducible builds » de F-Droid) : F-Droid recompile, compare avec notre APK signé et publie le nôtre s'il est identique. Métadonnées à prévoir :

- `Binaries: https://github.com/Lillite/Partage-P2P-Android/releases/download/v%v/PartageP2P-v%v-universal.apk`
- `AllowedAPKSigningKeys: 5012b4b564f33967b6c95bf48a1a2330c26532cdedd60b42667714d6d2eb2cc1` (empreinte SHA-256 de notre certificat)
- les entrées du kit (numéro de build, catalogue, listes eMule) à figer dans la recette F-Droid ; la mise à jour intégrée se coupe avec `-PsansMiseAJour`.
