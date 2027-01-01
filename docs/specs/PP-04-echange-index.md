# PP-04 : recherche dans l'index d'un autre utilisateur (`OP_SHAREDINDEX`)

*English version: [PP-04-echange-index.en.md](PP-04-echange-index.en.md).*

- **Statut** : en service (version 2, qui lit et sert aussi la version 1).
- **Code** : `net-ed2k/…/ed2k/IndexExchange.kt` (transport), `core/…/core/SharedIndex.kt`
  (messages, validation, limite de débit) ; index eMule (RS-143) : `core/…/core/index/Ed2kIndexShare.kt`,
  `net-ed2k/…/ed2k/Ed2kIndexShared.kt`.
- **Tests** : `IndexExchangeTest`, `SharedIndexTest`, `SpecExamplesTest`, `Ed2kIndexShareTest`,
  `Ed2kIndexSharedTest`.

## Motivation

Un utilisateur qui le choisit laisse les autres membres de l'annuaire chercher dans son index DHT
local (torrents vus sur la DHT BitTorrent). Pas de serveur : la requête va directement au membre.

## Transport

- Paquet TCP eMule : protocole `0xC5`, opcode `0xE7`. Envoyé et accepté **seulement** entre
  clients reconnus par [PP-01](PP-01-reconnaissance.md) ; si le client joint n'est pas Partage
  P2P, la requête échoue sans rien lui envoyer.
- Charge utile : `type` (`u8`), `id de requête` (`u32` **LE**), puis le message de l'index.

| Type | Sens | Message |
|---|---|---|
| `1` | requête | requête d'index |
| `2` | réponse | réponse d'index (64 Kio au plus) |
| `3` | refus | vide : index non partagé ou limite de débit atteinte |
| `4` | requête | page de l'index eMule public (RS-143) |
| `5` | réponse | page de l'index eMule public (64 Kio au plus) |

La réponse et le refus reprennent l'id de la requête.

## Messages de l'index (gros-boutistes)

Les chaînes sont au format `writeUTF` de Java : longueur `u16` BE puis UTF-8 modifié (identique à
l'UTF-8 pour tout caractère hors U+0000 et hors des paires de substitution).

**Requête** : version `u8` (`1`), position `i32` (0 à 1 000 000), nombre `u16` (1 à 300),
texte (chaîne, 200 caractères au plus, non vide), puis (depuis la version 2) la plus haute
version de réponse que le demandeur sait lire `u8` (`2`). Un lecteur de la version 1 s'arrête
avant cet octet ; une requête sans lui reçoit une réponse de version 1.

**Réponse** : version `u8` (`1`), « il y en a d'autres » `u8` (0 ou 1), nombre `u16` (300 au
plus), puis pour chaque entrée : empreinte BitTorrent v1 (20 octets), nom (chaîne, 300 au plus),
taille `i64`, nombre de fichiers `i32`, genre (chaîne, vide permise, 20 au plus), nombre de
chemins `u8` (3 au plus), chemins (chaînes, 200 au plus chacun). Un émetteur NE DOIT PAS annoncer
plus de 3 chemins (le lecteur actuel n'en lit que 3 et perdrait la suite de la réponse).

**Réponse de version 2** (RS-31, popularité échangée comme dans Tribler) : version `u8` (`2`),
puis la même chose, avec après les chemins de chaque entrée les sources complètes connues `i32`
(`-1` si inconnu) et le dernier moment où le torrent a été vu `i64` (millisecondes depuis 1970,
`0` si inconnu). Elle n'est envoyée qu'à un demandeur qui l'a annoncée.

## Règles

1. Servir est **coupé par défaut** ; un client qui ne sert pas répond par un refus.
2. Un client DOIT limiter les requêtes d'un même membre ; l'appli en accepte 20 par minute.
3. Le lecteur DOIT valider chaque entrée reçue : empreinte de 40 caractères hexadécimaux non
   nulle, nom non vide, taille de 1 octet à 2^50, 1 à 1 000 000 fichiers, chaque mot cherché
   présent dans le nom ou un chemin, aucun nom interdit (classement de l'appli), chaque empreinte
   une seule fois. Les entrées invalides sont écartées ; un membre est ignoré pour le reste de la
   recherche si sa réponse ne se décode pas, ou si elle compte au moins 10 entrées dont moins de
   la moitié sont valides.
4. Une réponse de plus de 64 Kio est rejetée ; l'émetteur coupe la page avant cette taille et
   met alors « il y en a d'autres » à 1.
5. Popularité (version 2) : un nombre de sources au-delà de 1 000 000, ou une date avant 2001 ou
   plus d'un jour dans le futur, est ignoré. Quand plusieurs membres donnent un même torrent, le
   lecteur garde la **plus faible** valeur : un membre seul ne peut pas gonfler un résultat.
6. Les empreintes reçues peuvent entrer dans l'index du lecteur, mais seulement après lecture de
   leurs métadonnées auprès de l'essaim : ce qu'un membre dit n'est jamais enregistré tel quel.
   Un torrent connu seulement par son nom n'est jamais servi aux autres.

## Index eMule public (types 4 et 5, RS-143)

Un membre qui le choisit (coupé par défaut) laisse les autres membres **recevoir** la partie
publique de son index eMule : les fichiers vus par la moisson des serveurs et de Kad, jamais ceux
qu'une recherche de l'utilisateur a apportés ni ceux dont le nom contient un mot de ses recherches
ou des œuvres cherchées, jamais une adresse de source. Quand une œuvre quitte l'historique (retirée,
historique vidé, ou poussée par de plus récentes), ses fichiers, mot entier, reçoivent une marque
« non partageable » qui les garde au téléphone, avant que l'historique change ; le mot lui-même
n'est pas écrit (gardé en mémoire jusqu'à l'arrêt de l'appli, pour les fichiers qui arrivent
ensuite). Un historique coupé garde ses œuvres, toujours écartées. Sa fiche le dit par `PPde`
([PP-02](PP-02-annuaire-kad.md)). Rien n'est demandé sans que l'utilisateur appuie sur
« Recevoir son index eMule ».

**Requête** : version `u8` (`1`), curseur `i64` (0 au début, puis celui de la réponse précédente).
Aucun texte : le demandeur ne dit rien de ce qu'il cherche.

**Réponse** : version `u8` (`1`), « il y en a d'autres » `u8`, curseur suivant `i64`, nombre `u16`
(1 000 au plus), puis pour chaque fichier : MD4 (16 octets), nom (chaîne, 300 au plus), taille
`i64`, sources `i32`, sources complètes `i32`, dernière fois vu `i64` (millisecondes depuis 1970,
`0` si inconnu).

1. L'émetteur lit 1 000 lignes au plus et coupe la page avant 64 Kio ; un fichier écarté fait
   quand même avancer le curseur, un fichier qui ne tient plus ne le fait pas.
2. La page est lue hors du fil réseau, 8 pages en attente au plus ; 30 pages par minute par
   membre et par adresse, 90 pour tous les membres ensemble ; au-delà, un refus. Un fichier
   seulement reçu d'un autre membre n'est jamais servi.
3. Le lecteur DOIT rejeter toute la réponse si elle ne se décode pas, a des octets en trop, ou si
   son curseur recule (ou n'avance pas alors qu'elle en annonce d'autres). Il écarte un MD4 nul,
   un nom vide, une taille hors de 1 octet à 256 Gio, un nom interdit et un MD4 déjà vu ; il borne
   les sources complètes aux sources et ignore une date de plus d'un jour dans le futur.
4. Ce qui est reçu n'ajoute que des fichiers **nouveaux** chez le lecteur (jamais un renommage
   ni une taille changée), marqués « reçus de membres », avec 50 sources et 10 sources complètes
   au plus (pour qu'ils ne passent pas devant la moisson quand l'index est plein). Une réception
   s'arrête à 500 000 fichiers ou 2 000 pages, après 20 pages vides de suite, à la première
   réponse manquante ou illisible, ou quand l'utilisateur l'arrête ; le lecteur demande une page
   toutes les 3 s, et rien si son index local est coupé.

## Exemples

Requête id 7 : « ubuntu », position 0, 50 résultats :

<!-- exemple: index-requete -->
```text
01 07 00 00 00 01 00 00 00 00 00 32 00 06 75 62 75 6e 74 75 02
```

Réponse id 7 : une entrée `ubuntu-26.04.iso`, 5 000 000 000 octets, un fichier, genre « iso »,
aucun chemin :

<!-- exemple: index-reponse -->
```text
02 07 00 00 00 01 00 00 01 01 23 45 67 89 ab cd ef 01 23 45 67 89 ab cd ef 01 23 45 67 00 10 75 62 75 6e 74 75 2d 32 36 2e 30 34 2e 69 73 6f 00 00 00 01 2a 05 f2 00 00 00 00 01 00 03 69 73 6f 00
```

La même réponse en version 2, avec 12 sources complètes, vue le 6 décembre 2025 à 05:46:40 UTC
(1 765 000 000 000 ms) :

<!-- exemple: index-reponse-v2 -->
```text
02 07 00 00 00 02 00 00 01 01 23 45 67 89 ab cd ef 01 23 45 67 89 ab cd ef 01 23 45 67 00 10 75 62 75 6e 74 75 2d 32 36 2e 30 34 2e 69 73 6f 00 00 00 01 2a 05 f2 00 00 00 00 01 00 03 69 73 6f 00 00 00 00 0c 00 00 01 9a f2 32 b2 00
```

Page de l'index eMule, requête id 7 depuis le début :

<!-- exemple: index-emule-requete -->
```text
04 07 00 00 00 01 00 00 00 00 00 00 00 00
```

Réponse id 7 : un fichier `ubuntu-26.04.iso` de MD4 `0123456789abcdef0123456789abcdef`,
5 000 000 000 octets, 12 sources dont 3 complètes, vu le 6 décembre 2025 à 05:46:40 UTC ;
curseur suivant 1, rien après :

<!-- exemple: index-emule-reponse -->
```text
05 07 00 00 00 01 00 00 00 00 00 00 00 00 01 00 01 01 23 45 67 89 ab cd ef 01 23 45 67 89 ab cd ef 00 10 75 62 75 6e 74 75 2d 32 36 2e 30 34 2e 69 73 6f 00 00 00 01 2a 05 f2 00 00 00 00 0c 00 00 00 03 00 00 01 9a f2 32 b2 00
```

Refus id 7 :

<!-- exemple: index-refus -->
```text
03 07 00 00 00
```
