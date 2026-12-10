# PP-01 : reconnaissance entre clients Partage P2P

*English version: [PP-01-reconnaissance.en.md](PP-01-reconnaissance.en.md).*

- **Statut** : en service (version 1).
- **Code** : `net-ed2k/…/ed2k/Ed2kLinks.kt` (`tags()`, `isPartage`, `onKadSource`), `ModName.kt`.
- **Tests** : `PartageLinksTest`, `ModNameTest`, `EmuleAiInteropTest`, `SpecExamplesTest`.

## Motivation

Deux clients Partage P2P doivent se reconnaître dès le premier Hello pour activer leurs
extensions (messagerie, index, liaisons IPv6 et traversée de NAT), sans rien envoyer d'inconnu
aux autres clients : certains mods anti-leech pénalisent les tags qu'ils ne connaissent pas.

## Reconnaissance

Un client est reconnu comme Partage P2P si l'une des deux conditions est vraie :

1. son Hello contient le tag nommé `PPx` ;
2. sa chaîne de mod (`CT_MOD_VERSION`) commence par `Partage`.

La chaîne de mod envoyée est `Partage`, ou `Partage <nom choisi>` quand l'utilisateur choisit un
nom accepté par les règles anti-usurpation des mods courants (ponctuation limitée, pas de chaîne
contenant « emule », pas de `[` en tête). La chaîne de mod suffit à la première rencontre ; les
tags `PP*` ne sont mis dans un Hello que pour un client déjà reconnu ou déjà rencontré à la même
adresse et au même port.

## Tags du Hello

Tags nommés eD2k ordinaires (octet de type, longueur du nom `u16` LE, nom, valeur), ajoutés à la
liste de tags du Hello. Un lecteur DOIT accepter toutes les formes de chaînes d'eMule
(`TAGTYPE_STRING` et les chaînes compactes `TAGTYPE_STR1` à `TAGTYPE_STR16`).

| Tag | Type | Valeur | Présence |
|---|---|---|---|
| `PPx` | entier | version des extensions, actuellement `1` | toujours |
| `PPv6` | chaîne | `[adresse IPv6]:port`, port TCP eD2k écouté en IPv6 | si une adresse IPv6 globale joignable existe et que le réglage est actif |
| `PPnt` | chaîne | `a.b.c.d:port`, adresse UDP publique de la traversée de NAT, apprise par STUN | si la traversée de NAT est active et que STUN a répondu |

Exemples (sortie du sérialiseur de tags de jed2k) :

<!-- exemple: hello-ppx -->
```text
03 03 00 50 50 78 01 00 00 00
```

`03` : entier 32 bits ; `03 00` : nom de 3 octets ; `50 50 78` : « PPx » ; `01 00 00 00` : 1.

<!-- exemple: hello-ppv6 -->
```text
02 04 00 50 50 76 36 13 00 5b 32 30 30 31 3a 64 62 38 3a 3a 31 30 5d 3a 34 36 36 32
```

`02` : chaîne ; nom « PPv6 » ; longueur `0x13` ; « [2001:db8::10]:4662 ».

<!-- exemple: hello-ppnt -->
```text
1f 04 00 50 50 6e 74 31 39 32 2e 30 2e 32 2e 31 30 3a 34 36 36 35
```

`1f` : chaîne compacte de 15 octets (`TAGTYPE_STR15`) ; nom « PPnt » ; « 192.0.2.10:4665 ».

## Tags des sources Kad

Les mêmes tags `PPv6` et `PPnt` sont ajoutés aux sources que le client publie sur Kad pour ses
fichiers partagés. Un client qui cherche des sources et qui est lui-même derrière un pare-feu
PEUT s'en servir pour joindre une source derrière un pare-feu (type de source Kad 3, 5 ou 6) :
directement en IPv6, ou par la traversée de NAT de [PP-05](PP-05-traversee-nat-udp.md). Les
autres clients ignorent ces tags.

## Sécurité

- `PPv6` et `PPnt` révèlent une adresse joignable ; ils ne sont publiés que si l'utilisateur
  garde ces réglages actifs (actifs par défaut) et jamais quand eMule est lié à un VPN.
- Une adresse `PPnt` reçue passe par le filtre IP et les bannissements avant toute connexion ;
  ce n'est pas encore le cas d'une adresse `PPv6`, ni des connexions IPv6 entrantes (problème
  ouvert).
- La reconnaissance **n'authentifie pas** : n'importe quel client peut envoyer `PPx` ou une chaîne
  de mod commençant par `Partage`. Elle évite seulement d'envoyer des paquets inconnus aux autres
  clients ; aucune décision de sécurité ne doit en dépendre.
