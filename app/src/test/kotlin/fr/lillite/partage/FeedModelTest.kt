package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Test

/** FX-10 « Créer une règle » and « Chercher ailleurs »: the work's name taken from a release name. */
class FeedModelTest {
    @Test fun fx10BaseTitleDropsEpisodeYearAndQuality() {
        assertEquals("The Show", FeedModel.baseTitle("The.Show.S02E05.1080p.WEB-DL-GRP"))
        assertEquals("Dune Part Two", FeedModel.baseTitle("Dune.Part.Two.2024.2160p.UHD"))
        assertEquals("Anime Title", FeedModel.baseTitle("[Sub] Anime Title - 1x12 [720p]"))
        assertEquals("Plain name", FeedModel.baseTitle("Plain name"))
    }
}
