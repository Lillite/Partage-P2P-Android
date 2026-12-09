package fr.lillite.partage.ed2k

import org.dkf.jed2k.ServerConnection
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.server.CallbackRequestFailed
import org.dkf.jed2k.protocol.server.FoundFileSources
import org.dkf.jed2k.protocol.server.FoundFileSourcesObfu
import org.dkf.jed2k.protocol.server.Ipv6Source
import org.dkf.jed2k.protocol.server.ServerList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** eMule Qt's IPv6 extension on the server side (SE-18): docs/protocol/ipv6-spec.md §4, §6, §7. */
class EmuleQtIpv6Test {
    private val v6a = InetAddress.getByName("2a01:4f8::1") as Inet6Address
    private val v6b = InetAddress.getByName("2a01:4f8::2") as Inet6Address

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun sentinel_records_keep_the_stride() {
        // the sentinel record first: a parser that forgets the 16 bytes misreads the next one
        val b = le(16 + 1 + 6 + 16 + 6).put(ByteArray(16) { 1 }).put(2)
            .putInt(-1).putShort(4662).put(v6a.address)
            .put(byteArrayOf(5, 6, 7, 8)).putShort(4663)
        b.flip()
        val f = FoundFileSources()
        f.get(b)
        assertEquals(1, f.ipv6.size)
        assertArrayEquals(v6a.address, f.ipv6[0].address)
        assertEquals(4662, f.ipv6[0].port)
        assertEquals(1, f.sources.size)
        assertEquals(4663, f.sources.first().port)
    }

    @Test fun obfuscated_sentinel_has_its_address_last() {
        val hash = ByteArray(16) { 9 }
        val b = le(16 + 1 + 7 + 16 + 16 + 7).put(ByteArray(16)).put(2)
            .putInt(-1).putShort(4662).put(0x81.toByte()).put(hash).put(v6b.address)
            .put(byteArrayOf(5, 6, 7, 8)).putShort(4663).put(0)
        b.flip()
        val f = FoundFileSourcesObfu()
        f.get(b)
        assertEquals(1, f.ipv6.size)
        assertArrayEquals(hash, f.ipv6[0].userHash)
        assertArrayEquals(v6b.address, f.ipv6[0].address)
        assertEquals(1, f.sources.size)
    }

    @Test fun server_list_ipv6_block_is_optional() {
        val legacy = le(1 + 6).put(1).put(byteArrayOf(5, 6, 7, 8)).putShort(4661)
        legacy.flip()
        val a = ServerList().also { it.get(legacy) }
        assertEquals(1, a.size); assertTrue(a.ipv6.isEmpty())
        val ext = le(1 + 6 + 1 + 18).put(1).put(byteArrayOf(5, 6, 7, 8)).putShort(4661).put(1).put(v6a.address).putShort(4242)
        ext.flip()
        val b = ServerList().also { it.get(ext) }
        assertEquals(1, b.ipv6.size); assertEquals(4242, b.ipv6[0].port)
        // a count that overruns the packet is ignored
        val bad = le(1 + 6 + 1 + 10).put(1).put(byteArrayOf(5, 6, 7, 8)).putShort(4661).put(3).put(ByteArray(10))
        bad.flip()
        assertTrue(ServerList().also { it.get(bad) }.ipv6.isEmpty())
    }

    @Test fun callback_failure_names_its_target() {
        val f = CallbackRequestFailed()
        f.get(le(5).putInt(77).put(6).flip() as ByteBuffer, 5)
        assertEquals(77, f.target); assertEquals(6, f.reason)
        val empty = CallbackRequestFailed()
        empty.get(le(0), 0)
        assertEquals(0, empty.target)
    }

    @Test fun udp_sources_skip_the_sentinel_bytes() {
        val got = mutableListOf<Any>()
        val listener = object : ServerUdpListener {
            override fun onSources(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) { got.add(sources) }
            override fun onSourcesV6(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) { got.add("v6" to sources) }
        }
        ServerUdp(0, listener).use { udp ->
            val b = le(2 + 16 + 1 + 6 + 16 + 6).put(0xE3.toByte()).put(0x9B.toByte()).put(ByteArray(16)).put(2)
                .put(byteArrayOf(-1, -1, -1, -1)).putShort(4662).put(v6a.address)
                .put(byteArrayOf(5, 6, 7, 8)).putShort(4663)
            b.flip()
            udp.handle("s", b)
        }
        assertEquals(listOf(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(5, 6, 7, 8)), 4663)), got[0])
        @Suppress("UNCHECKED_CAST")
        val v6 = (got[1] as Pair<String, List<InetSocketAddress>>).second
        assertEquals(InetSocketAddress(v6a, 4662), v6.single())
    }

    @Test fun acceptance_rules() {
        fun ok(s: String) = Ipv6Rules.isGlobalUnicast(InetAddress.getByName(s))
        assertTrue(ok("2a01:4f8::1"))
        assertTrue(ok("2600:1f18::5"))
        for (bad in listOf("::1", "fe80::1", "fd00::1", "64:ff9b::1.2.3.4", "100::1", "2001::1", "2001:20::1", "2001:db8::1", "2002::1", "5f00::1", "ff02::1")) {
            assertFalse(bad, ok(bad))
        }
        assertFalse(ok("1.2.3.4"))
    }

    @Test fun server_met_keeps_ipv6_entries() {
        val list = listOf(
            ServerEntry("v6 seul", "2a01:4f8:0:0:0:0:0:1", 4661),
            ServerEntry("double pile", "176.123.5.89", 4725, ipv6 = "2a01:4f8:0:0:0:0:0:2"),
            ServerEntry("nom", "ed2k.example.org", 4661),
        )
        val back = ServerMet.read(ServerMet.write(list), ServerOrigin.DIRECTORY)
        assertEquals(3, back.size)
        val only = back.first { it.name == "v6 seul" }
        assertTrue(only.ipv6Only)
        assertEquals("[2a01:4f8:0:0:0:0:0:1]:4661", only.id)
        assertEquals("2a01:4f8:0:0:0:0:0:2", back.first { it.name == "double pile" }.ipv6)
        assertEquals("", back.first { it.name == "nom" }.ipv6)
        // the header of an IPv6-only entry is 0 (stock eMule drops it rather than misdialling)
        val raw = ServerMet.write(list.take(1))
        assertArrayEquals(ByteArray(4), raw.copyOfRange(5, 9))
    }

    @Test fun text_lists_read_ipv6_servers() {
        val l = ServerSources.readText(
            "ed2k://|server|[2a01:4f8::1]|4661|/ ed2k://|server|176.123.5.89|4725|/|v6=[2a01:4f8::2]|/",
            ServerOrigin.SECONDARY,
        )
        assertEquals(2, l.size)
        assertTrue(l[0].ipv6Only)
        assertEquals("2a01:4f8:0:0:0:0:0:2", l[1].ipv6)
        val lines = ServerSources.readText("[2a01:4f8::3]:4661\n1.2.3.4:4661\n", ServerOrigin.SECONDARY)
        assertEquals(2, lines.size)
    }

    private class Sent { val list = mutableListOf<Pair<Byte, ByteArray>>() }

    private fun ipv6(
        reached: MutableList<String> = mutableListOf(),
        fallbacks: MutableList<Int> = mutableListOf(),
        clock: LongArray = longArrayOf(1_000_000),
        ours: InetAddress? = v6a,
    ) = ServerIpv6(
        ours = { ours },
        reach = { _, at, _, _ -> reached += at },
        callBack = { at, _ -> reached += "rappel $at" },
        blocked = { it == v6b },
        fallback = { _, id, _ -> fallbacks += id; true },
        now = { clock[0] },
    )

    @Test fun login_sources_and_callback() {
        val reached = mutableListOf<String>()
        val n = ipv6(reached)
        assertArrayEquals(v6a.address, n.loginAddress())
        val doc = InetAddress.getByName("2001:db8::9").address
        n.sources(Hash.random(false), listOf(
            Ipv6Source(InetAddress.getByName("2600:1f18::5").address, 4662, 0, null),
            Ipv6Source(doc, 4662, 0, null), // documentation prefix: refused
            Ipv6Source(v6b.address, 4662, 0, null), // banned
            Ipv6Source(InetAddress.getByName("2600:1f18::6").address, 0, 0, null), // no port
        ))
        assertEquals(listOf("[2600:1f18:0:0:0:0:0:5]:4662"), reached)
        n.callback(Ipv6Source(InetAddress.getByName("2600:1f18::7").address, 4663, 1, ByteArray(16) { 3 }))
        assertEquals("rappel [2600:1f18:0:0:0:0:0:7]:4663", reached.last())
        // without an IPv6 of our own: nothing announced, nothing dialled
        val none = ipv6(ours = null)
        assertNull(none.loginAddress())
    }

    @Test fun verdict_opt_in_and_requests() {
        val fallbacks = mutableListOf<Int>()
        val clock = longArrayOf(1_000_000)
        val n = ipv6(fallbacks = fallbacks, clock = clock)
        val key = Any()
        val sent = Sent()
        // assumed reachable (not probed): no verdict, no request
        n.ident(key, 0x03, 1, null) { op, p -> sent.list += op to p }
        assertEquals(ServerIpv6.Verdict.UNKNOWN, n.verdict)
        assertEquals(ServerConnection.OP_IPV6_CALLBACK_OPTIN, sent.list.single().first)
        assertArrayEquals(byteArrayOf(1), sent.list.single().second)
        assertFalse(n.ask(key, 77, Hash.random(false)) { op, p -> sent.list += op to p })
        // probed and reachable: requests allowed
        n.ident(key, 0x07, 1, null) { op, p -> sent.list += op to p }
        assertEquals(ServerIpv6.Verdict.REACHABLE, n.verdict)
        assertTrue(n.ask(key, 77, Hash.random(false)) { op, p -> sent.list += op to p })
        assertEquals(ServerConnection.OP_IPV6_CALLBACK_REQUEST, sent.list.last().first)
        assertEquals(77, ByteBuffer.wrap(sent.list.last().second).order(ByteOrder.LITTLE_ENDIAN).int)
        // refused « target not opted in »: next route at once, not asked again for 30 min
        assertTrue(n.failed(key, 77, 6) != null)
        assertFalse(n.ask(key, 77, Hash.random(false)) { _, _ -> })
        // a timeout moves the source on as well
        assertTrue(n.ask(key, 88, Hash.random(false)) { _, _ -> })
        clock[0] += ServerIpv6.TIMEOUT_MS
        assertEquals(listOf(88), n.expired(key, clock[0]).map { it.first })
        // refusals 1 to 3 stop requests to this server until the next ident
        assertTrue(n.ask(key, 99, Hash.random(false)) { _, _ -> })
        n.failed(key, 99, 3)
        assertFalse(n.ask(key, 100, Hash.random(false)) { _, _ -> })
        n.ident(key, 0x07, 1, null) { _, _ -> }
        assertTrue(n.ask(key, 100, Hash.random(false)) { _, _ -> })
        // probed without « reachable »: firewalled
        n.ident(key, 0x05, 0, null) { _, _ -> }
        assertEquals(ServerIpv6.Verdict.UNREACHABLE, n.verdict)
    }
}
