# Problèmes ouverts

*English version: [PROBLEMES-OUVERTS.en.md](PROBLEMES-OUVERTS.en.md).*

Problèmes connus, difficiles ou non résolus, et pistes. Une contribution sur l'un d'eux est très
bienvenue ; ouvrez d'abord une discussion pour convenir de l'approche.

## Sécurité

| Problème | Détail | Piste |
|---|---|---|
| Secrets en clair dans les réglages | `Indexer.apiKey` et mots de passe de proxy sont dans le JSON des réglages (ceux de l'interface web sont scellés depuis le lot 4a, LE-8) | les sceller par `KeystoreSealer` comme les autres clés, avec migration des valeurs existantes |
| Mots de passe de l'interface web chiffrés, pas hachés | ils sont scellés par `KeystoreSealer` (chiffrement réversible) et comparés en clair à la connexion (`WebAuth.login`) ; le critère `crypto_password_storage` d'OpenSSF Best Practices demande un hachage lent salé par utilisateur ([OPENSSF.md](OPENSSF.md)) | garder un hachage PBKDF2 ou scrypt salé (le mot de passe lui-même n'est plus nécessaire après sa saisie), migration des mots de passe déjà scellés au premier démarrage |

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
| Torrents mutables suivis (BEP 46) | BEP 46 conseille que ceux qui suivent un lien remettent aussi l'élément signé dans la DHT ; l'appli ne le fait pas : libtorrent4j ne sait mettre qu'un élément qu'il signe lui-même (clé secrète). Un lien dont l'auteur reste hors ligne plus de deux heures n'est plus lisible | liaison maison qui remet un élément déjà signé (`dht_put_item` avec la signature et le numéro lus), puis remise toutes les heures par chaque abonné |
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

## Résolus

| Problème | Résolu par |
|---|---|
| Extensions envoyées sans revérifier le client (salons, accusé « lu ») | PR 62 : `OP_PPCHAT` ne part que vers un client dont le Hello prouve qu'il est Partage P2P (`Community.mayReceive`), en direct comme après la connexion, et n'est accepté que d'un tel client ; la demande de liste de fichiers est un paquet eD2k ordinaire, permis comme dans eMule ; l'échange d'index (PP-04) vérifiait déjà le client (`IndexExchange`) |
| IPv6 hors filtre IP | PR 62 : `Ipv6Link` applique le filtre IP et les bannissements aux connexions sortantes (`Ed2kLinks.reach`, serveurs) et entrantes |
| Décodeurs des extensions non fuzzés | PR 62 : cibles Jazzer pour ChatCodec et SharedIndex (`fuzz/…/PartageFuzzTest.kt`) ; `LanCast.parse`, `Stun.parse`, `Directory.parse` et les trames NAT-T reçoivent des entrées aléatoires dans le `FuzzTest` de `net-ed2k` (`partageFrames`, `natTraversalFrames`), le module `fuzz` (JVM) ne pouvant pas dépendre de cette bibliothèque Android |
