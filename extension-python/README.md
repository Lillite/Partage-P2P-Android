# Extension Python de Partage P2P

Petite appli Android séparée qui fait tourner les **extensions de recherche de qBittorrent** (les fichiers `.py` du dépôt officiel `qbittorrent/search-plugins` et ceux de la page communautaire) pour la recherche BitTorrent de Partage P2P. Elle embarque **Python 3.15** grâce à **Chaquopy 17.2.0**.

## Pourquoi une appli à part

- **Aucun accès à Internet.** L'extension n'a pas la permission `INTERNET` : Android lui refuse toute connexion. Une extension de recherche est du code écrit par d'autres ; elle ne peut donc ni contacter un site de son choix, ni envoyer quoi que ce soit dans le dos de l'appli. Chaque page qu'elle demande (`urllib`, `retrieve_url`, `download_file`) part en message vers l'appli, qui la charge avec ses propres règles : HTTPS seulement sur Internet, sites « .i2p » par le routeur I2P seulement, réseau local refusé sauf si l'utilisateur l'a permis pour cette extension, cookies propres à chaque recherche, 120 requêtes au plus, 8 Mo au plus par réponse.
- **Taille.** Python pèse une vingtaine de mégaoctets. Seuls ceux qui veulent ces extensions l'installent ; l'appli principale ne grossit pas.
- **Licences.** Notre code dans ce dossier est sous Apache-2.0 (`LICENSE`). Python est sous licence PSF (`src/main/assets/licence-python.txt`), Chaquopy sous licence MIT (`src/main/assets/licence-chaquopy.txt`) ; les deux sont compatibles avec la GPL-3 de l'appli. La seule chose partagée avec l'appli est `:extension-python-contrat` (Apache-2.0) : des noms de messages, des limites et l'analyse des lignes de résultats.

## Fonctionnement

- **Service lié.** L'appli parle à `PythonService` par un `android.os.Messenger` : « vérifie ce fichier », « cherche ces mots dans cette catégorie », « télécharge ce lien », « arrête ». L'extension répond ligne par ligne (`prettyPrinter`), puis par un message de fin avec l'erreur éventuelle et la fin de ce que l'extension a écrit.
- **Compatibilité qBittorrent.** `novaprinter.py`, `helpers.py` et `socks.py` reprennent les noms et le comportement de ceux de qBittorrent (`nova3`), écrits ici de zéro. Une extension se charge comme dans qBittorrent : classe du même nom que le fichier, attributs `url`, `name`, `supported_categories`, méthode `search(what, cat)` et, si elle existe, `download_torrent(url)`.
- **Temps limité.** Une recherche a 90 secondes, un téléchargement 60. Passé ce délai, l'extension est arrêtée ; si elle ne s'arrête pas (boucle sans fin), le processus entier est tué 15 secondes plus tard et repart à la demande suivante.
- **Fils.** Une extension qui lance ses propres fils (`threading`) garde sa recherche : ses résultats et ses requêtes restent rattachés à la bonne recherche.

## Sécurité

- **Appelants acceptés.** Le service ne répond qu'à une appli signée par la même clé : permission `signature` déclarée par les deux applis, puis vérification à chaque message.
- **Consentement.** L'appli n'installe une extension qu'après l'avoir fait charger ici (nom, site, catégories) et l'avoir montrée à l'utilisateur avec son empreinte SHA-256, son origine et sa taille (512 Ko au plus).
- **Noms réservés.** Un fichier ne peut pas porter le nom d'un module de l'extension ou de Python (`helpers`, `novaprinter`, `sys`, `os`…).

## Téléphones pris en charge

Python 3.12 et suivants n'existent plus pour les processeurs 32 bits sur Android : l'extension est construite pour **arm64-v8a** (téléphones) et **x86_64** (émulateurs), Android 9 ou plus. Sur un téléphone 32 bits, la page des extensions le dit clairement ; le reste de l'appli ne change pas.

## Compilation et tests

- **Compilation.** `./gradlew :extension-python:assembleDebug`. Chaquopy télécharge Python 3.15 depuis Maven Central à la première compilation.
- **Tests Python sur PC.** `python3 -I -m unittest discover -v -s extension-python/src/test/python` (robot « Scripts Python »).
- **Tests sur émulateur.** `tests-emulateur.sh` installe l'extension, puis `ExtensionsQbtTest` la fait vraiment tourner : démarrage de Python, chargement, recherche par l'appli, refus du réseau local, refus d'une connexion directe, arrêt d'une extension bloquée, téléchargement, page de réglages et consentement (captures claires et sombres).
- **CI.** `build.yml` construit l'APK, le signe avec la clé de l'appli et le publie dans chaque release sous le nom `ExtensionPython-<version>.apk`. L'appli l'installe depuis Réglages › Extensions de recherche qBittorrent.
