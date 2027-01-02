package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.bittorrent.IpFilterParser
import fr.lillite.partage.core.TorrentEditor
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.cast.CastMessage
import fr.lillite.partage.core.cast.Ssdp
import fr.lillite.partage.core.cast.UpnpRenderer
import fr.lillite.partage.core.feed.Opml
import fr.lillite.partage.core.media.SubtitleShift
import fr.lillite.partage.core.media.SubtitleVtt
import fr.lillite.partage.core.trackers.TrackerCatalog
import fr.lillite.partage.core.trackers.TrackerLists
import java.net.InetAddress

/** Files and lists the user opens or imports, often made by someone else, and what devices at home announce. */
class ListsFuzzTest {
    @FuzzTest(maxDuration = "5m")
    fun torrentFiles(data: FuzzedDataProvider) {
        val bytes = data.grown()
        reads { TorrentFiles.inspect(bytes).magnet() }
        reads { TorrentFiles.layout(bytes) }
        reads { TorrentFiles.complete(bytes, listOf("udp://t.example:1/announce")) }
        reads { TorrentFiles.withInfoSource(bytes, "x") }
        reads { TorrentEditor.apply(bytes, TorrentEditor.read(bytes).copy(comment = "x")) }
    }

    @FuzzTest(maxDuration = "5m")
    fun trackerLists(data: FuzzedDataProvider) {
        val text = data.grownText()
        timed {
            TrackerLists.parseLines(text)
            TrackerLists.parseHtml(text)
            TrackerLists.parseBlacklist(text, "x")
            TrackerCatalog.fromJson(text)
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun addressLists(data: FuzzedDataProvider) {
        val text = data.grownText()
        reads { IpFilterParser.parse(text) }
    }

    @FuzzTest(maxDuration = "5m")
    fun feedLists(data: FuzzedDataProvider) {
        val text = data.grownText()
        reads { Opml.parse(text) }
    }

    @FuzzTest(maxDuration = "5m")
    fun subtitles(data: FuzzedDataProvider) {
        val text = SubtitleShift.decode(data.grown())
        reads {
            listOf("srt", "ass").forEach { ext ->
                SubtitleShift.shift(text, ext, 1_500)
                SubtitleVtt.convert(text, ext)
            }
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun homeDevices(data: FuzzedDataProvider) {
        val bytes = data.grown()
        val text = String(bytes, Charsets.UTF_8)
        reads { CastMessage.decode(bytes) }
        timed { Ssdp.parse(text, InetAddress.getLoopbackAddress()) }
        reads { UpnpRenderer.fromDescription("http://127.0.0.1/d.xml", text) }
    }
}
