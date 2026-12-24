package fr.lillite.partage.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCoreTest {
    @Test
    fun settingsAreClampedAndLanguagesCleaned() {
        val s = PlayerSettings(bufferSeconds = 1, subtitleScale = 9999, seekSeconds = 0, speedPercent = 10_000,
            audioLanguages = listOf("FR", "pt-br", "pas une langue", "fr"),
        ).clamped()
        assertEquals(PlayerSettings.MIN_BUFFER, s.bufferSeconds)
        assertEquals(PlayerSettings.MAX_SCALE, s.subtitleScale)
        assertEquals(PlayerSettings.MIN_SEEK, s.seekSeconds)
        assertEquals(PlayerSettings.MAX_SPEED, s.speedPercent)
        assertEquals(listOf("fr", "pt-BR"), s.audioLanguages)
        // empty = the app's language then English
        assertEquals(listOf("fr", "en"), PlayerSettings().audioOrder("fr-FR"))
        assertEquals(listOf("en"), PlayerSettings().subtitleOrder("en"))
        assertEquals(listOf("es"), PlayerSettings(subtitleLanguages = listOf("es")).subtitleOrder("fr"))
    }

    @Test
    fun resumeKeepsOnlyStartedUnfinishedFiles() {
        val book = ResumeBook()
        val k = ResumeBook.torrentKey("ABCDEF", 2)
        assertEquals("bt:abcdef:2", k)
        assertFalse(book.put(ResumeBook.Entry(k, "Film", 2_000, 3_600_000, 1)))
        assertTrue(book.put(ResumeBook.Entry(k, "Film", 600_000, 3_600_000, 2)))
        assertEquals(600_000L, book.get(k)!!.positionMs)
        // credits: the last 30 s, or past 95 %, forget the file
        assertTrue(book.put(ResumeBook.Entry(k, "Film", 3_590_000, 3_600_000, 3)))
        assertNull(book.get(k))
        // unknown duration (a file still downloading): kept
        assertTrue(book.put(ResumeBook.Entry("file:/a.mkv", "A", 60_000, -1, 4)))
        val again = ResumeBook.decode(book.encode())
        assertEquals(60_000L, again.get("file:/a.mkv")!!.positionMs)
        assertEquals(0, ResumeBook.decode("pas du json".toByteArray()).recent().size)
    }

    @Test
    fun resumeListIsMostRecentFirstAndBounded() {
        val book = ResumeBook()
        for (i in 1..ResumeBook.MAX_ENTRIES + 5) book.put(ResumeBook.Entry("file:$i", "$i", 60_000, 0, i.toLong()))
        assertEquals(ResumeBook.MAX_ENTRIES, book.recent(10_000).size)
        assertNull(book.get("file:1"))
        assertEquals("file:${ResumeBook.MAX_ENTRIES + 5}", book.recent(1).single().key)
        // a file seen again moves to the top
        book.put(ResumeBook.Entry("file:10", "10", 70_000, 0, 9_999))
        assertEquals("file:10", book.recent(1).single().key)
    }

    @Test
    fun subtitlesNextToTheFilmAreFound() {
        val files = listOf(
            "Film.2024.1080p.mkv", "Film.2024.1080p.srt", "Film.2024.1080p.fr.srt", "Film.2024.1080p.forced.eng.ass",
            "Autre.srt", "Subs/Film.2024.1080p/2_English.srt", "Subs/Film.2024.1080p/3_French.SDH.srt", "Notes.txt",
            "Extras/Film.2024.1080p.srt",
        )
        val found = SubtitleNeighbours.find("Film.2024.1080p.mkv", files)
        assertEquals(
            listOf("Film.2024.1080p.forced.eng.ass", "Film.2024.1080p.fr.srt", "Subs/Film.2024.1080p/2_English.srt",
                "Subs/Film.2024.1080p/3_French.SDH.srt", "Film.2024.1080p.srt",
            ),
            found.map { it.path },
        )
        val forced = found.first()
        assertEquals("en", forced.language)
        assertTrue(forced.forced)
        assertEquals("text/x-ssa", forced.mime)
        assertTrue(found.first { it.path.endsWith("3_French.SDH.srt") }.hearingImpaired)
        assertEquals("fr", found.first { it.path.endsWith("3_French.SDH.srt") }.language)
        // a film alone in its folder takes the files of « Subs/ » whatever their name
        assertEquals(listOf("Subs/English.srt"), SubtitleNeighbours.find("x.mp4", listOf("x.mp4", "Subs/English.srt")).map { it.path })
        assertEquals("pt-BR", SubtitleNeighbours.languageOf("pt-br"))
        assertNull(SubtitleNeighbours.languageOf("1080p"))
    }

    @Test
    fun gesturesFollowTheirZones() {
        assertEquals(PlayerGestures.Axis.NONE, PlayerGestures.axis(10f, 1000f, 3f, 4f, 20f))
        assertEquals(PlayerGestures.Axis.SEEK, PlayerGestures.axis(10f, 1000f, 100f, 40f, 20f))
        assertEquals(PlayerGestures.Axis.BRIGHTNESS, PlayerGestures.axis(100f, 1000f, 5f, -80f, 20f))
        assertEquals(PlayerGestures.Axis.VOLUME, PlayerGestures.axis(800f, 1000f, 5f, -80f, 20f))
        // a half-width swipe on a long film is a minute; never before 0 nor past the end
        assertEquals(70_000L, PlayerGestures.seekTarget(10_000, 7_200_000, 500f, 1000f))
        assertEquals(0L, PlayerGestures.seekTarget(10_000, 7_200_000, -1000f, 1000f))
        assertEquals(30_000L, PlayerGestures.seekTarget(20_000, 30_000, 1000f, 1000f))
        assertEquals(0.75f, PlayerGestures.level(0.5f, -250f, 1000f), 1e-6f)
        assertEquals(1f, PlayerGestures.level(0.9f, -900f, 1000f), 1e-6f)
        assertEquals(PlayerGestures.Tap.BACK, PlayerGestures.tap(100f, 900f))
        assertEquals(PlayerGestures.Tap.TOGGLE, PlayerGestures.tap(450f, 900f))
        assertEquals(PlayerGestures.Tap.FORWARD, PlayerGestures.tap(800f, 900f))
        assertEquals(4f, PlayerGestures.zoom(3f, 2f), 0f)
        assertEquals("+10 s", PlayerGestures.delta(10_000))
        assertEquals("−1 min 05 s", PlayerGestures.delta(-65_000))
        assertEquals("1:02:03", PlayerGestures.clock(3_723_000))
        assertEquals("2:03", PlayerGestures.clock(123_000))
    }

    @Test
    fun outsidePlayersGetTheirOwnExtras() {
        val vlc = ExternalPlayers.launch(ExternalPlayers.VLC, "Film", 61_000, 7_200_000, listOf("content://x/sub.srt"))
        assertEquals("org.videolan.vlc/org.videolan.vlc.gui.video.VideoPlayerActivity", vlc.component)
        assertEquals(61_000L, vlc.extras["position"])
        assertEquals("content://x/sub.srt", vlc.extras["subtitles_location"])
        assertEquals(7_200_000L, vlc.extras["extra_duration"])
        assertEquals("extra_position", vlc.resultPosition)
        assertEquals(true, ExternalPlayers.launch(ExternalPlayers.VLC, "Film", 0, 0, emptyList()).extras["from_start"])
        val mx = ExternalPlayers.launch(ExternalPlayers.MX, "Film", 61_000, 0, listOf("a", "b"))
        assertEquals(61_000, mx.extras["position"])
        assertEquals(true, mx.extras["return_result"])
        assertEquals(listOf("a"), mx.extras["subs.enable"])
        val mpv = ExternalPlayers.launch(ExternalPlayers.MPV, "Film", 5_000, 0, listOf("a"))
        assertEquals(listOf("a"), mpv.extras["subs"])
        val other = ExternalPlayers.launch(null, "Film", 5_000, 0, listOf("a"))
        assertNull(other.resultPosition)
        assertEquals(42L, ExternalPlayers.position(42))
        assertNull(ExternalPlayers.position("42"))
        assertNull(ExternalPlayers.position(-1L))
    }

    @Test
    fun mediaFactsReadLikeAPlayerSheet() {
        val v = MediaFacts.Track(MediaFacts.Type.VIDEO, "video/hevc", width = 3840, height = 2160, fps = 23.976f,
            bitrate = 18_200_000, colorTransfer = MediaFacts.PQ,
        )
        assertEquals("Vidéo : H.265 (HEVC), 3840×2160, 23,976 i/s, HDR10, 18,2 Mbit/s", MediaFacts.line(v))
        val a = MediaFacts.Track(MediaFacts.Type.AUDIO, "audio/eac3", channels = 6, sampleRate = 48_000, bitrate = 640_000,
            language = "fr", label = "VFF",
        )
        assertEquals("Audio : E-AC-3, 5.1, 48 kHz, 640 kbit/s, fr, « VFF »", MediaFacts.line(a))
        assertEquals("Vidéo : AV1, 1920×1080, 25 i/s", MediaFacts.line(MediaFacts.Track(MediaFacts.Type.VIDEO, "video/av01", width = 1920, height = 1080, fps = 25f)))
        assertEquals("Matroska", MediaFacts.container("a.MKV"))
        assertEquals(8_000_000L, MediaFacts.overallRate(1_000_000, 1_000))
        assertEquals("Dolby Vision", MediaFacts.hdr(v.copy(dolbyVision = true)))
        // the app's English texts: the same sheet in English
        assertEquals("Video: H.265 (HEVC), 3840×2160, 23.976 fps, HDR10, 18.2 Mbit/s", MediaFacts.line(v, MediaFacts.Words.EN))
        assertEquals("Audio: E-AC-3, 5.1, 48 kHz, 640 kbit/s, fr, “VFF”", MediaFacts.line(a, MediaFacts.Words.EN))
        assertEquals("3 channels", MediaFacts.channels(3, MediaFacts.Words.EN))
        assertEquals("stéréo", MediaFacts.channels(2))
    }

    @Test
    fun contactSheetSpreadsFramesAndQueueFollowsNaturalOrder() {
        val t = ContactSheet.times(100_000, 9)
        assertEquals(9, t.size)
        assertEquals(10_000L, t.first())
        assertEquals(90_000L, t.last())
        assertEquals(16, ContactSheet.times(100_000, 99).size)
        assertTrue(ContactSheet.times(0, 9).isEmpty())
        assertEquals(3 to 3, ContactSheet.grid(9))
        assertEquals(4 to 3, ContactSheet.grid(12))
        assertEquals(4 to 4, ContactSheet.grid(16))
        assertEquals("Film - planche.jpg", ContactSheet.fileName("Film.mkv"))
        val files = listOf("E10.mkv", "E2.mkv", "E1.mkv", "notes.txt", "E3.srt", "bonus.mp3")
        assertEquals(listOf("E10.mkv"), PlayQueue.after("E2.mkv", files))
        assertEquals(listOf("E2.mkv", "E10.mkv"), PlayQueue.after("E1.mkv", files))
        assertTrue(PlayQueue.after("absent.mkv", files).isEmpty())
        assertTrue(PlayQueue.natural("a02", "a10") < 0)
        // the name before its extension: « essai.mkv » comes before « essai2.mkv »
        assertEquals(listOf("essai2.mkv", "essai10.mkv"), PlayQueue.after("essai.mkv", listOf("essai10.mkv", "essai2.mkv", "essai.mkv", "essai.fr.srt")))
        assertTrue(PlayQueue.natural("Film.mkv", "Film.mp4") < 0)
    }
}

class AvailabilityTest {
    @Test
    fun slicesFollowThePiecesOfTheFile() {
        // file of 1000 bytes starting at byte 500 of the torrent, pieces of 100 bytes: pieces 5 to 14
        val have = setOf(5, 6, 7, 8, 9)
        val s = Availability.buckets(500, 1000, 100, 10) { it in have }
        assertEquals(listOf(true, true, true, true, true, false, false, false, false, false), s.toList())
        assertEquals(0.5f, Availability.share(s), 0f)
        assertTrue(Availability.at(s, 100, 1000))
        assertFalse(Availability.at(s, 900, 1000))
        assertTrue(Availability.at(BooleanArray(0), 900, 1000))
        // a slice across two pieces needs both
        val half = Availability.buckets(0, 200, 100, 1) { it == 0 }
        assertFalse(half[0])
        assertEquals(0, Availability.buckets(0, 0, 100, 10) { true }.size)
    }
}

private const val NL = "\n"

class SubtitleShiftTest {
    @Test
    fun oldSubtitleFilesKeepTheirAccents() {
        val word = "Été à Noël"
        assertEquals(word, SubtitleShift.decode(word.toByteArray(Charsets.UTF_8)))
        assertEquals(word, SubtitleShift.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + word.toByteArray(Charsets.UTF_8)))
        assertEquals(word, SubtitleShift.decode(word.toByteArray(charset("windows-1252"))))
        assertEquals(word, SubtitleShift.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + word.toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun timesMoveAndTextStays() {
        fun lines(vararg l: String) = l.joinToString(NL)
        val srt = lines("1", "00:00:01,500 --> 00:00:03,000", "Bonjour 00:00:01,500", "")
        assertEquals(lines("1", "00:00:02,750 --> 00:00:04,250", "Bonjour 00:00:01,500", ""), SubtitleShift.shift(srt, "srt", 1_250))
        assertEquals(lines("1", "00:00:00,000 --> 00:00:01,000", "Bonjour 00:00:01,500", ""), SubtitleShift.shift(srt, "srt", -2_000))
        val vtt = lines("WEBVTT", "", "01:02.000 --> 01:04.500 align:start", "Salut", "")
        assertEquals(lines("WEBVTT", "", "01:01.500 --> 01:04.000 align:start", "Salut", ""), SubtitleShift.shift(vtt, "vtt", -500))
        val ass = lines("[Events]", "Dialogue: 0,0:00:01.50,0:00:03.00,Default,,0,0,0,,Texte 0:00:01.50", "Comment: 0,0:00:01.50")
        assertEquals(
            lines("[Events]", "Dialogue: 0,0:00:02.00,0:00:03.50,Default,,0,0,0,,Texte 0:00:01.50", "Comment: 0,0:00:01.50"),
            SubtitleShift.shift(ass, "ass", 500),
        )
        assertEquals(srt, SubtitleShift.shift(srt, "srt", 0))
    }
}
