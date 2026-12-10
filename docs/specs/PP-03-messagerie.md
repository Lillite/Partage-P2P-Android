# PP-03 : messagerie entre clients Partage P2P (`OP_PPCHAT`)

*English version: [PP-03-messagerie.en.md](PP-03-messagerie.en.md).*

- **Statut** : en service (version 1).
- **Code** : `core/…/core/chat/ChatCodec.kt` (format), `net-ed2k/…/ed2k/Community.kt`
  (transport, accusés, salons), `core/…/core/chat/Outbox.kt` (file d'envoi).
- **Tests** : `ChatTest`, `MessagingTest`, `CommunityTest`, `SpecExamplesTest`.

## Motivation

Le message eD2k classique (`OP_MESSAGE`, `0x4E`) ne porte que du texte : ni identifiant, ni
heure, ni accusé de réception, ni pièce jointe. Entre deux Partage P2P, la messagerie utilise un
opcode privé du protocole étendu eMule ; avec tout autre client, `OP_MESSAGE` reste utilisé.

## Transport

- Paquet TCP eMule ordinaire : protocole `0xC5`, longueur `u32` LE, opcode `0xE8`, charge utile.
- NE DEVRAIT être envoyé qu'à un client reconnu par [PP-01](PP-01-reconnaissance.md) ; reçu d'un
  autre client, il DOIT être ignoré. L'appli applique cette règle à toutes les trames (message
  privé, salon, accusés) : envoi seulement après un Hello qui prouve un client Partage P2P,
  réception ignorée sinon (`Community.mayReceive`).
- La charge utile est une **trame** : premier octet = type, entiers en **LE**.

## Trames

### Type 1 : message

| Champ | Taille | Contenu |
|---|---|---|
| type | `u8` | `1` |
| id | `i64` | identifiant du message, non nul, choisi par l'expéditeur |
| heure d'envoi | `i64` | millisecondes depuis 1970 (UTC) |
| texte | `u16` + octets | UTF-8, 4 000 octets au plus |
| pièces jointes | `u8` | nombre, 10 au plus |
| pour chaque pièce jointe | | empreinte : `u8` + ASCII (MD4 eD2k, 32 caractères hexadécimaux) ; taille : `i64` ; nom : `u16` + UTF-8 (255 caractères au plus) ; type MIME : `u8` + ASCII |
| salon | `u8` + octets | UTF-8, 64 caractères au plus ; longueur `0` = message privé. Champ facultatif en fin de trame : absent, il vaut « message privé » |

Le destinataire DOIT répondre par une trame de type 2 portant cet id, **avant** tout filtrage
(anti-spam, blocage) : l'expéditeur cesse ainsi de renvoyer. Un message dont l'id est déjà connu
de la conversation (renvoi après perte de l'accusé) est ignoré. Une trame avec un id nul, plus de
10 pièces jointes ou une longueur qui dépasse la trame est ignorée.

### Types 2 et 3 : accusés « reçu » et « lu »

| Champ | Taille | Contenu |
|---|---|---|
| type | `u8` | `2` reçu, `3` lu |
| nombre | `u8` | nombre d'ids (200 au plus) |
| ids | `i64` × nombre | messages concernés |

L'accusé « lu » est facultatif : l'utilisateur PEUT le couper ; il n'est alors jamais envoyé.

## Comportement

- **File d'envoi.** Un message privé non acquitté reste en file et est renvoyé (même après un
  redémarrage) ; les deux clients doivent être en ligne en même temps.
- **Pièces jointes.** Le fichier n'est pas dans la trame : il est partagé par eD2k au seul
  correspondant (empreinte autorisée pour son empreinte d'utilisateur) et téléchargé par
  l'empreinte. Un nom reçu perd tout chemin et tout caractère de contrôle.
- **Salons.** Un message de salon est envoyé une fois à chaque membre de l'annuaire qui a
  rejoint ce salon (tag `PPdr`, [PP-02](PP-02-annuaire-kad.md)) et n'est pas derrière un pare-feu,
  200 membres au plus, sans file d'envoi ni renvoi (conversation en direct). Un client qui n'a pas
  rejoint le salon l'ignore.

## Exemples

Message « Salut », id `0x0102030405060708`, envoyé le 10 décembre 2025 à 10:00 UTC
(`1765360800000` ms) :

<!-- exemple: chat-message -->
```text
01 08 07 06 05 04 03 02 01 00 11 b4 07 9b 01 00 00 05 00 53 61 6c 75 74 00 00
```

Le même message dans le salon « linux » :

<!-- exemple: chat-salon -->
```text
01 08 07 06 05 04 03 02 01 00 11 b4 07 9b 01 00 00 05 00 53 61 6c 75 74 00 05 6c 69 6e 75 78
```

Message sans texte avec une pièce jointe `photo.jpg` (123 456 octets, `image/jpeg`) :

<!-- exemple: chat-piece-jointe -->
```text
01 08 07 06 05 04 03 02 01 00 11 b4 07 9b 01 00 00 00 00 01 20 30 31 32 33 34 35 36 37 38 39 61 62 63 64 65 66 30 31 32 33 34 35 36 37 38 39 61 62 63 64 65 66 40 e2 01 00 00 00 00 00 09 00 70 68 6f 74 6f 2e 6a 70 67 0a 69 6d 61 67 65 2f 6a 70 65 67 00
```

Accusé « lu » des messages 1 et 2 :

<!-- exemple: chat-lu -->
```text
03 02 01 00 00 00 00 00 00 00 02 00 00 00 00 00 00 00
```

## Sécurité

- Les messages ne sont pas chiffrés par cette extension ; ils profitent de l'obfuscation eMule
  du lien TCP quand elle est active. Ne pas y faire passer de secrets.
- Les filtres (blocage, anti-spam, captcha) s'appliquent après l'accusé « reçu ».
