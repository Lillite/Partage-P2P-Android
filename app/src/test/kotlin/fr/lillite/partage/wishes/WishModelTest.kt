package fr.lillite.partage.wishes

import fr.lillite.partage.core.ContentKind
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wishes' and followed series' settings (CF-43, CF-44) as handed to the engine and kept on disk. */
class WishModelTest {
    @Test fun criteriaGoToTheEngineInBytesWithAtLeastOneSource() {
        val c = WishCriteria(kinds = setOf("MOVIE", "nonsense"), minRes = 1080, lang = "fr", minSizeMb = 700, maxSizeMb = 0, minSources = 0)
        val core = c.core(2, 5)
        assertEquals(setOf(ContentKind.MOVIE), core.release.kinds)
        assertEquals(700L * 1_048_576, core.minSize)
        assertNull(core.maxSize)
        assertEquals(1, core.minSources)
        assertEquals(2, core.season)
        assertEquals(5, core.episode)
    }

    @Test fun summaryIsReadable() {
        assertEquals("Tous les résultats qui contiennent ces mots", WishCriteria().summary())
        val s = WishCriteria(minRes = 2160, lang = "multi", minSources = 3, emule = false).summary()
        assertEquals("4K, MULTI, 3 sources min, sans eMule", s)
    }

    @Test fun followedShowKeepsItsCalendarAndOnlyTakesWhatAiredAfterFollowing() {
        val now = 10_000_000_000L
        val show = FollowedShow(
            1, "Série", since = now - 1_000_000,
            episodes = listOf(
                FollowedShow.Ep(1, 1, "avant", now - 5_000_000),
                FollowedShow.Ep(1, 2, "après", now - 500_000),
                FollowedShow.Ep(1, 3, "à venir", now + 500_000),
                FollowedShow.Ep(0, 1, "spécial", now - 400_000),
            ),
        )
        val json = Json { ignoreUnknownKeys = true }
        val back = json.decodeFromString(FollowedShow.serializer(), json.encodeToString(FollowedShow.serializer(), show))
        assertEquals(show, back)
        assertEquals(listOf(2), back.due(now, 0).map { it.number })
        assertTrue(back.criteria.kinds == setOf(ContentKind.TV_SHOW.name))
        assertEquals(3, back.next(now)?.number)
    }
}
