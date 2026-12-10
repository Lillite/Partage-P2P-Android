# PP-05 : traversée de NAT par UDP et liaison IPv6 entre clients Partage P2P

*English version: [PP-05-traversee-nat-udp.en.md](PP-05-traversee-nat-udp.en.md).*

- **Statut** : en service (version 1).
- **Code** : `net-ed2k/…/ed2k/NatTraversal.kt` (`Stun`, `NatTraversal`, `UdpStream`),
  `Ipv6Link.kt`, `PeerBridge.kt`, `Ed2kLinks.kt`.
- **Tests** : `NatTraversalTest` (dont pertes de paquets volontaires), `PartageLinksTest`,
  `EmuleQtIpv6Test`, `SpecExamplesTest`.

## Motivation

Deux clients eD2k à ID basse (derrière un NAT ou un CGNAT d'opérateur mobile) ne peuvent pas se
joindre. Entre deux Partage P2P, deux chemins le permettent, dans l'esprit du NAT-T de NeoMule :
IPv6 (où l'opérateur filtre rarement l'entrant), ou le perçage de NAT par UDP suivi d'un flux
fiable sur UDP. Dans les deux cas, le flux est remis à jed2k qui y parle le protocole eD2k
ordinaire. L'interopérabilité avec le NAT-T d'eMuleAI est un autre mécanisme, décrit dans
[PROTOCOLES.md](../PROTOCOLES.md).

## Découverte

- Chaque client apprend son adresse UDP publique par **STUN** (requête « binding » du
  [RFC 5389](https://www.rfc-editor.org/rfc/rfc5389)), au démarrage puis toutes les 4 minutes,
  ce qui entretient aussi la correspondance du NAT.
- Il l'annonce dans le tag `PPnt` (Hello et sources Kad, [PP-01](PP-01-reconnaissance.md)), et son
  adresse IPv6 dans `PPv6`.
- Le port UDP de la traversée vaut par défaut le port TCP eD2k + 3.

## Rendez-vous

1. Le client qui télécharge, derrière un pare-feu, trouve une source Kad pare-feu portant `PPnt`.
2. Il demande au **buddy Kad** de la source de lui relayer un `OP_CALLBACK` ordinaire ; le champ
   de port TCP de ce rappel porte son **port UDP public** de traversée.
3. À la réception du rappel relayé, la source envoie 20 paquets `PUNCH` de rôle « sonde » (un
   toutes les 500 ms) vers l'adresse du demandeur, pour ouvrir son propre NAT.
4. Le demandeur envoie un `PUNCH` de rôle « initiateur » toutes les 200 ms, 20 s au plus,
   jusqu'à un `PUNCH_ACK` ou une première donnée.

## Paquets

Tous les paquets commencent par un en-tête de 6 octets, entiers **BE** :

| Champ | Taille | Contenu |
|---|---|---|
| tête | `u8` | `0xA9` |
| type | `u8` | voir ci-dessous |
| flux | `i32` | identifiant du flux, tiré au hasard par l'initiateur (`0` pour une sonde) |

| Type | Nom | Corps |
|---|---|---|
| `1` | `PUNCH` | empreinte d'utilisateur (16 octets), rôle `u8` : `0` initiateur, `1` sonde |
| `2` | `PUNCH_ACK` | empreinte d'utilisateur (16 octets) |
| `3` | `DATA` | numéro de segment `i32` (à partir de 0), données (au plus la taille de paquet moins 10 octets) |
| `4` | `ACK` | prochain segment attendu `i32`, fenêtre de réception `u16` (en unités de 1 200 octets, quelle que soit la taille de paquet), puis facultatif : masque d'acquittement sélectif `i64` (bit *i* = segment attendu + 1 + *i* déjà reçu) |
| `5` | `FIN` | numéro de segment `i32` : fin du flux à ce rang |
| `6` | `KEEP` | vide ; envoyé après 15 s sans paquet envoyé |

Un `PUNCH` de rôle sonde n'ouvre que le NAT : le destinataire NE DOIT PAS créer de flux. Un
`PUNCH` initiateur crée le flux (32 flux au plus) et reçoit un `PUNCH_ACK`. Un datagramme STUN
(premier octet de la forme `00xxxxxx` et cookie magique `0x2112A442`) reçu sur le même port est
traité comme réponse STUN.

## Flux fiable

- Segments numérotés, acquittement cumulatif avec fenêtre, acquittement sélectif sur 64 segments.
- Retransmission après RTO (estimation RTT façon TCP, règle de Karn, RTO de 200 ms à 10 s) ou
  après trois acquittements en double ; 12 essais au plus par segment.
- Fenêtre de congestion façon TCP : démarrage lent depuis 4 segments, puis +1 par fenêtre ;
  moitié sur retransmission rapide, retour à 2 segments sur expiration du RTO ; 512 segments au
  plus.
- Taille de paquet réglable (576 à 1 472 octets, 1 300 par défaut, sous tous les MTU courants).
- 60 s sans aucun paquet ferment le flux.

## Exemples

`PUNCH` initiateur, flux `0x01020304`, empreinte `00 01 … 0f` :

<!-- exemple: natt-punch -->
```text
a9 01 01 02 03 04 00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 00
```

Segment 0 portant « AB » :

<!-- exemple: natt-data -->
```text
a9 03 01 02 03 04 00 00 00 00 41 42
```

Acquittement : segment 1 attendu, fenêtre de 64 unités (de 1 200 octets), puis le même avec les segments 2 et 4
déjà reçus (masque `0b101`) :

<!-- exemple: natt-ack -->
```text
a9 04 01 02 03 04 00 00 00 01 00 40
```

<!-- exemple: natt-ack-sack -->
```text
a9 04 01 02 03 04 00 00 00 01 00 40 00 00 00 00 00 00 00 05
```

## Liaison IPv6

Un client qui a une adresse IPv6 globale écoute sur son port TCP eD2k en IPv6 et l'annonce dans
`PPv6` (`[adresse]:port`). Un autre Partage P2P à ID basse PEUT s'y connecter directement ; le
flux TCP est le protocole eD2k ordinaire. Aucun format de paquet propre.

## Sécurité

- Les deux mécanismes sont coupés quand eMule est lié à un VPN (aucun trafic hors du tunnel).
- Les adresses de la traversée UDP passent par le filtre IP et les bannissements ; pas encore la
  liaison IPv6 (problème ouvert). Le nombre de flux est borné.
- Le contenu du flux est le protocole eD2k ordinaire, avec son obfuscation éventuelle.
