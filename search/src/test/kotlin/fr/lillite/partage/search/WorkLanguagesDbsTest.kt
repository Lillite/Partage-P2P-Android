package fr.lillite.partage.search

import fr.lillite.partage.core.TitleLanguages
import fr.lillite.partage.search.media.AniListDb
import fr.lillite.partage.search.media.AniListMangaDb
import fr.lillite.partage.search.media.MangaDexDb
import fr.lillite.partage.search.media.TmdbDb
import fr.lillite.partage.search.media.TraktDb
import fr.lillite.partage.search.media.TvMazeDb
import fr.lillite.partage.search.media.TvdbDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cahier OE, part F: the language each database gives a work or a title in (OE-63, OE-64). */
class WorkLanguagesDbsTest {
    @Test fun countriesAreMarkedAsCountries() {
        val tv = TvMazeDb().parseAkas("""[{"name":"Attack on Titan","country":{"code":"US"}},{"name":"AoT","country":null}]""")
        assertTrue(tv[0].region)
        assertEquals("en", TitleLanguages.of(tv[0]))
        assertFalse(tv[1].region)
        assertTrue(TmdbDb("k").parseAlternative("""{"titles":[{"iso_3166_1":"BE","title":"Le Parrain"}]}""").single().let { it.region && TitleLanguages.of(it) == "fr" })
        assertTrue(TraktDb("x").parseAliases("""[{"title":"Le Parrain","country":"ca"}]""").single().region)
        // TMDB's translations are in languages, not countries
        assertFalse(TmdbDb("k").parseTranslations("""{"translations":[{"iso_3166_1":"BR","iso_639_1":"pt","data":{"title":"O Poderoso"}}]}""").single().region)
    }

    @Test fun tmdbGivesTheOriginalLanguage() {
        val w = TmdbDb("k").parseSearch("""{"results":[{"media_type":"movie","id":496243,"title":"Parasite","original_title":"기생충",
            "original_language":"ko","release_date":"2019-05-30"},{"media_type":"movie","id":2,"title":"X","original_language":"xx"}]}""")
        assertEquals("ko", w[0].originalLanguage)
        assertNull(w[1].originalLanguage)
    }

    @Test fun aniListGivesTheCountryOfOrigin() {
        val a = AniListDb().parseSearch("""{"data":{"Page":{"media":[{"id":1,"title":{"romaji":"Shingeki no Kyojin","english":"Attack on Titan","native":"進撃の巨人"},
            "countryOfOrigin":"JP"},{"id":2,"title":{"romaji":"Mo Dao Zu Shi"},"countryOfOrigin":"CN"}]}}}""")
        assertEquals("ja", a[0].originalLanguage)
        assertEquals("zh-hans", a[1].originalLanguage)
        val m = AniListMangaDb().parseSearch("""{"data":{"Page":{"media":[{"id":3,"title":{"romaji":"Solo Leveling"},"countryOfOrigin":"KR"}]}}}""")
        assertEquals("ko", m.single().originalLanguage)
    }

    @Test fun mangaDexAndTvdbGiveTheOriginalLanguage() {
        val md = MangaDexDb().parseSearch("""{"data":[{"id":"x","type":"manga","attributes":{"title":{"en":"Berserk"},"altTitles":[{"ja":"ベルセルク"}],"originalLanguage":"ja"}}]}""")
        assertEquals("ja", md.single().originalLanguage)
        val tv = TvdbDb("k").parseSearch("""{"data":[{"tvdb_id":"267440","type":"series","name":"Shingeki no Kyojin","primary_language":"jpn","translations":{"fra":"L'Attaque des Titans"}}]}""")
        assertEquals("ja", TitleLanguages.key(tv.single().originalLanguage))
    }
}
