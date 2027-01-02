# Famille OE de docs/ORIGINES.md

Cahier « trouver plus d'œuvres et chercher sous tous les titres », OE-1 à OE-45 (accepté d'avance le 14 déc. 2026), OE-46 à OE-67 (langue des titres et recherche exacte, 31 déc. 2026).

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
| OE-46 |Langue affichée sous chaque titre d'une œuvre (langue, transcription, forme dérivée et son titre d'origine) | Demande du mainteneur (31 déc.) | — | — | — | — | core (TitleLanguages, TitleVariants.withLanguages), app (WorkLanguagesUi) | — | Réimplémentation | Fait, PR 429 |
| OE-47 |Puces « Langues de recherche » sur la fiche d'une œuvre : une par langue avec son nombre de titres, Toutes, Aucune, VO | Demande du mainteneur (31 déc.) | — | — | — | — | app (WorkLanguagesRow, WorksScreen) | — | Réimplémentation | Fait, PR 429 |
| OE-48 |Aucun titre dans les langues choisies : le titre choisi seul, avec un message | Demande du mainteneur (31 déc.) | — | — | — | — | app (MainViewModel.defaultTitles, WorkLanguagesRow) | — | Réimplémentation | Fait, PR 429 |
| OE-49 |Réglage « Langues de recherche des œuvres » : langues cochées par défaut, dans l'ordre (bouton Monter, lisible par TalkBack), « Garder ce choix » sur la fiche | Demande du mainteneur (31 déc.) | — | — | — | — | app (Prefs.workLanguages, WorkLanguagesSetting) | — | Réimplémentation | Fait, PR 429 |
| OE-50 |Plafonds de titres inchangés (réglage, sites prudents, sites à compte) quelle que soit la langue choisie | Demande du mainteneur (31 déc.) | — | — | — | — | core (UnifiedSearch, inchangé), app (defaultTitles) | — | Réimplémentation | Fait, PR 429 |
| OE-51 |Option « Seulement les fichiers dans ces langues » (MULTI et fichiers sans langue annoncée gardés) | Demande du mainteneur (31 déc.) | — | — | — | — | core (ReleaseCriteria.anyLanguage), app (SearchTab.fileLanguages) | — | Réimplémentation | Fait, PR 429 |
| OE-52 |Codes de langue unifiés entre les bases (ISO 639-1/2, pays, romaji, chinois traditionnel et simplifié) | Demande du mainteneur (31 déc.) | — | — | — | — | core (TitleLanguages.key) | — | Réimplémentation | Fait, PR 429 |
| OE-53 |Puce « Exacte » sous le champ de recherche, allumée ou éteinte à chaque recherche, recherche ordinaire et par œuvre | Demande du mainteneur (31 déc.) | — | — | — | — | app (ExactChip, MainViewModel.exactOn) | — | Réimplémentation | Fait, PR 429 |
| OE-54 |Modes « Suite exacte » (défaut) et « Tous les mots », mots entiers | Demande du mainteneur (31 déc.) | — | — | — | — | core (ExactMatch, ExactSearch) | — | Réimplémentation | Fait, PR 429 |
| OE-55 |Options accents et majuscules de la recherche exacte, gardées dans les réglages | Demande du mainteneur (31 déc.) | — | — | — | — | core (ExactSearch.code), app (Prefs.exactKind) | — | Réimplémentation | Fait, PR 429 |
| OE-56 |Recherche exacte par œuvre : seulement les termes saisis, sans titres traduits ni variantes | Demande du mainteneur (31 déc.) | — | — | — | — | app (MainViewModel.defaultTitles, searchFilesForAll) | — | Réimplémentation | Fait, PR 429 |
| OE-57 |Filtre local des résultats sur toutes les sources (y compris celles qui ignorent la requête exacte) | Demande du mainteneur (31 déc.) | — | — | — | — | core (ExactMatch.keeps), app (tabKeeps) | — | Réimplémentation | Fait, PR 429 |
| OE-58 |Opérateurs eMule respectés en recherche exacte (ET, OU, SAUF, guillemets) | Demande du mainteneur (31 déc.) | — | — | — | — | core (ExactMatch, SearchExpr) | — | Réimplémentation | Fait, PR 429 |
| OE-59 |Saison et épisode gardés en recherche exacte (S01E02, 1x02…) | Demande du mainteneur (31 déc.) | — | — | — | — | core (ExactMatch.keeps, Wishlist.episodeMatches) | — | Réimplémentation | Fait, PR 429 |
| OE-60 |« N résultats écartés » avec « Les voir » sur place (sans nouvelle requête) et « Relancer avec tous les titres » | Demande du mainteneur (31 déc.) | — | — | — | — | app (ExactHiddenLine, SearchTab.exactOff) | — | Réimplémentation | Fait, PR 429 |
| OE-61 |Recherche exacte gardée dans l'historique, les recherches enregistrées et les souhaits | Demande du mainteneur (31 déc.) | — | — | — | — | core (SearchHistory, Wishlist.Criteria.exact), app (SavedSearches, WishModel) | — | Réimplémentation | Fait, PR 429 |
| OE-62 |Libellé « Exacte · » sur l'onglet de recherche | Demande du mainteneur (31 déc.) | — | — | — | — | app (SearchScreen) | — | Réimplémentation | Fait, PR 429 |
| OE-63 |Titres par pays comptés dans la langue du pays (TVmaze, TMDB, Trakt, IMDb) | Comparaison Radarr/Sonarr | — | — | — | — | search (MediaDbs, MediaKeyed, MediaOffline), core (LangTitle.region) | — | Réimplémentation | Fait, PR 429 |
| OE-64 |Langue d'origine de l'œuvre lue dans les bases (TMDB, AniList, MangaDex, TVDB) pour la puce VO | Comparaison Radarr/Sonarr | — | — | — | — | core (Work.originalLanguage), search (MediaDbs, MediaMore, MediaKeyed) | — | Réimplémentation | Partiel, PR 429 (Wikidata P364 et iTunes pas lus) |
| OE-65 |Mode « Même titre » pour une œuvre (titre du fichier égal au titre, année à un an près) | Comparaison Radarr/Sonarr | — | — | — | — | core (ExactMatch.sameTitle) | — | Réimplémentation | Fait, PR 429 |
| OE-66 |Champ « Les noms doivent contenir » dans les filtres, mots ou expression régulière (délai de garde) | Comparaison qBittorrent | — | — | — | — | core (NameFilter), app (SearchScreen) | — | Réimplémentation | Fait, PR 429 |
| OE-67 |Index de recherche et requêtes aux réseaux inchangés : la recherche exacte filtre à l'affichage | Comparaison eMule | — | — | — | — | core (inchangé) | — | Réimplémentation | Fait, PR 429 |
