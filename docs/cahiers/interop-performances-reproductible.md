# Cahier des charges : interopérabilité, performances publiques, compilations reproductibles

Demandé par Idriss le 10 déc. 2026 (« Oui, vas-y, tu ajoutes tout ça »). Accepté d'avance selon les règles du projet. Uniquement des ajouts : aucun robot, test, réglage ou fichier existant n'est retiré ni allégé (`interop-emuleai.yml`, `performances.yml`, `build.yml`, les tests aMule, eMuleAI et i2psnark restent tels quels et sont réutilisés).

But : montrer aux développeurs P2P, preuves à l'appui et en continu, que Partage P2P parle correctement avec les vrais clients du marché, que ses performances sont suivies version par version, et que n'importe qui peut recompiler l'APK publié au bit près.

## A. Socle commun

| N° | Exigence |
|---|---|
| TC-1 | Branche de données `tableaux` (sans historique de code) qui garde tous les résultats publiés : un dossier par tableau (`interop/`, `performances/`, `reproductible/`), un fichier JSON « derniers résultats », un historique JSONL (une ligne par exécution, jamais réécrit), un badge au format shields.io « endpoint ». Lisible directement sur GitHub même sans GitHub Pages. |
| TC-2 | Script unique `.github/scripts/tableaux.py` (Python standard, sans dépendance) : ajoute une exécution à l'historique, régénère les pages HTML et les badges, écrit un résumé Markdown dans le journal de l'exécution. |
| TC-3 | Pages HTML statiques, autonomes (aucun script ni police ni ressource externe), graphiques en SVG produits par le script, mode clair et sombre automatiques, lisibles sur téléphone, accessibles (titres, textes alternatifs, tableaux lisibles par un lecteur d'écran), bilingues FR/EN (titres et légendes). Page d'accueil qui relie les trois tableaux. |
| TC-4 | Publication sur GitHub Pages par un workflow réutilisable `publier-tableaux.yml` : si Pages n'est pas encore activé, le robot le dit dans le journal et réussit quand même (les données restent dans la branche `tableaux`). Activation par Idriss : une seule fois, Settings › Pages › Source « GitHub Actions » (seul réglage hors de portée de Claude). |
| TC-5 | Écritures jamais annulées (aucun groupe de concurrence partagé : GitHub annulerait une publication en attente), poussée avec nouvel essai et reprise sur la dernière version (5 essais), jamais de poussée forcée. |
| TC-6 | Sécurité : seuls les déclenchements de `main` (planifiés, poussée, manuels) écrivent ; une PR calcule et affiche mais n'écrit jamais. Jetons au minimum par job, actions épinglées par SHA, `persist-credentials: false` sauf le job qui pousse, aucune donnée externe interprétée comme du code, conforme à actionlint et zizmor. |
| TC-7 | Badges dans le README (FR et EN) : interopérabilité, performances (démarrage), taille de l'APK, reproductible. Lien de chaque badge vers sa page. |
| TC-8 | Ticket automatique (script `signaler.sh` existant, un seul ticket ouvert par sujet) quand une exécution planifiée trouve une régression : une case d'interopérabilité passée de « réussi » à « échec », une mesure dégradée de plus de 25 %, ou un APK publié non reproductible. |
| TC-9 | Documentation : `docs/TABLEAUX.md` (FR/EN) explique chaque tableau, d'où viennent les chiffres, leurs limites (émulateur, machine partagée), comment relancer, comment lire l'historique. |

## B. Tableau d'interopérabilité automatique (chaque nuit)

| N° | Exigence |
|---|---|
| IO-1 | Workflow `interop.yml` : chaque nuit, à la main (choix des clients), et sur une PR qui touche les tests ou les scripts d'interopérabilité (sans publication). Durées larges (au moins 3 fois la durée normale), jamais d'annulation d'une exécution nocturne par une autre. |
| IO-2 | Clients BitTorrent réels, dernière version publiée chaque nuit (version exacte et empreinte de l'image relevées et affichées) : qBittorrent (image officielle `qbittorrentofficial/qbittorrent-nox`, libtorrent-rasterbar), Transmission (image `linuxserver/transmission`, libtransmission), rTorrent (libtorrent de rakshasa, paquet de Debian testing), aria2, WebTorrent (`webtorrent-cli`, moteur JavaScript), BiglyBT (moteur Java issu de Vuze, interface console sans fenêtre, si son démarrage sans écran fonctionne ; sinon case « non testé » avec la raison). Deluge écarté : même moteur que qBittorrent (doublon). |
| IO-3 | Scénarios BitTorrent, chacun dans les deux sens quand il a un sens : (S1) ils envoient, nous recevons (.torrent v1) ; (S2) nous envoyons, ils reçoivent ; (S3) lien magnet seul, métadonnées reçues d'eux (BEP 9) ; (S4) chiffrement obligatoire MSE/PE des deux côtés ; (S5) uTP seul (BEP 29, notre TCP coupé) ; (S6) torrent hybride v1+v2 (BEP 52) et v2 seul pour les clients qui le gèrent ; (S7) torrent multi-fichiers avec sous-dossiers, fichier vide et noms accentués ; (S8) débit mesuré (Mo/s) relevé sur S1 et S2. Chaque fichier reçu est comparé octet par octet. Une case sans objet (par ex. chiffrement chez WebTorrent) est marquée « non applicable » avec la raison, jamais « réussi ». |
| IO-4 | Pairs trouvés par un petit tracker HTTP local écrit pour le test (réponses compactes BEP 23), DHT, PEX et découverte locale coupées partout : le résultat ne dépend d'aucun réseau extérieur. Tout reste sur la machine (127.0.0.1, conteneurs en réseau hôte). |
| IO-5 | Test JVM `ClientsExternesInteropTest` (net-bittorrent) qui pilote les clients (API Web de qBittorrent, RPC de Transmission, dossier surveillé de rTorrent, ligne de commande d'aria2, de WebTorrent et de BiglyBT), ignoré sans la variable `INTEROP_CLIENTS` ; une case en échec n'arrête pas les autres ; le test échoue à la fin s'il reste une case en échec ; chaque case écrit son résultat (statut, durée, débit, version, message) en JSON. |
| IO-6 | Nettoyage sûr : conteneurs supprimés à la fin même en cas d'échec ; dossiers effacés par parcours sans suivre les liens symboliques (leçon de l'incident eMuleAI/Wine), jamais `deleteRecursively` sur un dossier monté dans un conteneur. |
| IO-7 | eD2k : réutilisation des tests existants contre aMule (`AmuleInteropTest`, `AmuleKadTest`, `AmuleQueueTest`, `AmuleSxTest`, version d'aMule relevée) et contre eMuleAI (`EmuleAiInteropTest`, image Docker officielle, dernière version et version de référence 1.6.0). Chaque méthode de test devient une case lisible (libellés en français). |
| IO-8 | I2P : réutilisation de `I2psnarkInteropTest` (DHT I2P contre le code d'i2psnark compilé depuis ses sources) ; version d'I2P relevée. |
| IO-9 | Tests aMule : le fil eMule les fiabilise en ce moment ; ce tableau n'allège rien et compte une case relancée et réussie comme « réussi après nouvel essai » (marquée), pour rester honnête. |
| IO-10 | Matrice publiée : lignes = clients (avec version), colonnes = scénarios, cases colorées et légendées (réussi, réussi après nouvel essai, échec, ignoré, non applicable), message d'échec au survol et en clair, lien vers l'exécution. Historique des 60 dernières nuits par case (frise). Badge « interopérabilité : N/M ». |
| IO-11 | Régression nocturne (case réussie la veille, en échec ce soir) : ticket automatique (TC-8) qui nomme les cases et les versions. |
| IO-12 | Le robot hebdomadaire `interop-emuleai.yml` est gardé tel quel. |

## C. Tableau de bord public des performances

| N° | Exigence |
|---|---|
| TP-1 | À chaque fusion dans main (chaque version de pré-release) et au passage hebdomadaire, `performances.yml` publie ses mesures : démarrage à froid (premier affichage et affichage complet, sans et avec profil de démarrage), fluidité (durée et retard des images), mémoire (Java et totale, max et finale). Rien n'est retiré du robot existant : la comparaison avec main et l'avertissement à 25 % restent. |
| TP-2 | Débit BitTorrent : `PerformanceTest` écrit en plus ses chiffres en JSON quand on le lui demande (TCP pread, TCP mono-fil, uTP, vérification 1 fil et automatique) ; nouveau job dans `performances.yml` qui le lance et publie. Seuils du test inchangés. |
| TP-3 | Taille de l'APK : taille de chaque APK publié (arm64-v8a, armeabi-v7a, x86_64, universel, extension RAR) lue dans les Releases GitHub, pour TOUTES les versions déjà publiées (historique complet rempli d'emblée), plus la taille de la version optimisée R8 mesurée par `performances.yml`. |
| TP-4 | Une courbe par mesure, version par version (numéro de build en abscisse, commit et date au survol), valeur actuelle, meilleure et pire, écart avec la version précédente ; données téléchargeables (JSONL et CSV). |
| TP-5 | Mesures marquées « émulateur de la CI » : seules les tendances comptent ; c'est écrit sur la page. |
| TP-6 | Badges « démarrage » et « taille APK arm64 ». |
| TP-7 | Dégradation de plus de 25 % au passage planifié : ticket (déjà fait par `performances.yml`, gardé) ; le tableau marque la version en cause. |

## D. Compilations reproductibles (APK et natif)

| N° | Exigence |
|---|---|
| RP-1 | Environnement de compilation figé : `reproductible/Dockerfile` (image Temurin version 21.0.13.1+2 sur Ubuntu 24.04 épinglée par empreinte, paquets Ubuntu figés à une date par snapshot.ubuntu.com, SDK Android sans outil flottant : composants téléchargés par AGP aux versions fixées par le projet, NDK r30 du moteur vérifié par sha256 comme aujourd'hui). |
| RP-2 | Moteur natif (libtorrent, Boost, OpenSSL, i2pd, liaisons libtorrent4j) déterministe : chemins de compilation effacés (`-ffile-prefix-map`), `SOURCE_DATE_EPOCH` (date du commit), fuseau UTC, langue C, umask fixe, archives statiques déterministes ; compilé dans l'environnement figé pour les 3 ABI Android. Le natif Linux des tests JVM reste compilé comme aujourd'hui. Clé du cache incluant l'environnement. |
| RP-3 | Extension RAR (UnRAR via CMake/NDK) : mêmes options de chemins effacés. |
| RP-4 | Somme sha256 de la distribution Gradle dans `gradle-wrapper.properties` (vérifiée à chaque téléchargement ; Dependabot la tient à jour). |
| RP-5 | L'APK publié est compilé dans l'environnement figé (`reproductible/compiler.sh`, utilisé par `build.yml`), clé de signature montée en lecture seule et effacée ensuite comme aujourd'hui. Les tests restent sur la machine de la CI comme aujourd'hui. |
| RP-6 | Kit de reproduction publié avec chaque release (`PartageP2P-<étiquette>-reproduction.zip`) : commit, numéro de build, adresse du relais, fichiers téléchargés au moment de la compilation (catalogue des trackers, server.met, nodes.dat), empreintes sha256 des APK, du natif et de chaque entrée, versions des outils. |
| RP-7 | Script de vérification pour tous `scripts/verifier-reproductible.sh <étiquette>` : télécharge la release et son kit, recompile dans l'environnement figé depuis le commit, compare chaque APK au publié avec `apksigcopier compare` (signature copiée puis vérifiée par apksigner : identique au bit près, signature mise à part) ; en cas d'écart, rapport `diffoscope` si présent. |
| RP-8 | Comparateur maison `.github/scripts/comparer-apk.py` (sans dépendance) : compare deux APK entrée par entrée (ordre, noms, méthode, en-têtes, contenu), signature et bloc de signature exclus, et nomme chaque différence. |
| RP-9 | Robot `reproductibilite.yml` : (a) sur PR touchant la compilation et chaque semaine : double compilation complète (natif des 3 ABI + APK de l'appli + extension RAR) dans deux conditions différentes (chemin, utilisateur, fuseau, langue, umask, nombre de cœurs, machine), comparaison de tous les fichiers ; (b) après chaque release publiée : recompilation depuis le kit et comparaison avec les APK publiés ; résultat dans le tableau « reproductible » (badge oui/non par version) et ticket si non. |
| RP-10 | Documentation `docs/REPRODUCTIBLE.md` (FR/EN) : principe, vérifier soi-même en une commande, ce qui est figé, ce qui vient du kit, limites connues, base pour F-Droid (métadonnées `Binaries` et `AllowedAPKSigningKeys`, empreinte de notre clé 5012b4…2cc1). |

## E. Exploitation maximale des composants (inventaire)

| Composant | Fonctions exploitées |
|---|---|
| GitHub Pages (Actions) | déploiement par artefact, environnement `github-pages`, URL publiée dans le résumé. |
| Shields.io endpoint | badges calculés depuis nos JSON (libellé, message, couleur, logo). |
| qBittorrent WebUI API v2 | auth, app/preferences et setPreferences (port, DHT/PEX/LSD, chiffrement, protocole TCP/uTP), torrents/add (fichier et magnet), torrents/info, app/version. |
| Transmission RPC | session-get/set (port, chiffrement, uTP, DHT/PEX/LPD), torrent-add (métainfo base64 et magnet), torrent-get, version. |
| rTorrent | mode démon, dossier surveillé, chiffrement, port fixe. |
| aria2 | seed et téléchargement en ligne de commande, chiffrement exigé, vérification d'intégrité. |
| WebTorrent CLI | téléchargement et partage d'un .torrent ou d'un magnet. |
| apksigcopier / apksigner | compare (copie de signature puis vérification v1 à v4). |
| diffoscope | rapport d'écart lisible en cas d'APK différent. |
| Docker / snapshot.ubuntu.com | environnement figé, paquets figés à une date. |
| Macrobenchmark | toutes les mesures déjà produites sont publiées (aucune ignorée). |

## F. Tests (un par ligne) et règles de la PR

Chaque ligne TC, IO, TP, RP a un test automatique (tests Python `.github/scripts/tests/`, test JVM, ou étape de vérification d'un robot) ; la PR contient le tableau « ligne du cahier / test / résultat ». Relecture indépendante avant de passer la PR en prête. Aucun écran de l'appli n'est modifié : pas de captures d'écran à joindre. Fusion autonome quand tout est vert.

## G. Ce qu'il reste à Idriss

Une seule action, quand il veut : Settings › Pages › Source « GitHub Actions ». Sans elle, tout fonctionne et les données sont lisibles dans la branche `tableaux`, mais les pages web ne sont pas en ligne.
