# Tableaux publics

Trois tableaux, mis à jour par la CI et gardés avec tout leur historique, montrent ce que fait vraiment Partage P2P. Les pages sont en ligne sur <https://lillite.github.io/Partage-P2P-Android/> ; les données brutes (JSON, JSONL, CSV) sont dans la branche [`tableaux`](https://github.com/Lillite/Partage-P2P-Android/tree/tableaux), lisible même sans les pages.

## Interopérabilité (chaque nuit)

Robot : `.github/workflows/interop.yml`, vers 01 h 41 (heure de Paris en hiver), à la main (choix des clients) et sur toute PR qui touche ces tests (sans rien publier).

| Réseau | Client réel | Ce qui est testé |
|---|---|---|
| BitTorrent | qBittorrent (image officielle), Transmission, rTorrent, aria2, WebTorrent, BiglyBT | `ClientsExternesInteropTest` : ils envoient / nous recevons ; nous envoyons / ils reçoivent ; lien magnet dans les deux sens ; chiffrement MSE/PE obligatoire ; uTP seul ; torrent hybride v1+v2 et v2 seul ; plusieurs fichiers avec dossiers, fichier vide et accents ; débit mesuré |
| eD2k | aMule | les tests existants `AmuleInteropTest`, `AmuleKadTest`, `AmuleQueueTest`, `AmuleSxTest` |
| eD2k | eMuleAI (dernière version et version de référence 1.6.0) | `EmuleAiInteropTest` : ID bas, rendez-vous, uTP, téléchargement complet |
| I2P | i2psnark | `I2psnarkInteropTest` : DHT I2P, messages signés |

Tout se passe sur la machine de la CI : les clients tournent dans Docker, ils se trouvent par un petit tracker local écrit pour le test, la DHT, les échanges de pairs et la découverte locale sont coupés. Un résultat ne dépend donc d'aucun réseau extérieur. Chaque fichier reçu est comparé octet par octet.

Lecture des cases : **Réussi** ; **Réussi après nouvel essai** (le test a échoué puis réussi : signe d'instabilité, jamais caché) ; **Échec** (message au survol et en clair) ; **Non testé** (client absent ou non démarré, raison donnée) ; **Non applicable** (le client ne gère pas cette fonction, par exemple le chiffrement chez WebTorrent). Une frise montre les 60 dernières nuits de chaque case. Si une case réussie la veille échoue, un ticket est ouvert automatiquement.

Relancer : onglet Actions › Interopérabilité › Run workflow. En local : `INTEROP_CLIENTS=tous ./gradlew :net-bittorrent:testDebugUnitTest --tests '*ClientsExternesInteropTest*'` après `net-bittorrent/interop/preparer-clients.sh /tmp/v.json` (Docker et le moteur natif Linux nécessaires).

## Performances (à chaque version)

Robot : `.github/workflows/performances.yml`, à chaque fusion dans `main` (donc chaque pré-release) et chaque lundi.

- Démarrage à froid (premier affichage et affichage complet, avec et sans profil de démarrage), fluidité (durée et retard des images), mémoire (Java et totale) : Macrobenchmark sur un émulateur Android 16 de la CI.
- Débits BitTorrent entre deux moteurs (TCP en lecture parallèle et mono-fil, uTP, vérification des pièces) : `PerformanceTest`.
- Taille de chaque APK publié (lue dans les Releases, historique complet depuis la première) et de la version optimisée R8.

Ces chiffres viennent d'un émulateur et d'une machine partagée, pas d'un vrai téléphone : seules les tendances comptent. Une mesure dégradée de plus de 25 % est signalée (ticket au passage du lundi). Chaque courbe a son tableau de valeurs ; tout l'historique se télécharge en JSONL et CSV.

## Compilations reproductibles

Robot : `.github/workflows/reproductibilite.yml`. Voir [REPRODUCTIBLE.md](REPRODUCTIBLE.md).

- Après chaque release : la release est recompilée depuis son commit, comme n'importe qui le ferait, et comparée au bit près aux APK publiés (signature mise à part).
- Chaque semaine et sur les PR qui touchent la compilation : double compilation dans des conditions différentes, comparée fichier par fichier.

## Mise en ligne

`publier-tableaux.yml` produit les pages (HTML statique, sans script ni ressource externe, mode clair et sombre) et les met sur GitHub Pages. Tant que Pages n'est pas activé dans le dépôt (Settings › Pages › Source « GitHub Actions »), le robot le signale et les données restent dans la branche `tableaux`.

---

# Public dashboards (English)

Three dashboards, updated by CI with their full history: **interoperability** (every night, real file exchanges with qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI and i2psnark, all on the CI machine through a local tracker; every received file is compared byte for byte), **performance** (startup, smoothness, memory, BitTorrent throughput and APK size, build by build; emulator figures, trends only) and **reproducible builds** (every release rebuilt from source and compared bit for bit, signature aside). Pages: <https://lillite.github.io/Partage-P2P-Android/>; raw data: the `tableaux` branch.
