package fr.lillite.partage.core.media

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LG-13 (WebVTT for the TV), LG-16 (OpenSubtitles hash, search, download), LG-19 (name search consent). */
class TvSubtitlesTest {
    @Test
    fun srtBecomesWebVtt() {
        val srt = Char(0xFEFF) + """1
00:00:01,500 --> 00:00:03,000
Bonjour

2
00:01:00,000 --> 00:01:02,250
À demain
""".replace("\n", Char(13).toString() + "\n")
        val v = SubtitleVtt.convert(srt, "SRT")
        assertTrue(
            v.startsWith(
                """WEBVTT

1
00:00:01.500 --> 00:00:03.000
Bonjour
""",
            ),
        )
        assertTrue(v.contains("00:01:00.000 --> 00:01:02.250\nÀ demain"))
    }

    @Test
    fun assBecomesWebVttWithoutItsTags() {
        val ass = """[Script Info]
Title: essai

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:01.50,0:00:03.00,Default,,0,0,0,,{\i1}Bonjour{\i0}, toi\Nligne deux
Dialogue: 0,0:00:04.00,0:00:05.00,Default,,0,0,0,,{\pos(1,1)}
Comment: 0,0:00:06.00,0:00:07.00,Default,,0,0,0,,caché
"""
        val v = SubtitleVtt.convert(ass, "ass")
        assertEquals(
            """WEBVTT

00:00:01.500 --> 00:00:03.000
Bonjour, toi
ligne deux

""",
            v,
        )
    }

    @Test
    fun aBrokenAssFormatLineIsNoCrash() {
        val ass = """[Events]
Format: Layer, Text
Dialogue: 0,du texte
"""
        assertEquals("WEBVTT\n\n", SubtitleVtt.fromAss(ass))
    }

    @Test
    fun theOpenSubtitlesHashOfAKnownFile() {
        // 131072 zero bytes: the size alone, as the published reference implementation gives
        val f = kotlin.io.path.createTempFile("hash", ".bin").toFile()
        try {
            f.writeBytes(ByteArray(131_072))
            assertEquals("0000000000020000", OpenSubtitlesHash.of(f))
            f.writeBytes(ByteArray(131_072) { 1 })
            // each 8-byte word is 0x0101010101010101; 16384 of them, plus the size, modulo 2^64
            val expected = (0x0101010101010101L * 16_384 + 131_072).toULong().toString(16).padStart(16, '0')
            assertEquals(expected, OpenSubtitlesHash.of(f))
        } finally {
            f.delete()
        }
    }

    private class FakeApi : OpenSubtitles.Http {
        val calls = ArrayList<Triple<String, String, Map<String, String>>>()

        override fun bytes(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, ByteArray> {
            // a subtitle file in Windows-1252, as many are: its « é » must reach the page whole
            if (url.startsWith("https://dl.")) return 200 to "Salut, café".toByteArray(charset("windows-1252"))
            return text(method, url, headers, body).let { (c, t) -> c to t.toByteArray() }
        }

        private fun text(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, String> {
            calls += Triple(method, url, headers)
            return when {
                url.endsWith("/api/v1/login") -> 200 to """{"token":"jeton-1","base_url":"vip-api.opensubtitles.com","user":{"allowed_downloads":20}}"""
                url.contains("/api/v1/subtitles?") -> 200 to SEARCH
                url.endsWith("/api/v1/download") && body!!.contains("\"file_id\":3") -> 406 to """{"message":"You have downloaded your allowed 20 subtitles for 24h"}"""
                url.endsWith("/api/v1/download") -> 200 to """{"link":"https://dl.opensubtitles.com/f/1","file_name":"film.fr.srt","remaining":19,"reset_time":"12 heures"}"""
                url.startsWith("https://dl.") -> 200 to "Salut"
                else -> 404 to "{}"
            }
        }
    }

    @Test
    fun signsInSearchesByHashThenDownloadsWithTheQuota() {
        val http = FakeApi()
        val os = OpenSubtitles("cle-essai", http, base = "https://api.opensubtitles.com")
        val acc = os.login("membre", "mdp")
        assertEquals(20, acc.allowedDownloads)
        val found = os.search("8E245D9679D31E12", 734_003_200, "Le Film", listOf("fr", "EN", "fr"))
        val (_, url, headers) = http.calls[1]
        // the API wants sorted parameters, lowercase values, on the host given at sign-in
        assertEquals("https://vip-api.opensubtitles.com/api/v1/subtitles?languages=en%2Cfr&moviebytesize=734003200&moviehash=8e245d9679d31e12&query=le%20film", url)
        assertEquals("cle-essai", headers["Api-Key"])
        assertEquals("Bearer jeton-1", headers["Authorization"])
        assertEquals(OpenSubtitles.USER_AGENT, headers["User-Agent"])
        // hash matches first, then made by people, then the most downloaded
        assertEquals(listOf(2L, 1L, 3L), found.map { it.fileId })
        val d = os.download(found.first().fileId)
        assertEquals(19, d.remaining)
        assertTrue(os.fetch(d.link).contains("Salut, café"))
        val e = runCatching { os.download(3) }.exceptionOrNull() as OpenSubtitles.Failure
        assertEquals(406, e.code)
        assertTrue(e.message!!.contains("allowed 20"))
        assertTrue(runCatching { os.fetch("http://dl.opensubtitles.com/f/1") }.isFailure)
    }

    @Test
    fun aPrivateTorrentsNameIsNeverSearchedWithoutConsent() {
        assertFalse(OpenSubtitles.nameAllowed(privateTorrent = true, userSaidYes = false))
        assertTrue(OpenSubtitles.nameAllowed(privateTorrent = true, userSaidYes = true))
        assertTrue(OpenSubtitles.nameAllowed(privateTorrent = false, userSaidYes = false))
        // what reaches OpenSubtitles: for a private torrent without the yes, the hash only
        val api = FakeApi()
        val os = OpenSubtitles("cle", api)
        os.search("8e245d9679d31e12", 1_000_000, OpenSubtitles.query("Film.Prive.2025.mkv", privateTorrent = true, userSaidYes = false), listOf("fr"))
        val asked = api.calls.single { it.second.contains("/subtitles?") }.second
        assertTrue(asked.contains("moviehash=8e245d9679d31e12"))
        assertFalse(asked.contains("query="))
        os.search(null, null, OpenSubtitles.query("Film.Prive.2025.mkv", privateTorrent = true, userSaidYes = true), listOf("fr"))
        assertTrue(api.calls.last().second.contains("query=film.prive.2025"))
    }

    @Test
    fun onlyAWholeFileIsHashed() {
        val dir = java.nio.file.Files.createTempDirectory("hash").toFile()
        try {
            val whole = java.io.File(dir, "film.mkv").apply { writeBytes(ByteArray(200 * 1024)) }
            val part = java.io.File(dir, "film.mkv.part").apply { writeBytes(ByteArray(200 * 1024)) }
            assertTrue(OpenSubtitles.hashable(whole, 200L * 1024))
            assertTrue(OpenSubtitles.hashable(whole, -1))
            assertFalse(OpenSubtitles.hashable(whole, 300L * 1024))
            assertFalse(OpenSubtitles.hashable(part, -1))
            assertFalse(OpenSubtitles.hashable(null, -1))
        } finally {
            dir.deleteTree()
        }
    }

    @Test
    fun srtTimesWithOneHourDigitAndBareSignsAreValidWebVtt() {
        val v = SubtitleVtt.convert(
            """1
0:00:01,5 --> 0:00:02,000
Tom & Jerry <i>2</i> < 3
<font color="#ffff00">Jaune</font>
""",
            "srt",
        )
        assertTrue(v, v.contains("00:00:01.500 --> 00:00:02.000"))
        assertTrue(v, v.contains("Tom &amp; Jerry <i>2</i> &lt; 3"))
        assertTrue(v, v.contains("\nJaune\n"))
    }

    private companion object {
        const val SEARCH = """{"data":[
{"attributes":{"language":"fr","release":"A","download_count":900,"moviehash_match":false,"machine_translated":false,"files":[{"file_id":1,"file_name":"a.srt"}]}},
{"attributes":{"language":"fr","release":"B","download_count":10,"moviehash_match":true,"files":[{"file_id":2,"file_name":"b.srt"}]}},
{"attributes":{"language":"en","release":"C","download_count":5000,"moviehash_match":false,"ai_translated":true,"files":[{"file_id":3,"file_name":"c.srt"}]}}
]}"""
    }
}
