package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class ServerMetTest {
    private val bundled = File("../app/src/main/assets/server.met")

    @Test fun tagsRoundTrip() {
        val tags = listOf(
            Ed2kTag.of(0x01, "Serveur é ✓"),
            Ed2kTag.of(0x0D, 7),
            Ed2kTag.of(0x92, 0xFFFFFFFFL),
            Ed2kTag.of(0x99, 5_000_000_000L),
            Ed2kTag(0x97, null, TagValue.U16(65000)),
            Ed2kTag(0x98, null, TagValue.U8(200)),
            Ed2kTag.named("users", 12345),
            Ed2kTag(null, "blob", TagValue.Blob(byteArrayOf(1, 2, 3))),
            Ed2kTag(0x01, null, TagValue.Hash16(ByteArray(16) { it.toByte() })),
        )
        val b = ByteBuffer.allocate(tags.sumOf { Ed2kTags.size(it) }).order(ByteOrder.LITTLE_ENDIAN)
        tags.forEach { Ed2kTags.write(b, it) }
        assertEquals(0, b.remaining())
        b.flip()
        assertEquals(tags, tags.map { Ed2kTags.read(b) })
    }

    @Test fun compactAndShortStringTags() {
        // eMule's compact form: type | 0x80, one-byte id; string type 0x11+n-1 holds n bytes.
        val b = ByteBuffer.wrap(byteArrayOf(0x92.toByte(), 0x01, 'a'.code.toByte(), 'b'.code.toByte(), 0x83.toByte(), 0x0D, 5, 0, 0, 0))
            .order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(Ed2kTag.of(0x01, "ab"), Ed2kTags.read(b))
        assertEquals(5L, Ed2kTags.read(b).long)
    }

    @Test fun bomIsDropped() {
        val s = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Serveur".toByteArray()
        val b = ByteBuffer.allocate(6 + s.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(2).putShort(1).put(1).putShort(s.size.toShort()).put(s).flip()
        assertEquals("Serveur", Ed2kTags.read(b).string)
    }

    @Test(expected = TagFormatException::class) fun truncatedTagFails() {
        Ed2kTags.read(ByteBuffer.wrap(byteArrayOf(2, 1, 0, 1, 50, 0, 'a'.code.toByte())).order(ByteOrder.LITTLE_ENDIAN))
    }

    @Test fun bundledListIsReadable() {
        val list = ServerMet.read(bundled.readBytes(), ServerOrigin.BUNDLED)
        assertTrue("serveurs : ${list.size}", list.size >= 20)
        assertTrue(list.all { it.port in 1..65535 && it.name.isNotBlank() })
        assertEquals(list.size, list.map { it.id }.toSet().size)
    }

    @Test fun writeThenReadKeepsEverything() {
        val e = ServerEntry(
            name = "Test", host = "176.123.5.89", port = 4725, description = "desc", users = 100, files = 2000,
            lowIdUsers = 30, maxUsers = 500, softFiles = 1000, hardFiles = 2000, version = "17.15", udpFlags = 0x7BB,
            tcpObfuscationPort = 4726, udpObfuscationPort = 4727, udpKey = 0xDEADBEEFL, pingMs = 42, lastSeen = 1_800_000_000,
            fails = 2, priority = ServerPriority.HIGH, static = true, origin = ServerOrigin.USER,
        )
        val dyn = ServerEntry(name = "Dyn", host = "ed2k.example.org", port = 4242, priority = ServerPriority.LOW)
        val back = ServerMet.read(ServerMet.write(listOf(e, dyn)), ServerOrigin.USER)
        // Each entry keeps its own origin; the one given to read() is only for files without it.
        assertEquals(listOf(e, dyn), back)
    }

    @Test fun truncatedFileKeepsWhatWasRead() {
        val bytes = ServerMet.write(listOf(ServerEntry("A", "1.2.3.4", 4661), ServerEntry("B", "5.6.7.8", 4662)))
        val list = ServerMet.read(bytes.copyOf(bytes.size - 3), ServerOrigin.DIRECTORY)
        assertEquals(listOf("A"), list.map { it.name })
    }

    @Test fun serverListMergesFiltersAndPrunes() {
        val dir = Files.createTempDirectory("srv").toFile()
        var t = 1000L
        val l = ServerList(File(dir, "server.met"), { listOf(ServerEntry("App", "176.123.5.89", 4725)) }, now = { t })
        l.load()
        // the app's list, plus the catalogue of less safe servers (SV-8)
        assertEquals(1, l.servers.value.count { it.origin != ServerOrigin.RISKY })
        assertEquals(RiskyServers.ALL.size, l.servers.value.count { it.origin == ServerOrigin.RISKY })
        val added = l.merge(
            listOf(
                ServerEntry("Local", "192.168.1.10", 4661), // home network: refused
                ServerEntry("Zero", "0.1.2.3", 4661),
                ServerEntry("BadPort", "8.8.8.8", 0),
                ServerEntry("Good", "8.8.4.4", 4661, users = 10),
                ServerEntry("Name", "srv.example.org", 4242),
                ServerEntry("Weird", "a b", 4242),
            ),
            ServerOrigin.SERVER,
        )
        assertEquals(2, added)
        l.setPriority("176.123.5.89:4725", ServerPriority.LOW)
        l.setStatic("8.8.4.4:4661", true)
        // A directory update must not undo the user's choices.
        l.merge(listOf(ServerEntry("App renamed", "176.123.5.89", 4725, users = 99)), ServerOrigin.DIRECTORY)
        val app = l.get("176.123.5.89:4725")!!
        assertEquals(ServerPriority.LOW, app.priority)
        assertEquals(99, app.users)
        // Learnt from a server: in quarantine until it answered twice with files (ServerTrust).
        assertTrue(l.candidates().none { it.id == "srv.example.org:4242" })
        repeat(2) { t += 120; l.onStatus("srv.example.org:4242", ServerUdpStatus(users = 1, files = 1)) }
        assertEquals("srv.example.org:4242", l.candidates().last { it.priority == ServerPriority.NORMAL }.id)
        assertEquals("176.123.5.89:4725", l.candidates().last().id)

        repeat(3) { l.onFailure("srv.example.org:4242"); l.onFailure("8.8.4.4:4661") }
        assertEquals(listOf("srv.example.org:4242"), l.pruneDead().map { it.id })
        assertNull(l.get("srv.example.org:4242"))
        t = 2000
        l.onStatus("8.8.4.4:4661", ServerUdpStatus(users = 5, files = 6, udpFlags = 0x20, pingMs = 30))
        assertEquals(0, l.get("8.8.4.4:4661")!!.fails)
        assertEquals(2000, l.get("8.8.4.4:4661")!!.lastSeen)
        l.save()

        // Reloaded from disk: user choices survive.
        val again = ServerList(File(dir, "server.met"), { emptyList() })
        again.load()
        assertTrue(again.get("8.8.4.4:4661")!!.static)
        assertEquals(ServerOrigin.SERVER, again.get("8.8.4.4:4661")!!.origin)
        assertEquals(ServerPriority.LOW, again.get("176.123.5.89:4725")!!.priority)
        assertFalse(File(dir, "server.met.tmp").exists())
        dir.deleteTree()
    }
}
