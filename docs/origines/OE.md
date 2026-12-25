# Famille OE de docs/ORIGINES.md

Cahier « trouver plus d'œuvres et chercher sous tous les titres », OE-1 à OE-45 (accepté d'avance le 14 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| OE-1 |Recherche de fichiers sous plusieurs titres d'une œuvre (variantes) | Cahier OE | — | — | — | — | core (SearchQuery.variants) | — | Réimplémentation | Fait, PR 96 |
| OE-2 |Chaque titre demandé l'un après l'autre sur chaque source, rythme des sites gardé | Cahier OE | — | — | — | — | core (UnifiedSearch) | — | Réimplémentation | Fait, PR 96 |
| OE-3 |Tous les titres dans un seul onglet, fusionnés par empreinte | Cahier OE | — | — | — | — | core (UnifiedSearch, Merger) | — | Réimplémentation | Fait, PR 96 |
| OE-4 |Pertinence contre le titre qui ressemble le plus | Cahier OE | — | — | — | — | core (Merger.relevance) | — | Réimplémentation | Fait, PR 96 |
| OE-5 |Filtres vérifiés contre la requête qui a trouvé le fichier | Cahier OE | — | — | — | — | core (UnifiedSearch) | — | Réimplémentation | Fait, PR 96 |
| OE-6 |Pages suivantes de chaque titre, à la demande, tour à tour | Cahier OE | — | — | — | — | core (UnifiedSearch) | — | Réimplémentation | Fait, PR 96 |
| OE-7 |Garde-fous : nombre de titres réglable, 3 au plus sur les sites à compte, direct sur le titre principal | Cahier OE | — | — | — | — | core (SearchSource.maxTitles) + app | — | Réimplémentation | Fait, PR 96 |
| OE-8 |État « titre n sur N » de chaque source, journal par titre | Cahier OE | — | — | — | — | core + app (SearchSitesDialog) | — | Réimplémentation | Fait, PR 96 |
| OE-9 |Saison et épisode sur chaque titre, numéros d'œuvre sur la requête principale seulement | Cahier OE | — | — | — | — | core (variantQueries) + app | — | Réimplémentation | Fait, PR 96 |
| OE-10 |Historique sur la requête principale, onglet avec ses autres titres | Cahier OE | — | — | — | — | app | — | Réimplémentation | Fait, PR 96 |
| OE-11 |Titres des bases : principal, original, toutes langues, synonymes, romaji | Cahier OE | — | — | — | — | core (TitleVariants) | — | Réimplémentation | Fait, PR 96 |
| OE-12 |Formes dérivées : sans accents, ponctuation, sous-titre, article ; « & » ; chiffres romains | Cahier OE | — | — | — | — | core (TitleVariants) | — | Réimplémentation | Fait, PR 96 |
| OE-13 |Translittération du cyrillique et du grec | Cahier OE | — | — | — | — | core (TitleVariants) | — | Réimplémentation | Fait, PR 96 |
| OE-14 |Ordre d'utilité des titres, doublons écartés | Cahier OE | — | — | — | — | core (TitleVariants) | — | Réimplémentation | Fait, PR 96 |
| OE-15 |Titres trop vagues envoyés seulement s'ils sont le titre principal | Cahier OE | — | — | — | — | core (TitleVariants) | — | Réimplémentation | Fait, PR 96 |
| OE-16 |Collecte de tous les titres d'une œuvre, en parallèle, 8 s, cache 24 h | Cahier OE | — | — | — | — | search (WorkTitles) | — | Réimplémentation | Fait, PR 96 |
| OE-17 |Titres TVmaze par pays (akas, lookup) | API TVmaze | — | — | TVmaze | HTTP JSON | search (TvMazeDb) | — | Réimplémentation | Fait, PR 96 |
| OE-18 |Titres alternatifs et traductions TMDB | API TMDB v3 | — | — | TMDB | HTTP JSON | search (TmdbDb) | — | Réimplémentation | Fait, PR 96 |
| OE-19 |Libellés et alias Wikidata dans toutes les langues | API Wikidata | — | — | Wikidata | MediaWiki API | search (WikidataDb) | — | Réimplémentation | Fait, PR 96 |
| OE-20 |Tous les titres AniDB depuis la liste du téléphone | Liste anime-titles d'AniDB | — | — | AniDB | — | search (AniDbTitles) | — | Réimplémentation | Fait, PR 96 |
| OE-21 |Titres MyAnimeList par Jikan | API Jikan v4 | — | — | Jikan, MyAnimeList | HTTP JSON | search (JikanDb) | — | Réimplémentation | Fait, PR 96 |
| OE-22 |Alias Trakt par pays | API Trakt v2 | — | — | Trakt | HTTP JSON | search (TraktDb) | — | Réimplémentation | Fait, PR 96 |
| OE-23 |Alias TheTVDB | API TheTVDB v4 | — | — | TheTVDB | HTTP JSON | search (TvdbDb) | — | Réimplémentation | Fait, PR 96 |
| OE-24 |Tous les titres Simkl | API Simkl | — | — | Simkl | HTTP JSON | search (SimklDb) | — | Réimplémentation | Fait, PR 96 |
| OE-25 |Titres IMDb dans toutes les langues (fichier title.akas, option) | Fichiers non commerciaux d'IMDb | — | — | IMDb | TSV | search (ImdbAkas) | — | Réimplémentation | Fait, PR 96 |
| OE-26 |Fiche : titres cherchés ensemble, cochables, recherche sous tous les titres | Cahier OE | — | — | — | — | app (WorksScreen, MainViewModel) | — | Réimplémentation | Fait, PR 96 |
| OE-27 |Fiche : nombre de titres connus et de langues | Cahier OE | — | — | — | — | app + search (TitleCollection) | — | Réimplémentation | Fait, PR 96 |
| OE-28 |Wikidata comme base de recherche multilingue, livres et jeux | API Wikidata | — | — | Wikidata | MediaWiki API | search (WikidataDb) | — | Réimplémentation | Fait, PR 96 |
| OE-29 |iTunes Search : films, séries, albums, livres, livres audio | iTunes Search API | — | — | Apple iTunes | HTTP JSON | search (ItunesDb) | — | Réimplémentation | Fait, PR 96 |
| OE-30 |MangaDex : mangas, titres dans toutes les langues | API MangaDex v5 | — | — | MangaDex | HTTP JSON | search (MangaDexDb) | — | Réimplémentation | Fait, PR 96 |
| OE-31 |AniList : mangas et romans | API GraphQL AniList | — | — | AniList | GraphQL | search (AniListMangaDb) | — | Réimplémentation | Fait, PR 96 |
| OE-32 |Shikimori : animés, titres russes, anglais, japonais | API GraphQL Shikimori | — | — | Shikimori | GraphQL | search (ShikimoriDb) | — | Réimplémentation | Fait, PR 96 |
| OE-33 |Deezer : albums | API Deezer | — | — | Deezer | HTTP JSON | search (DeezerDb) | — | Réimplémentation | Fait, PR 96 |
| OE-34 |Gutendex : livres du domaine public | API Gutendex | — | — | Projet Gutenberg, Gutendex | HTTP JSON | search (GutendexDb) | — | Réimplémentation | Fait, PR 96 |
| OE-35 |Simkl : films, séries, animés (clé gratuite) | API Simkl | — | — | Simkl | HTTP JSON | search (SimklDb) | — | Réimplémentation | Fait, PR 96 |
| OE-36 |Base hors ligne des animés (option) | anime-offline-database (manami-project) | — | — | manami-project | JSON Lines | search (AnimeOfflineDb) | — | Réimplémentation ; Données ODbL 1.0 | Fait, PR 96 |
| OE-37 |Écran de clé Simkl avec lien direct vérifié | Règle des écrans de clé | — | — | Simkl | — | search (MediaCatalog) + app | — | Réimplémentation | Fait, PR 96 |
| OE-38 |Nouvel essai sous une autre graphie quand rien n'est trouvé | Cahier OE | — | — | — | — | search (MediaSearch) | — | Réimplémentation | Fait, PR 96 |
| OE-39 |Mentions demandées par chaque nouvelle base | Conditions des bases | — | — | Simkl, Deezer, Apple, MangaDex, Shikimori, manami-project | — | search (MediaCatalog) | — | Réimplémentation | Fait, PR 96 |
| OE-40 |Nouveaux numéros d'œuvre (Simkl, Kitsu, MangaDex, Steam, IGDB, Open Library, iTunes), fusion des fiches | Cahier OE | — | — | — | — | core (WorkIds, WorkMerger) | — | Réimplémentation | Fait, PR 96 |
| OE-41 |Robot de veille des bases de médias | Cahier OE | — | — | GitHub Actions | — | veille-bases-medias.yml + search (BasesMediasEnDirectTest) | — | Réimplémentation | Fait, PR 96 |
| OE-42 |Réglages : titres par recherche, titres IMDb, base des animés | Cahier OE | — | — | — | — | app (Prefs, WorksScreen) | — | Réimplémentation | Fait, PR 96 |
| OE-43 |Documentation de la famille OE | Règles du dépôt | — | — | — | — | docs | — | Réimplémentation | Fait, PR 96 |
| OE-44 |Inventaire des capacités de chaque nouvelle API | Règle « exploitation maximale des composants » | — | — | — | — | docs/PROJETS.md | — | Réimplémentation | Fait, PR 96 |
| OE-45 |Titres envoyés aux sites à compte réglables (défaut 3, 6 au plus), le suivant seulement si rien trouvé, 5 s d'écart | Demande du mainteneur (14 déc.) | — | — | — | — | core (UnifiedSearch, SearchSource.withAccount), app (Prefs.carefulTitles, WorksScreen) | — | Réimplémentation | Fait, PR 96 |
