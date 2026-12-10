# ADR 0008 : Trackers privés : recherche seule et protections automatiques

*English version: [0008-trackers-prives-recherche-seule-et-protections-automatiques.en.md](0008-trackers-prives-recherche-seule-et-protections-automatiques.en.md).*

- Date : 9 déc. 2026
- Statut : acceptée

## Contexte

Les trackers privés exigent un ratio, interdisent la découverte de pairs hors du tracker (BEP 27) et bannissent les clients trop insistants. Une erreur de l'appli peut coûter son compte à l'utilisateur.

## Décision

Un tracker privé sert à la **recherche seulement** : se connecter ne lance aucun téléchargement. Toute automatisation (RSS, recherches enregistrées) est coupée par défaut pour ces sites et s'active flux par flux. Une requête à la fois par site, pauses doublées sur 429 ou 503 (30 min à 24 h), plancher de 30 min et `ttl` respectés pour le RSS. Un torrent est « privé » s'il porte le drapeau ou si son tracker est dans la liste des trackers privés connus : DHT, PEX, LSD, perçage de NAT (correctif 0005) et ajout de trackers sont alors coupés.

## Conséquences

- But visé : que l'appli ne soit jamais la cause d'un bannissement ; l'utilisateur garde la main sur son ratio. Les règles ci-dessus réduisent ce risque sans pouvoir garantir le comportement de chaque site.
- La liste des domaines privés est tirée des définitions publiques de Prowlarr et mise à jour par un robot ; la documentation publique ne nomme aucun de ces sites.

## Options écartées

- Traiter les trackers privés comme les publics : risque de bannissement.
- Ne rien proposer pour eux : les utilisateurs perdraient la recherche unifiée.

## Références

[ORIGINES.md](../ORIGINES.md) (RE-22, PR-20), `core/…/PrivateTrackers.kt`, `PrivateTrackersSafetyTest`.
