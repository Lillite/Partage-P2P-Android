# Famille RE de docs/ORIGINES.md

Recherche : sites, moteurs, bases de médias (numérotation RE créée ici) (9 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| RE-1 |Knaben (méta-moteur : 1337x, TPB, RuTracker, Nyaa…), API jusqu'à 10 000 résultats | Knaben | — | — | Knaben | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait (PR 5 / PR 14) |
| RE-2 |The Pirate Bay (apibay) | The Pirate Bay | — | — | The Pirate Bay | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait (avant le 9 déc.) |
| RE-3 |Torrents-CSV (index DHT, API) | Torrents-CSV | — | — | Torrents-CSV | DHT | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait |
| RE-4 |BTDigg, Bitsearch, BT4G (index DHT) | BTDigg, Bitsearch, BT4G | — | — | BTDigg, Bitsearch, BT4G | DHT | search (Cardigann, sources, media) + core | Combine : BTDigg + Bitsearch + BT4G | Réimplémentation | Fait, PR 5 |
| RE-5 |YTS (miroirs yts.pw/bz/gg/lt/am/mx) | YTS | — | — | YTS | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait |
| RE-6 |Internet Archive, Academic Torrents | Internet Archive | — | — | Internet Archive | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 14 |
| RE-7 |LimeTorrents, TorrentDownloads | LimeTorrents | — | — | LimeTorrents | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait |
| RE-8 |Nyaa, AnimeTosho (Torznab sans clé) | Nyaa, AnimeTosho | — | — | Nyaa, AnimeTosho | — | search (Cardigann, sources, media) + core | Combine : Nyaa + AnimeTosho | Réimplémentation | Fait, PR 14 / PR 26 |
| RE-9 |EZTV, SubsPlease, TheRarBG, Rutor, Tokyo Toshokan (sources directes) | EZTV | — | — | EZTV | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 14 |
| RE-10 |Moteur Cardigann : 581 définitions YAML de Prowlarr téléchargées (jamais embarquées), Jackett en secours | Prowlarr, Jackett, Cardigann | — | — | Prowlarr, Jackett, Cardigann | — | search (Cardigann, sources, media) + core | Combine : Prowlarr + Jackett + Cardigann | Définitions YAML de Prowlarr/Indexers (aucune licence indiquée) téléchargées par le téléphone, jamais embarquées | Fait, PR 14 |
| RE-11 |44 trackers natifs réécrits (moteurs de sites Gazelle, UNIT3D et apparentés) d'après les indexeurs C# de Prowlarr | Prowlarr | — | — | Prowlarr | — | search (Cardigann, sources, media) + core | — | Réécrit en Kotlin d'après le code C# de Prowlarr (GPL-3.0, compatible) | Fait, PR 14 |
| RE-12 |Page de vérification intégrée (Cloudflare, captcha, connexion), cookies scellés | Mihon, FlareSolverr | — | — | Mihon, FlareSolverr | — | search (Cardigann, sources, media) + core | Combine : Mihon + FlareSolverr | Méthode de Mihon (Apache-2.0) | Fait, PR 14 |
| RE-13 |PeerTube (Sepia Search et instances) | PeerTube | — | — | PeerTube | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 14 |
| RE-14 |Source bitmagnet (serveur personnel) | bitmagnet | — | — | bitmagnet | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 14 |
| RE-15 |Index DHT local (sur Wi-Fi) | magnetico, bitmagnet | — | — | bitmagnet, magnetico | DHT | search (Cardigann, sources, media) + core | Combine : bitmagnet + magnetico | Réimplémentation | Fait, PR 2 / PR 7 |
| RE-16 |Index DHT partagé entre utilisateurs (annuaire, opcode 0xE7) | Conception Partage P2P | — | — | — | DHT | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 14 + PR 23 |
| RE-17 |Classement intelligent (type, saison, qualité, codec, langue) | Sonarr, Radarr | — | — | Sonarr, Radarr | — | search (Cardigann, sources, media) + core | Combine : Sonarr + Radarr | Réimplémentation | Fait, PR 14 |
| RE-18 |DNS chiffré de secours (DoH Cloudflare, Google, Quad9) | Cloudflare | — | — | Cloudflare | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 9 |
| RE-19 |Recherche paginée à la demande, Kad par pas de 300 (startPos), OP_QUERY_MORE_RESULT | aMule (Indexed.cpp), eMule | aMule, eMule | — | — | Kad, OP_QUERY_MORE_RESULT | search (Cardigann, sources, media) + core | Combine : aMule + eMule | Réimplémentation | Fait, PR 14 |
| RE-20 |Recherche vivante (s'actualise seule) et flux des nouveautés | Conception Partage P2P | — | — | — | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 26 |
| RE-21 |« Trouvé sur » sous chaque résultat | Conception Partage P2P | — | — | — | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 26 |
| RE-22 |Trackers privés = recherche seule, mode prudent anti-bannissement | Prowlarr | — | — | Prowlarr | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 14 / PR 26 |
| RE-23 |Historique des recherches | Conception Partage P2P | — | — | — | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 26 |
| RE-24 |Bases de médias sans clé : TVmaze, AniList, Kitsu, Jikan, MusicBrainz, Open Library, Google Books, Wikidata | TVmaze, AniList, Wikidata | — | — | TVmaze, AniList, Wikidata | — | search (Cardigann, sources, media) + core | Combine : TVmaze + AniList + Wikidata | Données Wikidata CC0 | Fait, PR 26 |
| RE-25 |Bases de médias à clé : TMDB, OMDb, Trakt, MyAnimeList, Discogs, Last.fm, IGDB, RAWG, Comic Vine, TheTVDB | TMDB, Trakt | — | — | TMDB, Trakt | — | search (Cardigann, sources, media) + core | Combine : TMDB + Trakt | Réimplémentation | Fait, PR 26 |
| RE-26 |AniDB en mode prudent (UDP, titres quotidiens) | AniDB | — | — | AniDB | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 26 (client AniDB à enregistrer par le mainteneur) |
| RE-27 |Fichiers IMDb en option (Wi-Fi) | IMDb | — | — | IMDb | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 26 (coupé par défaut) |
| RE-28 |Guides de clés avec lien direct vérifié (KeyGuides) | Conception Partage P2P | — | — | — | — | search (Cardigann, sources, media) + core | — | Réimplémentation | Fait, PR 26 |
