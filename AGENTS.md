# Consignes pour les agents

Partage P2P est une appli Android de partage pair à pair. Elle couvre BitTorrent (libtorrent),
eMule (eD2k et Kad), I2P et les tunnels anonymes de Tribler, plus un onglet Flux, une recherche
unifiée et des extensions. Le dépôt est écrit en français. Les relectures se font aussi en
français.

Ce fichier sert aux relectures de pull requests. Un agent qui relit n'écrit pas de code et ne pousse
rien sur le dépôt : il signale.

## Code Review Rules

Ne signaler que des problèmes réels, prouvés par le diff ou par le code qu'il touche. Pour chacun,
donner le fichier et la ligne, ce qui se passe, dans quel cas, et la correction la plus simple.

### Ce qui compte, dans cet ordre

1. **Sécurité.** Entrée du réseau lue sans limite (taille, profondeur, nombre), injection, chemin de
   fichier construit depuis une donnée reçue, secret ou jeton écrit dans le code, les journaux ou un
   fichier public, droit Android ou permission de workflow plus large que nécessaire, action GitHub
   non épinglée par son empreinte.
2. **Fuite de données.** Adresse IP, nom de fichier, recherche ou identifiant envoyé à un tiers ou
   écrit dans un journal partagé sans que l'utilisateur l'ait voulu ; contournement du mode avion ou
   d'une coupure VPN prévue par l'appli.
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

- **Aucune information personnelle.** Ni nom, ni prénom, ni adresse mail, ni autre donnée privée
  d'une personne dans le code, les commentaires, les tests, la documentation, les commits ou les
  textes de PR. On écrit « le mainteneur ».
- **Trackers privés et communautés discrètes.** Aucun nom, domaine, capture ni exemple réel d'un
  tracker privé ou d'une communauté discrète dans la documentation publique, les notes de version
  ou les textes de PR. On écrit « trackers privés » en général. Dans l'appli elle-même, rien n'est
  retiré (définitions, connexion, recherche).
- **Textes de l'interface.** Tout texte visible passe par les ressources Android, en français dans
  `values/` et en anglais dans `values-en/`, avec les deux langues dans la même PR. Une chaîne écrite
  en dur dans le code Kotlin est un défaut.
- **Moteurs indépendants d'Android.** `core`, `search` et les moteurs `net-*` ne dépendent pas
  d'Android, pour une future version de bureau. Le code propre à Android reste dans `app`.
- **Documentation qui suit le code.** Un nouvel identifiant est décrit dans
  `docs/origines/<FAMILLE>.md`, une nouvelle dépendance dans `docs/PROJETS.md`, et un correctif
  natif dans `docs/CORRECTIFS.md` et sa version anglaise. Après un nouveau réglage, il faut lancer
  `python3 .github/scripts/reglages.py --ecrire`.
- **Réglages par défaut.** Ils prennent la valeur qui donne le meilleur résultat mesuré. Un
  réglage par défaut abaissé sans mesure, ou un garde-fou retiré (mémoire, sockets, anti-bannissement),
  est un défaut.
- **Compilation reproductible.** Deux compilations des mêmes sources doivent donner le même APK :
  date, ordre de fichiers ou chemin de la machine qui entre dans l'APK est un défaut.
- **Signature.** La clé de signature des APK et le `versionCode` croissant ne changent jamais.

### À ignorer

- La forme du code (espaces, ordre des imports, longueur des lignes, noms) : Detekt et ktlint la
  vérifient déjà.
- Les défauts déjà listés dans `config/detekt/baseline.xml`, qui sont gardés exprès.
- Les questions de goût et les préférences de style sans effet sur le comportement.
- Le code que la PR ne touche pas, sauf si le changement le casse.
