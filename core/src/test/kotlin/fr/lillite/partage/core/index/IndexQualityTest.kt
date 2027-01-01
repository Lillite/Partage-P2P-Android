package fr.lillite.partage.core.index

import fr.lillite.partage.core.HitMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-60 to RS-63 and RS-69: the rules that keep the index clean, on plain entries. */
class IndexQualityTest {
    private fun h(i: Int) = "%040x".format(i)
    private val mb = 1024L * 1024

    private fun t(i: Int, name: String, size: Long, paths: List<String> = listOf(name), kind: String? = null) =
        IndexedTorrent(h(i), name, size, paths.size, paths, seen = 1_000L * i, kind = kind)

    @Test fun rs60AbsurdNamesAreRefused() {
        assertFalse(IndexQuality.absurdName("Big Buck Bunny 1080p"))
        assertFalse(IndexQuality.absurdName("進撃の巨人 01")) // letters of any script
        assertTrue(IndexQuality.absurdName("   "))
        assertTrue(IndexQuality.absurdName("????? !!! ---"))
        assertTrue(IndexQuality.absurdName("film\u0000poison"))
        assertTrue(IndexQuality.absurdName("x".repeat(IndexQuality.MAX_NAME + 1)))
        assertFalse(IndexQuality.absurdName("x".repeat(IndexQuality.MAX_NAME)))
    }

    @Test fun rs61ProgramInsideAFilm() {
        val film = t(1, "Sintel.2010.1080p", 900 * mb, listOf("Sintel/Sintel.mkv.exe", "Sintel/readme.txt"), kind = "MOVIE")
        assertEquals(listOf(IndexQuality.Suspicion.EXECUTABLE), IndexQuality.suspicions(film))
        // A program alone is no trap: software is made of programs.
        val app = t(2, "Blender 4.2", 300 * mb, listOf("Blender/setup.exe"), kind = "SOFTWARE")
        assertTrue(IndexQuality.suspicions(app).isEmpty())
        // a program named after what it handles is no disguised film either
        val converter = t(12, "MP3 Converter Pro", 30 * mb, listOf("conv/setup.exe"), kind = "SOFTWARE")
        assertTrue(IndexQuality.suspicions(converter).isEmpty())
        // the classic fake: a film's release name, the classifier sees mostly a program in it
        val disguised = t(14, "Movie.2024.1080p.WEBRip.x264", 900 * mb, listOf("Movie.2024.1080p.WEBRip.x264.exe"), kind = "SOFTWARE")
        assertEquals(listOf(IndexQuality.Suspicion.EXECUTABLE), IndexQuality.suspicions(disguised))
    }

    @Test fun rs61ArchiveLockedByAPassword() {
        val locked = t(3, "Album FLAC", 400 * mb, listOf("Album/album.rar", "Album/Password.txt"), kind = "MUSIC")
        assertEquals(listOf(IndexQuality.Suspicion.PASSWORD), IndexQuality.suspicions(locked))
        val plural = t(13, "Album FLAC", 400 * mb, listOf("Album/album.zip", "Album/passwords.txt"), kind = "MUSIC")
        assertEquals(listOf(IndexQuality.Suspicion.PASSWORD), IndexQuality.suspicions(plural))
        val plain = t(4, "Album FLAC", 400 * mb, listOf("Album/album.rar", "Album/info.txt"), kind = "MUSIC")
        assertTrue(IndexQuality.suspicions(plain).isEmpty())
    }

    @Test fun rs61SizesThatCannotHoldTheContent() {
        assertEquals(listOf(IndexQuality.Suspicion.SIZE), IndexQuality.suspicions(t(5, "Un film complet", 2 * mb, kind = "MOVIE")))
        assertEquals(listOf(IndexQuality.Suspicion.TINY), IndexQuality.suspicions(t(6, "Gros jeu", 900, kind = "GAME")))
        assertTrue(IndexQuality.suspicions(t(7, "Bande-annonce 1080p", 60 * mb, kind = "MOVIE")).isEmpty())
        // Size unknown (0): nothing to judge.
        assertTrue(IndexQuality.suspicions(t(8, "Film", 0, kind = "MOVIE")).isEmpty())
        assertTrue(IndexQuality.suspicions(IndexedTorrent(h(9), "Film.exe", 0, 0)).isEmpty())
        // RS-96: a torrent known by its name only is judged on what a list gives (its name and size)
        assertEquals(listOf(IndexQuality.Suspicion.TINY), IndexQuality.suspicions(IndexedTorrent(h(9), "Film.exe", 10, 0)))
    }

    @Test fun rs61SuspectSinksToTheBottomWithItsReasons() {
        val good = t(10, "Sintel 1080p", 900 * mb, kind = "MOVIE")
        val fake = t(11, "Sintel 1080p", 900 * mb, listOf("Sintel/Sintel.exe"), kind = "MOVIE")
        val ranked = IndexRanking.rank(listOf(fake to -10.0, good to 0.0), listOf("sintel", "1080p"))
        assertEquals(listOf(good.hash, fake.hash), ranked.map { it.hash })
        val check = IndexQuality.hitCheck(fake)
        assertTrue(HitMark.SUSPECT in check.marks)
        assertEquals(1, check.reasons.size)
    }

    @Test fun rs62VersionsOfOneContentAreGrouped() {
        val files = listOf("Sintel/Sintel.mkv", "Sintel/Sintel.srt")
        val v1 = t(20, "Sintel", 900 * mb, files, kind = "MOVIE")
        val v2 = t(21, "Sintel (hybride v2)", 900 * mb, listOf("Sintel v2/Sintel.mkv", "Sintel v2/Sintel.srt"), kind = "MOVIE")
        val other = t(22, "Sintel", 800 * mb, files, kind = "MOVIE") // other sizes: another content
        assertEquals(IndexQuality.contentKey(v1), IndexQuality.contentKey(v2))
        val grouped = IndexQuality.group(listOf(v1, other, v2))
        assertEquals(listOf(v1.hash, other.hash), grouped.map { it.hash })
        assertEquals(listOf(v2.hash), grouped[0].versions.map { it.hash })
        assertEquals(fr.lillite.partage.core.i18n.Texts.get("index.versions", 1), IndexQuality.hitCheck(grouped[0]).notes.first())
        // A torrent known by its name only is never grouped (nothing to compare).
        assertEquals(null, IndexQuality.contentKey(IndexedTorrent(h(23), "Sintel", 900 * mb, 0)))
    }

    @Test fun rs63DeadSinksButStaysAndSaysSince() {
        val alive = t(30, "Sintel", 900 * mb, kind = "MOVIE")
        val dead = alive.copy(hash = h(31), deadScrapes = IndexQuality.DEAD_AFTER, deadSince = 86_400_000L)
        assertTrue(dead.dead)
        assertFalse(alive.copy(deadScrapes = IndexQuality.DEAD_AFTER - 1).dead)
        assertEquals(listOf(alive.hash, dead.hash), IndexRanking.rank(listOf(dead to -10.0, alive to 0.0), listOf("sintel")).map { it.hash })
        val check = IndexQuality.hitCheck(dead)
        assertTrue(HitMark.DEAD in check.marks)
        assertTrue(check.dead!!.contains(IndexQuality.DEAD_AFTER.toString()))
        assertEquals(emptyList<String>(), check.reasons) // a fact, not a warning of a fake
    }

    @Test fun rs69FirstAndLastSeenAreShown() {
        val e = t(40, "Sintel", 900 * mb).copy(first = 0L, seen = 30L * 86_400_000L)
        assertEquals(0L, e.firstSeen)
        assertEquals(e.seen, e.copy(first = null).firstSeen) // older than RS-69: its entry time
        assertTrue(IndexQuality.hitCheck(e).notes.isNotEmpty())
    }
}
