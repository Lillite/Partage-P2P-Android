package fr.lillite.partage.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedIndexTest {
    private fun h(i: Int) = "%040x".format(i)
    private fun e(i: Int, name: String) = SharedIndex.Entry(h(i), name, 1000L + i, 1, "MOVIE", listOf("dir/$name.mkv"))

    @Test fun messagesRoundTrip() {
        val r = SharedIndex.Request("linux iso", 300, 300)
        assertEquals(r, SharedIndex.decodeRequest(SharedIndex.encodeRequest(r)))
        val a = SharedIndex.Answer(listOf(e(1, "Linux A"), e(2, "Linux B")), more = true)
        assertEquals(a, SharedIndex.decodeAnswer(SharedIndex.encodeAnswer(a)))
        assertNull(SharedIndex.decodeAnswer(byteArrayOf(1, 0, 0x7f, 0x7f)))
        assertNull(SharedIndex.decodeRequest(byteArrayOf(9)))
    }

    @Test fun bigAnswersAreCutAndSayThereIsMore() {
        val many = (1..300).map { SharedIndex.Entry(h(it), "Linux " + "x".repeat(250), 1, 1, null, listOf("p".repeat(200), "q".repeat(200), "r".repeat(200))) }
        val b = SharedIndex.encodeAnswer(SharedIndex.Answer(many, more = false))
        assertTrue(b.size <= SharedIndex.MAX_ANSWER)
        val a = SharedIndex.decodeAnswer(b)!!
        assertTrue(a.more)
        assertTrue(a.entries.size in 20 until 300)
    }

    @Test fun answersAreChecked() {
        val ok = SharedIndex.validate(listOf(e(1, "Linux Mint"), e(1, "Linux Mint"), e(2, "Windows"), e(3, "linux pthc"),
            SharedIndex.Entry(h(4), "Linux", -1, 1)), "linux")
        assertEquals(listOf(h(1)), ok.map { it.hash })
    }

    private class Peer(override val id: String, val answer: (SharedIndex.Request) -> SharedIndex.Answer?) : IndexPeer {
        var asked = 0
        override suspend fun ask(request: ByteArray): ByteArray {
            asked++
            val r = SharedIndex.decodeRequest(request)!!
            return answer(r)?.let { SharedIndex.encodeAnswer(it) } ?: byteArrayOf(1, 2, 3)
        }
    }

    @Test fun peersArePagedMergedAndLiarsDropped() = runTest {
        val honest = Peer("a") { r -> if (r.offset == 0) SharedIndex.Answer(listOf(e(1, "Linux A"), e(2, "Linux B")), more = true).also { } else SharedIndex.Answer(listOf(e(3, "Linux C")), false) }
        val other = Peer("b") { SharedIndex.Answer(listOf(e(2, "Linux B")), false) }
        val liar = Peer("c") { SharedIndex.Answer((10..30).map { e(it, "Casino bonus") }, true) }
        val broken = Peer("d") { null }
        val src = RemoteIndexSource({ listOf(honest, other, liar, broken) })
        val pager = src.pager(SearchQuery("linux"))
        val got = ArrayList<SearchHit>()
        assertTrue(pager.next { got += it })
        assertEquals(h(2), (got.first().id as ContentId.BtInfoHash).hex) // given by two users
        assertEquals(2, got.size)
        assertFalse(pager.next { got += it })
        assertEquals(3, got.size)
        assertEquals(1, liar.asked) // not asked again
        assertEquals(1, broken.asked)
        assertEquals(1, other.asked)
    }

    @Test fun rateLimit() {
        val l = SharedIndex.RateLimit(perMinute = 2)
        assertTrue(l.allow("p", 0)); assertTrue(l.allow("p", 1)); assertFalse(l.allow("p", 2)); assertTrue(l.allow("p", 61_000))
    }
}
