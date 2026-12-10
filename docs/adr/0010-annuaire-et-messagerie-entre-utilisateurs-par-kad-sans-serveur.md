# ADR 0010 : Annuaire et messagerie entre utilisateurs par Kad, sans serveur

*English version: [0010-annuaire-et-messagerie-entre-utilisateurs-par-kad-sans-serveur.en.md](0010-annuaire-et-messagerie-entre-utilisateurs-par-kad-sans-serveur.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Les utilisateurs de Partage P2P veulent se trouver, se parler et partager entre eux. Écrire à des clients eMule pris au hasard serait du spam ; le protocole ne donne pas la liste des connectés d'un serveur.

## Décision

Annuaire à inscription volontaire : la fiche est publiée dans Kad sous un mot-clé propre à l'appli, chaque champ est choisi par l'utilisateur (défaut discret : pseudo et nombre de fichiers). Messagerie et échange d'index passent par des opcodes privés du protocole étendu d'eMule, entre clients Partage P2P seulement. Aucun serveur central.

## Conséquences

- Aucune infrastructure à héberger, aucune donnée centralisée.
- Les deux correspondants doivent être en ligne en même temps ; la file d'envoi réessaie seule.
- Ces extensions sont spécifiées publiquement pour que d'autres clients puissent les implémenter : [docs/specs](../specs/README.md) (PP-02 annuaire, PP-03 messagerie, PP-04 échange d'index).

## Options écartées

- Serveur central d'annuaire : coût, point de défaillance, données centralisées.
- Messages aux inconnus du réseau eMule : spam, interdit par [INTERDITS.md](../INTERDITS.md).

## Références

`net-ed2k/…/Directory.kt`, `IndexExchange.kt`, `core/chat/`.
