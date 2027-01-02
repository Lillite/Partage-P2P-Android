package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.core.feed.ReleaseInfo
import fr.lillite.partage.core.search.Published
import fr.lillite.partage.search.ApiBaySource
import fr.lillite.partage.search.FeedProbe
import fr.lillite.partage.search.IndexerImport
import fr.lillite.partage.search.InternetArchiveSource
import fr.lillite.partage.search.KnabenSource
import fr.lillite.partage.search.MagnetPageSource
import fr.lillite.partage.search.PeerTubeSource
import fr.lillite.partage.search.PublicSources
import fr.lillite.partage.search.RssParser
import fr.lillite.partage.search.TorrentsCsvSource
import fr.lillite.partage.search.TorznabCaps
import fr.lillite.partage.search.TorznabSource
import fr.lillite.partage.search.YtsSource

/** What search sites, indexers and feeds answer: a site taken over can send anything. */
class SearchFuzzTest {
    @FuzzTest(maxDuration = "5m")
    fun jsonAnswers(data: FuzzedDataProvider) {
        val which = data.consumeInt(0, json.size - 1)
        val text = data.grownText()
        reads { json[which](text) }
    }

    @FuzzTest(maxDuration = "5m")
    fun feedsAndIndexers(data: FuzzedDataProvider) {
        val text = data.grownText()
        reads { RssParser.parse(text) }
        reads { RssParser.ttlMinutes(text) }
        reads { TorznabCaps.parse(text) }
        reads { torznab.parse(text) }
        reads { IndexerImport.parseJackett(text, "http://127.0.0.1") }
        reads {
            FeedProbe.kind(text)
            FeedProbe.title(text)
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun webPages(data: FuzzedDataProvider) {
        val text = data.grownText()
        reads { page.parse(text) }
    }

    /** Each title, size and date of a result goes through these. */
    @FuzzTest(maxDuration = "5m")
    fun titles(data: FuzzedDataProvider) {
        val text = data.grownText()
        reads { ReleaseInfo.parse(text) }
        reads { Published.parse(text) }
        reads { PublicSources.parseSize(text) }
    }

    private companion object {
        val page = MagnetPageSource("x", "https://x.example/{q}")
        val torznab = TorznabSource("x", "https://x.example/api", "k")
        val json: List<(String) -> Any> = listOf(
            ApiBaySource()::parse,
            KnabenSource()::parse,
            YtsSource()::parse,
            TorrentsCsvSource()::parsePage,
            InternetArchiveSource()::parse,
            PeerTubeSource()::parse,
            { IndexerImport.parseProwlarr(it, "http://127.0.0.1") },
        )
    }
}
