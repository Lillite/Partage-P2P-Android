# Sites publics de recherche

[English version](sources-publiques.en.md)

Cette page dit comment Partage P2P choisit, interroge et marque les sites publics de recherche de
torrents, de tous les pays et de toutes les langues (cahier RS, lot 20). Elle ne parle que de sites
publics : les sites qui demandent un compte sont traités à part, et aucun n'est nommé ici.

## D'où viennent les sites

- **La liste publique de Prowlarr**, relue chaque semaine par l'appli : une définition par site
  (adresse, page de recherche, lecture des résultats), plus quelques définitions de Jackett qui
  manquent à Prowlarr.
- **Les définitions écrites pour l'appli**, pour les sites que Prowlarr et Jackett lisent par du
  code plutôt que par une définition. Elles sont écrites à neuf : le code de Jackett (GPL-2.0
  seule) n'est pas recopié.
- **Les sources intégrées** (The Pirate Bay, YTS, Internet Archive, LimeTorrents, Knaben,
  Torrents-CSV, BTDigg, Bitsearch…), interrogées par leur propre code.

## Par langue et par pays

L'écran des sites (Recherche › Sites) range les sites par langue, la plus fournie d'abord, puis par
pays quand une langue en a plusieurs (« Portugais (Brésil) »). Une langue choisie filtre la liste,
avec « Tout allumer » et « Tout éteindre ». « Tout allumer » n'allume jamais un site à compte, un
site éteint exprès, un site pour adultes ni un site marqué comme copie douteuse : chacun reste à
un geste.

## Les sites allumés par défaut

- La liste fixe de l'appli, vérifiée à la main (elle compte aussi quelques sites de jeux en
  « repack »).
- Plus chaque site public que la sonde du lundi conseille : vivant, réponse médiane de 8 s au plus,
  au moins deux réponses sur trois, pas pour adultes, sans signe de fausse copie.
- Jamais parmi les sites ajoutés par la sonde : un site à compte, une source déjà intégrée
  (interrogée une seule fois), un site pour adultes, un site de logiciels piratés, un site joignable
  seulement par I2P ou seulement en HTTP. Ces sites restent dans la liste, et chacun s'allume à la
  main.
- Dès que l'utilisateur allume ou éteint un site, la liste entière de ses sites ne suit plus la
  sonde : les sites conseillés plus tard ne s'ajoutent plus d'eux-mêmes, et rien n'est éteint à sa
  place.

## La sonde du lundi

Le robot `sites-publics.yml` essaie chaque lundi la page d'accueil de chaque site public : trois
demandes au plus par site, deux secondes d'écart, huit sites en même temps, une demi-heure au plus
en tout. Il ne contourne aucun défi anti-robots : un site qui en montre un est noté « navigateur
nécessaire ». Il publie `sites-publics.json` sur la branche `donnees-sites`, que l'appli lit avec
sa liste de la semaine. Un relevé qui ne ressemble pas aux vrais sites (moins de 30 % de sites
vivants, plus de 40 % de signes de copie, moitié moins de sites que la semaine passée) n'est pas
publié, et un ticket le dit.

## Les fausses copies

La sonde relève trois signes : la page part sur un domaine qui n'est dans aucune adresse du site,
elle propose un programme à installer (.exe, .msi, .dmg, .scr, .bat), ou elle n'a aucun lien
magnet ni .torrent. Un site qui en montre un est éteint par défaut et marqué « Copie douteuse
possible ». Pour un site de la liste fixe, seul le programme à installer compte. Aucun site n'est
retiré de la liste pour ces signes : l'utilisateur garde le dernier mot. Seuls quelques clones
connus de sites fermés, qui se font passer pour l'original, sont bloqués pour de bon.

## La politesse

Chaque site public reçoit une demande à la fois, deux secondes au moins entre deux. Après une
réponse « trop de demandes » (429) ou « service indisponible » (503), le site se repose une
minute, puis le double à chaque nouvelle réponse de ce genre, jusqu'à une heure. La pause est
gardée d'un lancement à l'autre.

## Ce qui n'est jamais montré

Un nom de contenu pédocriminel n'est jamais montré, ni dans la recherche, ni dans le Flux, ni dans
l'index, quelle que soit la source, sans aucun réglage pour le changer.
