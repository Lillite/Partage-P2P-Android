# ADR 0009 : Valeurs par défaut au maximum utile

*English version: [0009-valeurs-par-defaut-au-maximum-utile.en.md](0009-valeurs-par-defaut-au-maximum-utile.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Les clients pair-à-pair livrent souvent des réglages prudents que l'utilisateur doit relever lui-même. Le mainteneur ne veut rien avoir à toucher, sans pour autant planter ni surcharger le téléphone.

## Décision

Sources, pairs, connexions, recherches et débits sont réglés par défaut au maximum utile. Seuls restent les garde-fous réels : mémoire, nombre de sockets (notamment derrière le CGNAT d'un opérateur mobile), bannissement par les serveurs et trackers. La pause en batterie faible vaut « Jamais » par défaut. Les réglages enregistrés avant la règle migrent une seule fois sans écraser un choix de l'utilisateur.

## Conséquences

- Profils BitTorrent « Vitesse maximale » (7 Go de mémoire et plus) ou « Équilibré » au premier lancement ; « Données mobiles » garde tout au maximum sauf le nombre de connexions.
- Chaque limite restante est expliquée dans l'appli.

## Options écartées

- Réglages prudents par défaut : l'utilisateur rate des sources et des fichiers.
- Aucune limite : épuisement des ports, de la mémoire ou bannissement.

## Références

[REGLAGES.md](../REGLAGES.md), `Prefs.kt` (`maxed`, `unlimited`), `BtSettings.preset`.
