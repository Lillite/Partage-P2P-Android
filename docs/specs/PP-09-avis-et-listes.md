# PP-09 : avis signés et listes de torrents dans les DHT

*English version: [PP-09-avis-et-listes.en.md](PP-09-avis-et-listes.en.md).*

- **Statut** : en service (version 1), lot 5b (LF-13, LF-14).
- **Code** : `net-bittorrent/…/bittorrent/social/` (`ReviewCodec`, `TorrentListCodec`, `MiniBencode`,
  `TorrentFriends`), `TorrentEngine` (section « LF-13, LF-14 »), `vuze/VuzeService.putValue` et `valuesOf`.
- **Tests** : `SocialCodecsTest`, `ReviewsEngineTest` (sessions libtorrent réelles sur la machine),
  `AvisAnnuaireEcranTest` (émulateur).

## Motivation

Donner une note et un avis à un torrent, et montrer sa liste de torrents publics aux membres qui la
suivent, **sans serveur** : tout passe par la DHT BitTorrent (éléments mutables BEP 44) et par la DHT
de Vuze et BiglyBT ([PP-07](PP-07-dht-vuze.md)), qui garde une valeur par auteur sous une même clé.

## Clés

1. L'appli garde une graine ed25519 de 32 octets scellée par le coffre du téléphone (celle des
   torrents mutables, `mutable-cle.bin`).
2. Chaque usage a sa propre clé, tirée de cette graine : graine d'usage = SHA-256(graine + nom), avec
   le nom `partage-avis` pour les avis et `partage-torrents` pour la liste. Un avis ne peut donc pas
   être relié par sa clé aux liens mutables publiés, ni à la liste, sauf quand le membre donne
   lui-même sa clé d'avis dans sa liste (champ `a`).

## Avis (LF-13)

### Clé du torrent et cible

- La **clé du torrent** est son empreinte v1 (20 octets). Un torrent v2 seul n'a pas d'avis.
- La clé DHT Vuze des avis est `clé du torrent + "partage-avis"` (32 octets) ; la DHT Vuze la
  hache en SHA-1, donc la cible est **SHA-1(clé du torrent + « partage-avis »)**.
- Dans la DHT BitTorrent, chaque auteur publie un élément mutable BEP 44 sous sa clé d'avis, avec
  pour sel cette même cible (20 octets). Sa valeur est l'enregistrement ci-dessous, en chaîne
  bencodée.

### Enregistrement

Le même enregistrement circule partout (DHT Vuze, BEP 44, et Kad quand l'annuaire Kad le portera).
Taille maximale : 512 octets (une valeur de la DHT Vuze).

| Champ | Taille | Contenu |
|---|---|---|
| version | 1 | `1` |
| étoiles | 1 | 1 à 5 |
| date | 4 | secondes depuis 1970, `u32` gros-boutiste |
| auteur | 32 | clé publique ed25519 d'avis de l'auteur |
| longueur | 2 | longueur du texte en octets, `u16` gros-boutiste, 408 au plus |
| texte | variable | UTF-8, 400 caractères au plus, sans caractère de contrôle (sauts de ligne permis) |
| signature | 64 | ed25519 de `"partage-avis"` + clé du torrent (20 octets) + tous les octets avant la signature |

### Lecture

Un lecteur DOIT :

1. refuser un enregistrement de taille incohérente, de version inconnue, ou dont les étoiles ne
   sont pas de 1 à 5 ;
2. vérifier la signature avec la clé de l'auteur **et la clé du torrent lu** (un avis d'un autre
   torrent ne passe pas) ;
3. garder un seul avis par auteur, le plus récent ;
4. écarter les avis qui contiennent un mot indésirable (liste intégrée et mots de l'utilisateur,
   après le pliage des lettres trompeuses de `SpamTraps`).

L'appli republie ses avis toutes les heures tant qu'elle tourne (un élément BEP 44 vit environ deux
heures, une valeur de la DHT Vuze 8 heures).

## Liste de torrents (LF-14)

- La liste est publiée en pages, chacune un élément mutable BEP 44 sous la clé de liste du membre,
  de sel `partage-torrents-N` (N à partir de 0), 64 pages au plus.
- Valeur de chaque page (1000 octets au plus, dictionnaire bencodé aux clés triées) :
  - `n` : nombre de pages ;
  - `t` : liste de `[empreinte v1 (20 octets), taille (entier), nom (UTF-8, 60 octets au plus)]` ;
  - `a` (page 0 seulement) : la clé publique d'avis du membre (32 octets), pour lire ses avis.
- La liste ne contient **jamais** un torrent privé, ni un torrent tenu hors de la DHT (I2P, DHT
  coupée), ni un torrent v2 seul.
- Le lien partagé est `partagep2p:torrents:` suivi des 64 caractères hexadécimaux de la clé de
  liste. La publication est volontaire et coupée par défaut (réglage `torrentDirectory`) ; elle est
  refaite quand la liste change et toutes les heures.

### Exemple

Une page seule, un torrent d'empreinte `0102…14`, taille 1000, nom « a » :

```text
d1:ni1e1:tll20:<20 octets 01 02 … 14>i1000e1:aeee
```

## Lien avec l'annuaire Kad

Un membre inscrit à l'annuaire Partage P2P ([PP-02](PP-02-annuaire-kad.md)) qui publie sa liste
donne aussi sa clé de liste sur sa fiche, dans le tag `PPdk` (64 caractères hexadécimaux
minuscules). Sa liste est alors reliée à son pseudo de l'annuaire ; l'écran du réglage le dit avant
qu'il le mette. La fiche ne porte plus ce tag dès qu'il coupe la publication de sa liste. Le bouton
« Voir ses torrents » de la fiche suit le membre et ouvre sa liste.

## Racines de fichiers (LF-17)

Pour que l'onglet « Semblables » d'un autre utilisateur trouve un torrent qui contient le même
fichier sous un autre nom, chaque torrent public hybride (v1 et v2) de la liste dit, dans la DHT Vuze,
sous la racine BEP 52 de chacun de ses plus gros fichiers (au plus 8, de 1 Mio et plus) : « ce
fichier est dans tel torrent ». La valeur est remise toutes les 4 heures, comme les avis (une valeur
vit 8 heures dans la DHT Vuze), et dès qu'un torrent arrive dans la liste. La DHT Vuze ne garde
qu'une valeur par émetteur et par clé : quand deux torrents de la liste ont le même fichier, c'est le
plus gros torrent qui est dit.

- Clé : les 32 octets de la racine suivis de `partage-racine` en ASCII ; la cible DHT est son SHA-1.
- Valeur : version (1 octet, 1), empreinte v1 du torrent (20 octets), taille totale du torrent
  (u64 gros-boutiste), longueur du nom (1 octet) puis le nom en UTF-8, 200 octets au plus, coupé
  entre deux caractères. Toute autre longueur, version ou empreinte nulle est ignorée. À la lecture,
  20 valeurs au plus sont gardées par racine, les caractères de contrôle et de direction sont
  retirés du nom, et un nom qui contient un mot indésirable ou un lien est écarté.

Une valeur est une affirmation, pas une preuve : la ligne s'affiche comme « contenu annoncé par un
autre utilisateur », jamais comme « même contenu », et c'est libtorrent qui vérifie chaque pièce
une fois le torrent ajouté. L'onglet montre aussi la moyenne des étoiles des avis de chaque torrent
trouvé (au plus 20 torrents, lus dans la DHT Vuze). Rien n'est cherché quand le torrent de
départ est privé, I2P ou sans DHT, ni pour une ligne de l'historique (ses drapeaux ne sont plus
connus) ou un torrent de la liste qui ne peut pas sortir. La liste locale s'affiche tout de suite ;
les recherches dans la DHT Vuze durent 20 secondes au plus.

## Torrents privés

Rien ne part dans une DHT pour un torrent privé : pas d'avis écrit, pas d'avis lu (la lecture
révélerait l'intérêt pour ce torrent), pas de ligne dans la liste, pas de racine de fichier dite ni
cherchée (LF-23).

## Sécurité et vie privée

- Un avis et une liste sont publics : tout nœud des DHT peut les lire. La clé d'avis ne donne pas
  l'identité eMule du membre. Elle n'est pas anonyme pour autant : dans la DHT Vuze, une valeur
  porte le contact de celui qui l'a écrite (adresse IP et port, comme toute valeur de cette DHT),
  et les nœuds qui gardent l'avis peuvent donc relier la clé d'avis à cette adresse. Dans la DHT
  BitTorrent (BEP 44), le nœud qui reçoit l'élément voit aussi l'adresse de l'envoyeur.
- Une date d'avis plus d'un jour dans le futur est refusée, pour qu'un auteur ne garde pas son
  avis en tête de liste.
- Les avis qui contiennent un lien ou un mot indésirable sont écartés (même filtre qu'eMule) ;
  les noms d'une liste suivie qui contiennent un mot indésirable aussi.
- Cadences : un avis est remis toutes les heures dans la DHT BitTorrent et toutes les 4 heures
  dans la DHT Vuze ; une liste modifiée n'est remise qu'au plus toutes les 15 minutes, et
  seulement ses pages changées ; un envoi raté est retenté 15 minutes plus tard.
- Une signature fausse, ou valable pour un autre torrent, est écartée.
- Un nœud peut refuser de garder une valeur, ou en garder une vieille : l'appli prend la plus
  récente par auteur.
