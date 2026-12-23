# Contributions interdites / Forbidden contributions

*English version below.*

## Règle

Toutes les fonctionnalités de triche, d'usurpation ou malveillantes sont **strictement interdites**.
Si elles sont proposées, elles conduiront à un **blocage définitif** du dépôt pour leur auteur.

Toute fonctionnalité, ou tout élément, qui serait là pour nuire à un réseau ou à une communauté
est strictement interdit.

Cette règle vaut pour les pull requests, les tickets, les discussions, les commentaires, les
greffons, les scripts et les liens vers du code extérieur.

## Exemples (liste non limitative)

**Triche**

- faux ratio, faux envoi, statistiques gonflées envoyées à un tracker ;
- envoi nul ou bridé caché (« zéro upload ») alors que le client annonce partager ;
- fausses annonces (faux pairs, fausses pièces, « lazy bitfield » trompeur), fausses sources eD2k ;
- vol de crédits eMule, contournement des files d'attente ou des systèmes d'équité ;
- contournement des règles d'un tracker privé (ratio, limites, interdictions).

**Usurpation**

- se faire passer pour un autre client ou un autre mod (identifiant de client BitTorrent, nom ou
  version de mod eMule, userhash d'un autre utilisateur) ;
- usurper l'identité d'un utilisateur, d'un serveur, d'un tracker ou d'un nœud Kad/DHT ;
- fausses clés de signature, faux fichiers d'empreintes.

**Nuisance aux réseaux et aux communautés**

- spam (messages, annonces, publications), y compris vers des clients eMule pris au hasard ;
- surcharge volontaire de trackers, serveurs, nœuds DHT ou Kad, sites de recherche ;
- attaques (déni de service, empoisonnement de DHT ou de Kad, attaques Sybil, injection de
  faux fichiers ou de faux résultats) ;
- contournement de bannissement, de blocage, de limite anti-abus ou de captcha ;
- collecte ou publication d'informations privées : utilisateurs, adresses IP, passkeys,
  contenu ou existence de communautés privées qui veulent rester discrètes ;
- logiciels malveillants, portes dérobées, pistage, envoi de données sans consentement.

## Sanction

La pull request est fermée sans fusion, le ticket ou la discussion est fermé, et l'auteur est
bloqué définitivement du dépôt. Aucune exception, quel que soit l'intérêt annoncé de la fonction.

Les fonctions de **défense** (anti-leecher, filtrage IP, détection de faux, bannissement des
clients qui trichent) sont bienvenues : elles protègent les réseaux. Une détection ne coupe que
notre propre envoi, jamais le téléchargement d'un autre utilisateur.

Le [modèle de pull request](../.github/pull_request_template.md) comporte une case à cocher qui confirme
que la contribution respecte cette règle ; la relecture de chaque PR la vérifie. Les formulaires de ticket et de discussion en ont une aussi, obligatoire. Les pull requests de contributeurs extérieurs ne sont jamais fusionnées automatiquement :
elles sont relues, y compris sous l'angle de la sécurité, puis le mainteneur décide.

---

## Rule

All cheating, spoofing or malicious features are **strictly forbidden**. Proposing one leads to
a **permanent block** of its author from the repository.

Any feature or element whose purpose is to harm a network or a community is strictly forbidden.

This rule applies to pull requests, issues, discussions, comments, plugins, scripts and links to
external code.

## Examples (non-exhaustive)

**Cheating**

- fake ratio, fake upload, inflated statistics reported to a tracker;
- hidden zero or throttled upload while the client claims to share;
- fake announces (fake peers, fake pieces, deceptive "lazy bitfield"), fake eD2k sources;
- eMule credit theft, bypassing upload queues or fairness systems;
- bypassing the rules of a private tracker (ratio, limits, bans).

**Spoofing**

- impersonating another client or mod (BitTorrent peer ID, eMule mod name or version, another
  user's userhash);
- impersonating a user, server, tracker or Kad/DHT node;
- fake signing keys, fake hash files.

**Harming networks and communities**

- spam (messages, announces, publications), including to random eMule clients;
- deliberate overload of trackers, servers, DHT or Kad nodes, search sites;
- attacks (denial of service, DHT or Kad poisoning, Sybil attacks, injection of fake files or
  fake results);
- evading bans, blocks, anti-abuse limits or captchas;
- collecting or publishing private information: users, IP addresses, passkeys, content or
  existence of private communities that wish to stay discreet;
- malware, backdoors, tracking, sending data without consent.

## Sanction

The pull request is closed without merging, the issue or discussion is closed, and the author
is permanently blocked from the repository. No exception, whatever the claimed benefit.

**Defensive** features (anti-leecher, IP filtering, fake detection, banning cheating clients)
are welcome: they protect the networks. A detection only stops our own upload, never another
user's download.

The [pull request template](../.github/pull_request_template.md) has a checkbox confirming
that the contribution follows this rule; the review of every PR checks it. The issue and discussion forms have one too, mandatory.
Pull requests from external contributors are never merged automatically: they are reviewed,
including for security, and then the maintainer decides.
