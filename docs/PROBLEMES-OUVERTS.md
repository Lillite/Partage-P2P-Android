# Problèmes ouverts

*English version: [PROBLEMES-OUVERTS.en.md](PROBLEMES-OUVERTS.en.md).*

Problèmes connus, difficiles ou non résolus, et pistes. Une contribution sur l'un d'eux est très
bienvenue ; ouvrez d'abord une discussion pour convenir de l'approche.

## Sécurité

| Problème | Détail | Piste |
|---|---|---|
| Secrets en clair dans les réglages | `Indexer.apiKey`, mots de passe de proxy et de l'interface web sont dans le JSON des réglages | les sceller par `KeystoreSealer` comme les autres clés, avec migration des valeurs existantes |
| Extensions envoyées sans revérifier le client | messages de salon (`Community.roomAttempt` → `toClient`), accusé « lu » (`markRead`) et demande de liste de fichiers depuis l'annuaire partent vers l'adresse d'une fiche sans contrôle `isPartage` après le Hello ; une fiche mensongère peut viser un client eMule ordinaire | filtrer `OP_PPCHAT` par `Ed2kLinks.isPartage` dans `toClient` et `onHelloDone` |
| IPv6 hors filtre IP | `Ed2kLinks.reach` se connecte à une adresse `PPv6` et `Ipv6Link` accepte toute connexion entrante sans passer par le filtre IP et les bannissements | appeler `blocked()` aux deux endroits |
| Décodeurs non fuzzés | ChatCodec, SharedIndex, `LanCast.parse`, `NatTraversal` et `Directory.parse` n'ont pas de cible Jazzer (seuls les combineurs jed2k, les liens et les expressions de recherche en ont) | ajouter ces cibles à `fuzz/` |

## Interface

| Problème | Détail | Piste |
|---|---|---|
| Aperçu d'un `.torrent` sur le fil principal | `MainViewModel.openAddFile` appelle `preview` directement | passer l'appel sur `Dispatchers.IO` avec un état de chargement |

## Moteurs

| Problème | Détail | Piste |
|---|---|---|
| Fusion des résultats | `ContentId` ne connaît que l'empreinte BitTorrent v1 et l'empreinte ed2k : un torrent v2 pur et l'AICH ne servent pas de clé de fusion | ajouter `BtInfoHashV2` et l'AICH, puis le téléchargement croisé eMule + BitTorrent d'un même fichier (idée retenue) |
| aMule 2.3.3 en CI | aMule cesse parfois de lire une connexion sous charge (bogue Asio) et laisse parfois un fichier « Completing » (course dans `ThreadScheduler`) | contournements de test (`AmuleStallWatch`, relance) ; une image aMule plus récente si elle existe |
| Émulateur Android 17 en CI | assertion de gfxstream dans `system_server` sur certains runners | image et options d'émulateur suivies par le robot des tests Android |
| Bogue de Compose | une touche reçue par une fenêtre `Dialog` avant sa première mise en page fait planter (« Cannot obtain node coordinator ») | contourné dans l'appli ; à signaler en amont |

## Réseau

| Problème | Détail | Piste |
|---|---|---|
| ID basse sans IPv6 ni pair Partage P2P | deux clients eMule ordinaires derrière un CGNAT ne peuvent pas se joindre | NAT-T d'eMuleAI déjà compatible ; pas de solution générale sans relais |
| Voir tous les connectés d'un serveur eD2k | le protocole ne donne que des comptes | aucune (limite du protocole) |

## Documentation

| Problème | Détail |
|---|---|
| Origines non retrouvées | fonctions sans origine écrite : section « Origine non retrouvée » d'[ORIGINES.md](ORIGINES.md) |
