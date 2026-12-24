package fr.lillite.partage.bittorrent.social

import fr.lillite.partage.bittorrent.mutable.Bep44
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * LF-13, LF-14, spec PP-09 without the network: the review record (signature, bounds, one per
 * author, unwanted words), the pages of a member's list, the strict bencoding and the links.
 * The signature here is a stand-in (SHA-512 of key and message); the engine test signs with ed25519.
 */
class SocialCodecsTest {
    private val ih = ByteArray(20) { (it + 1).toByte() }
    private val alice = ByteArray(32) { 0x11 }
    private val bob = ByteArray(32) { 0x22 }

    private fun fakeSign(pk: ByteArray) = { m: ByteArray -> MessageDigest.getInstance("SHA-512").digest(pk + m) }
    private val fakeVerify = { sig: ByteArray, m: ByteArray, pk: ByteArray -> sig.contentEquals(MessageDigest.getInstance("SHA-512").digest(pk + m)) }

    @Test fun aReviewIsReadBackAndATamperedOneOrAnotherTorrentsIsRefused() {
        val r = ReviewCodec.encode(ih, 4, "Très bon, merci", 1_700_000_000, alice, fakeSign(alice))
        assertTrue(r.size <= ReviewCodec.MAX_RECORD)
        assertEquals(TorrentReview(Bep44.hex(ih), 4, "Très bon, merci", 1_700_000_000, Bep44.hex(alice)), ReviewCodec.decode(ih, r, fakeVerify))
        // the signature covers the torrent: the same record is no review of another torrent
        assertNull(ReviewCodec.decode(ByteArray(20), r, fakeVerify))
        // one star more, the signature fails
        assertNull(ReviewCodec.decode(ih, r.copyOf().also { it[1] = 5 }, fakeVerify))
        assertNull(ReviewCodec.decode(ih, r.copyOf(r.size - 1), fakeVerify))
        assertNull(ReviewCodec.decode(ih, ByteArray(10), fakeVerify))
        assertTrue(runCatching { ReviewCodec.encode(ih, 0, "", 1, alice, fakeSign(alice)) }.isFailure)
    }

    @Test fun aReviewDatedInTheFutureIsRefusedAndTheUsersOwnIsReadBackToBeChanged() {
        val now = 1_800_000_000L
        val later = ReviewCodec.encode(ih, 3, "Plus tard", now + 2 * 86_400, alice, fakeSign(alice))
        assertNull(ReviewCodec.decode(ih, later, fakeVerify, now = now))
        val soon = ReviewCodec.encode(ih, 3, "Bientôt", now + 3_600, alice, fakeSign(alice))
        assertEquals("Bientôt", ReviewCodec.decode(ih, soon, fakeVerify, now = now)?.text)
        assertEquals(3 to "Bientôt", ReviewCodec.mineOf(soon))
        assertNull(ReviewCodec.mineOf(ByteArray(12)))
    }

    @Test fun theTargetIsTheSha1OfTheTorrentKeyAndTheTag() {
        val expected = MessageDigest.getInstance("SHA-1").digest(ih + "partage-avis".toByteArray())
        assertArrayEquals(expected, ReviewCodec.target(ih))
        assertEquals(32, ReviewCodec.dhtKey(ih).size)
    }

    @Test fun aLongTextIsCutToFourHundredCharactersAndTheRecordToItsBytes() {
        assertEquals(400, ReviewCodec.fit("a".repeat(900)).length)
        val wide = ReviewCodec.fit("é".repeat(400))
        assertTrue(wide.toByteArray().size <= ReviewCodec.MAX_TEXT_BYTES)
        assertEquals(ReviewCodec.MAX_TEXT_BYTES / 2, wide.length)
        assertEquals("a b", ReviewCodec.fit("a\u0007b"))
        val r = ReviewCodec.encode(ih, 5, "😀".repeat(400), 1, alice, fakeSign(alice))
        assertTrue(r.size <= ReviewCodec.MAX_RECORD)
        assertTrue(ReviewCodec.decode(ih, r, fakeVerify)!!.text.isNotEmpty())
    }

    @Test fun oneReviewPerAuthorTheLatestAndUnwantedWordsLeftOut() {
        val old = TorrentReview("x", 1, "bof", 10, "a")
        val new = TorrentReview("x", 5, "super", 20, "a")
        val spam = TorrentReview("x", 5, "Gagnez au CАSINO", 30, "b")
        val other = TorrentReview("x", 3, "correct", 15, "c")
        val kept = ReviewCodec.keep(listOf(old, spam, new, other)) { fr.lillite.partage.core.chat.SpamWords.unwanted(it, listOf("interdit")) }
        assertEquals(listOf(new, other), kept)
        assertTrue(fr.lillite.partage.core.chat.SpamWords.unwanted("un mot interdit", listOf("interdit")))
    }

    @Test fun aListIsCutIntoPagesUnderTheBep44LimitAndReadBack() {
        val list = (0 until 120).map { i -> ListedTorrent("%040x".format(i + 1), 1_000_000L + i, "Torrent numéro $i avec un nom assez long pour remplir") }
        val pages = TorrentListCodec.pages(list, bob)
        assertTrue(pages.size > 1)
        pages.forEach { assertTrue("page de ${it.size} octets", it.size <= Bep44.MAX_VALUE) }
        val read = pages.map { TorrentListCodec.read(it)!! }
        assertTrue(read.all { it.pages == pages.size })
        assertEquals(Bep44.hex(bob), read[0].reviewKey)
        assertTrue(read.drop(1).all { it.reviewKey.isEmpty() })
        assertEquals(list.map { it.infoHash }, read.flatMap { p -> p.torrents.map { it.infoHash } })
        assertTrue(read.flatMap { it.torrents }.all { it.name.toByteArray().size <= TorrentListCodec.MAX_NAME_BYTES })
        // an empty list still has its first page, so that a follower sees « nothing » rather than « no answer »
        assertEquals(0, TorrentListCodec.read(TorrentListCodec.pages(emptyList()).single())!!.torrents.size)
        assertEquals(TorrentListCodec.MAX_PAGES, TorrentListCodec.pages((0 until 5_000).map { ListedTorrent("%040x".format(it + 1), 1, "n$it") }).size)
    }

    @Test fun theReadersAreStrict() {
        assertNull(TorrentListCodec.read("d1:ti0e1:ni1ee".toByteArray()))
        assertNull(TorrentListCodec.read("d1:ni0e1:tlee".toByteArray()))
        assertNull(TorrentListCodec.read("d1:ni1e1:tleeXX".toByteArray()))
        assertTrue(runCatching { MiniBencode.decode("i01e".toByteArray()) }.isFailure)
        assertArrayEquals("d1:ai1e1:bi2ee".toByteArray(), MiniBencode.encode(mapOf("b" to 2L, "a" to 1L)))
        assertArrayEquals("5:hello".toByteArray(), MiniBencode.encode(MiniBencode.decode("5:hello".toByteArray())))
    }

    @Test fun directoryLinks() {
        val k = "ab".repeat(32)
        assertEquals(k, TorrentFriends.keyOf(TorrentFriends.link(k)))
        assertEquals(k, TorrentFriends.keyOf("  " + k.uppercase() + " "))
        assertNull(TorrentFriends.keyOf("partagep2p:torrents:1234"))
        assertNull(TorrentFriends.keyOf("magnet:?xt=urn:btih:" + "a".repeat(40)))
    }

    /** LF-17: the file root value, read back exactly; anything else is refused. */
    @Test fun aFileRootValueIsReadBackAndBadOnesAreRefused() {
        val ih = ByteArray(20) { (it + 1).toByte() }
        val v = FileRootCodec.encode(ih, 123_456_789L, "Été " + "x".repeat(300))
        val seen = FileRootCodec.decode(v)!!
        assertEquals(ih.joinToString("") { "%02x".format(it) }, seen.v1Hash)
        assertEquals(123_456_789L, seen.size)
        assertTrue(seen.name.startsWith("Été ") && seen.name.toByteArray().size <= FileRootCodec.MAX_NAME_BYTES)
        assertTrue(v.size <= 512)
        assertEquals(null, FileRootCodec.decode(v.copyOf(v.size - 1)))
        assertEquals(null, FileRootCodec.decode(byteArrayOf(2) + v.copyOfRange(1, v.size)))
        assertEquals(null, FileRootCodec.decode(FileRootCodec.encode(ByteArray(20), 1, "z")))
        // a cut in the middle of a character is never made: « é » is two bytes
        val cut = FileRootCodec.decode(FileRootCodec.encode(ih, 1, "a" + "é".repeat(150)))!!
        assertTrue(cut.name.all { it == 'a' || it == 'é' })
        val key = FileRootCodec.dhtKey(ByteArray(32) { 7 })
        assertEquals(32 + "partage-racine".length, key.size)
    }
}
