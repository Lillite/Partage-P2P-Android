package fr.lillite.partage.ed2k

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** On Android an exception that leaves a thread closes the whole app: a peer hanging up must never do it. */
class PeerBridgeCutTest {
    private val escaped = CopyOnWriteArrayList<Throwable>()
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    init {
        Thread.setDefaultUncaughtExceptionHandler { _, e -> escaped += e }
    }

    @After fun back() = Thread.setDefaultUncaughtExceptionHandler(before)

    /** Closed by the other side before the bridge used it: a closed socket refuses both its streams. */
    private class Gone : PeerStream {
        val closed = CountDownLatch(1)
        override val input: InputStream get() = throw IOException("Socket is closed")
        override val output: OutputStream get() = throw IOException("Socket is closed")
        override val kind = "IPv6"
        override val remote = "[2001:db8::1]:4662"
        override fun close() = closed.countDown()
    }

    private fun assertNothingEscaped(bridge: PeerBridge, s: Gone) {
        assertEquals("flux jamais fermé", true, s.closed.await(5, TimeUnit.SECONDS))
        Thread.sleep(300) // the other thread of the join
        assertEquals(emptyList<Throwable>(), escaped.toList())
        assertEquals(emptyList<PeerBridge.Link>(), bridge.links())
    }

    @Test fun anOutgoingPeerAlreadyGoneIsOnlyClosed() {
        val bridge = PeerBridge()
        val gone = Gone()
        val at = bridge.outgoing("IPv6", gone.remote, null, gone, idleMs = 1_000) { null }
        Socket().use {
            it.connect(at, 5_000)
            assertNothingEscaped(bridge, gone)
        }
    }

    @Test fun anIncomingPeerAlreadyGoneIsOnlyClosed() {
        val bridge = PeerBridge()
        val gone = Gone()
        ServerSocket(0).use { jed2k ->
            bridge.incoming(gone, InetSocketAddress(jed2k.inetAddress, jed2k.localPort), null)
            assertNothingEscaped(bridge, gone)
        }
    }

    @Test fun aPhoneWithoutASocketLeftOnlyGivesThePeerUp() {
        val gone = Gone()
        val at = PeerBridge { throw IOException("Too many open files") }.outgoing("IPv6", gone.remote, null, gone) { null }
        assertEquals(null, at)
        assertEquals("flux jamais fermé", 0L, gone.closed.count)
    }

    @Test fun aPeerThatCannotBeReachedAgainIsOnlyRefused() {
        val bridge = PeerBridge()
        val at = bridge.outgoing("IPv6", "[2001:db8::1]:4662", null, null, idleMs = 1_000) { throw IOException("Too many open files") }
        Socket().use {
            it.connect(at, 5_000)
            it.soTimeout = 5_000
            assertEquals(-1, it.getInputStream().read())
        }
        assertEquals(emptyList<Throwable>(), escaped.toList())
    }
}
