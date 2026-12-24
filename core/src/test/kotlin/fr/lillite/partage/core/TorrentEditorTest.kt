package fr.lillite.partage.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LF-6, LF-7: editing a .torrent keeps its identity unless « private » or « source » change. */
class TorrentEditorTest {
    // keys of a v2 file tree are file names: non-ASCII bytes must come back unchanged
    private val torrent: ByteArray = Bencoding.encode(mapOf(
        "announce" to "udp://a.example:1/announce",
        "x-unknown" to listOf(1L, "two"),
        "info" to mapOf(
            "name" to "Été", "piece length" to 16384L, "pieces" to ByteArray(20), "length" to 10L,
            "x-own" to mapOf(String("é".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1) to 1L),
        ),
    ))

    @Test fun fieldsOutsideInfoChangeWithoutChangingTheHash() {
        val before = TorrentFiles.inspect(torrent)
        val f = TorrentEditor.read(torrent)
        assertEquals(listOf(listOf("udp://a.example:1/announce")), f.tiers)
        val edited = f.copy(
            tiers = listOf(listOf("udp://a.example:1/announce", "udp://b.example:2/announce"), listOf("https://c.example/announce")),
            webSeeds = listOf("https://seed.example/"), nodes = listOf("router.example:6881", "[2001:db8::1]:6881", "faux"),
            comment = "Commentaire", createdBy = "Partage P2P", creationDate = 1_700_000_000L,
        )
        val r = TorrentEditor.apply(torrent, edited)
        assertFalse(r.identityChanged)
        assertEquals(before.v1Hash, r.v1Hash)
        val after = TorrentFiles.inspect(r.bytes)
        assertEquals(before.v1Hash, after.v1Hash)
        val back = TorrentEditor.read(r.bytes)
        assertEquals(edited.tiers, back.tiers)
        assertEquals(listOf("https://seed.example/"), back.webSeeds)
        assertEquals(listOf("router.example:6881", "[2001:db8::1]:6881"), back.nodes)
        assertEquals("Commentaire", back.comment)
        assertEquals(1_700_000_000L, back.creationDate)
        // a key the editor does not know stays
        assertTrue("x-unknown" in Bencoding.decodeSpanned(r.bytes).values)
    }

    @Test fun privateAndSourceGiveANewTorrentAndAPrivateOneLosesItsNodes() {
        val f = TorrentEditor.read(torrent)
        val r = TorrentEditor.apply(torrent, f.copy(isPrivate = true, source = "SRC", nodes = listOf("n.example:1")))
        assertTrue(r.identityChanged)
        val info = TorrentFiles.inspect(r.bytes)
        assertTrue(info.privateFlag)
        assertEquals(r.v1Hash, info.v1Hash)
        val back = TorrentEditor.read(r.bytes)
        assertEquals("SRC", back.source)
        assertTrue(back.nodes.isEmpty())
        // every other byte of the info dictionary is kept: removing both again gives the first torrent
        val again = TorrentEditor.apply(r.bytes, back.copy(isPrivate = false, source = ""))
        assertEquals(TorrentFiles.inspect(torrent).v1Hash, again.v1Hash)
        assertArrayEquals(Bencoding.decodeSpanned(torrent).raw("info"), Bencoding.decodeSpanned(again.bytes).raw("info"))
    }

    @Test fun emptyFieldsAreLeftOutAndNodesAreChecked() {
        val r = TorrentEditor.apply(torrent, TorrentEditor.Fields())
        val top = Bencoding.decodeSpanned(r.bytes).values
        assertFalse("announce" in top)
        assertFalse("url-list" in top)
        assertFalse("comment" in top)
        assertFalse("creation date" in top)
        assertNull(TorrentEditor.node("host:0"))
        assertNull(TorrentEditor.node("2001:db8::1:80"))
        assertEquals(6881L, TorrentEditor.node("[::1]:6881")!![1])
        assertEquals(Bencoding.encode(mapOf("b" to 1L, "a" to 2L)).toString(Charsets.US_ASCII), "d1:ai2e1:bi1ee")
    }
}
