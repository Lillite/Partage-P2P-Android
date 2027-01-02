# Consignes pour les agents

Partage P2P est une appli Android de partage pair à pair. Elle couvre BitTorrent (libtorrent),
eMule (eD2k et Kad), I2P et les tunnels anonymes de Tribler, plus un onglet Flux, une recherche
unifiée et des extensions. La documentation est en français, avec une version anglaise. Les
relectures se font en français.

Ce fichier sert aux relectures de pull requests. Un agent qui relit n'écrit pas de code et ne pousse
rien sur le dépôt : il signale.

## Code Review Rules

Ne signaler que des problèmes réels, prouvés par le diff ou par le code qu'il touche. Pour chacun,
donner le fichier et la ligne, ce qui se passe, dans quel cas, et la correction la plus simple.

### Ce qui compte, dans cet ordre

1. **Sécurité.** Entrée du réseau lue sans limite (taille, profondeur, nombre), donnée reçue passée
   au code natif (JNI) sans contrôle de taille, injection, chemin de
   fichier construit depuis une donnée reçue, secret ou jeton écrit dans le code, les journaux ou un
   fichier public, droit Android ou permission de workflow plus large que nécessaire, action GitHub
   extérieure ajoutée sans être épinglée par son empreinte (SHA de 40 caractères).
2. **Fuite de données.** Adresse IP, nom de fichier, recherche ou identifiant envoyé à un tiers ou
   écrit dans un journal partagé sans que l'utilisateur l'ait voulu ; trafic qui passe hors du VPN
   ou de l'interface choisie, alors que l'appli doit couper quand le VPN tombe.
3. **Fonction retirée ou régression.** Toutes les fonctions existantes restent. Le code interne peut
   être remplacé ou regroupé, mais une fonction, un réglage, un écran ou une option visible qui
   disparaît, ou qui ne marche plus comme avant, est un défaut, même si le diff semble seulement
   « nettoyer ». La même règle vaut pour un test sauté, désactivé ou allégé.
4. **Blocage et plantage.** Travail réseau, disque ou base sur le fil principal, verrou pris dans le
   mauvais ordre, attente sans limite de temps, coroutine jamais annulée, exception non rattrapée
   dans un rappel du moteur natif, appel JNI après la fermeture du moteur.
5. **Mémoire et ressources.** Liste, cache ou file sans borne, fichier, socket ou curseur non
   fermé, contexte Android gardé par un objet qui vit plus longtemps que lui, gros objet copié à
   chaque image dans Compose.
6. **Perte de données.** Téléchargement, réglage ou historique qui peut être perdu ou écrasé par un
   arrêt brutal, une mise à jour ou un stockage plein.

### Règles propres au projet

- **Comportement loyal sur les réseaux.** Rien de ce que liste `docs/INTERDITS.md` : faux ratio ou
  fausses statistiques envoyés à un tracker, envoi bridé caché, faux identifiant de client ou de mod,
  fausses sources ou fausses annonces, surcharge de trackers, de serveurs ou de nœuds DHT et Kad,
  contournement d'un bannissement. Un torrent privé (BEP 27) garde DHT, PEX et LSD coupés et ne
  reçoit jamais de tracker ajouté.
- **Aucune information personnelle.** Ni nom, ni prénom, ni adresse mail, ni autre donnée privée
  d'une personne dans le code, les commentaires, les tests, la documentation, les commits ou les
  textes de PR. On écrit « le mainteneur ».
- **Trackers privés et communautés discrètes.** Aucun nom, domaine, capture ni exemple réel d'un
  tracker privé ou d'une communauté discrète dans la documentation publique, les notes de version
  ou les textes de PR. On écrit « trackers privés » en général. Dans l'appli elle-même, rien n'est
  retiré (définitions, connexion, recherche).
- **Textes de l'interface.** Tout nouveau texte visible passe par les ressources Android du module :
  français dans `res/values/`, anglais dans `res/values-en/`, les deux langues dans la même PR. Un
  nouveau texte écrit en dur dans le code Kotlin de `app` est un défaut. Les textes en dur déjà
  présents (listés dans `config/textes-en-dur.txt`) ne se signalent que si la PR en ajoute.
- **Moteurs sans API Android.** Le code de `core`, `search` et des moteurs `net-*` n'importe aucune
  API Android (`android.*`, `androidx.*`), pour une future version de bureau
  (`docs/adr/0004-moteurs-independants-d-android.md`). `net-bittorrent` et `net-ed2k` sont encore
  compilés comme bibliothèques Android : ce n'est pas un défaut. Le code propre à Android reste dans
  `app`.
- **Documentation qui suit le code.** Un nouvel identifiant est décrit dans
  `docs/origines/<FAMILLE>.md`, une nouvelle dépendance dans `docs/PROJETS.md`, et un correctif
  natif dans `docs/CORRECTIFS.md` et sa version anglaise. Après un nouveau réglage, il faut lancer
  `python3 .github/scripts/reglages.py --ecrire`.
- **Réglages par défaut.** Ils prennent la valeur qui donne le meilleur résultat mesuré. Un
  réglage par défaut abaissé sans mesure, ou un garde-fou retiré (mémoire, sockets, anti-bannissement),
  est un défaut.
- **Compilation reproductible.** Deux compilations des mêmes sources donnent le même APK, octet pour
  octet, signature mise à part (`docs/REPRODUCTIBLE.md`). Faire entrer dans l'APK une date, un ordre
  de fichiers variable ou un chemin de la machine est un défaut.
- **Suppressions sûres.** Une suppression récursive ne suit jamais un lien symbolique et ne peut
  jamais devenir « / ». En Kotlin, on utilise `deleteTree()` (`core/.../files/SafeDelete.kt`), jamais
  `File.deleteRecursively()`, qui entre dans les liens vers des dossiers (un dossier Wine contient
  `dosdevices/z:`, un lien vers « / »). En shell, un chemin qui commence par une variable s'écrit
  `"${X:?}/…"`. `verifier-suppressions.py` refuse le reste ; un nouveau contournement est un défaut.
- **Signature et mises à jour.** La clé de signature des APK ne change jamais. Chaque APK publié a un
  `versionCode` plus grand que le précédent : un changement qui casse cette règle empêche la mise à
  jour et est un défaut.

### À ignorer

- La forme du code (espaces, ordre des imports, longueur des lignes, noms) : Detekt et ktlint la
  vérifient déjà.
- Les défauts déjà listés dans `config/detekt/baseline.xml`, qui sont gardés exprès.
- Les questions de goût et les préférences de style sans effet sur le comportement.
- Le code que la PR ne touche pas, sauf si le changement le casse.

## Pour les agents qui écrivent du code

- **Suppressions sûres.** Même règle que ci-dessus, dans le code de l'appli comme dans les tests,
  les scripts et les robots : `deleteTree()` en Kotlin, `"${X:?}/…"` en shell. Avant de lancer un
  banc qui crée des liens (Wine, Docker, chroot), vérifier qu'aucun nettoyage ne les suit.
- **Pousser souvent.** Pousser son travail sur sa branche au moins toutes les 30 minutes, même
  inachevé (dans une PR en brouillon) : la machine de travail peut disparaître à tout moment, et
  seul ce qui est poussé est gardé.
