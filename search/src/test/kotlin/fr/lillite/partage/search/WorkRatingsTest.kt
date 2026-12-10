package fr.lillite.partage.search

import fr.lillite.partage.search.media.AniListDb
import fr.lillite.partage.search.media.TmdbDb
import fr.lillite.partage.search.media.TvMazeDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** CF-42: the rating and length a card shows, from the databases that give them. */
class WorkRatingsTest {
    @Test fun tvmaze() {
        val w = TvMazeDb().parseSearch("""[{"show":{"id":1,"name":"Show","runtime":null,"averageRuntime":45,"rating":{"average":8.4}}}]""").single()
        assertEquals(8.4, w.rating!!, 0.001)
        assertEquals(45, w.runtime)
        val none = TvMazeDb().parseSearch("""[{"show":{"id":1,"name":"Show","rating":{"average":null}}}]""").single()
        assertNull(none.rating)
    }

    @Test fun anilistOutOf100() {
        val w = AniListDb().parseSearch("""{"data":{"Page":{"media":[{"id":1,"title":{"romaji":"A"},"averageScore":84,"duration":24}]}}}""").single()
        assertEquals(8.4, w.rating!!, 0.001)
        assertEquals(24, w.runtime)
    }

    @Test fun tmdbWithoutVotesHasNoRating() {
        val w = TmdbDb("k").parseSearch("""{"results":[{"media_type":"movie","id":1,"title":"F","vote_average":7.5,"vote_count":10},
            {"media_type":"movie","id":2,"title":"G","vote_average":0,"vote_count":0}]}""")
        assertEquals(7.5, w[0].rating!!, 0.001)
        assertNull(w[1].rating)
    }
}
