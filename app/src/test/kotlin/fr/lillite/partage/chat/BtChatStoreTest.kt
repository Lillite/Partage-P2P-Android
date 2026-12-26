package fr.lillite.partage.chat

import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
import fr.lillite.partage.ed2k.SecretSealer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** LF-20: the chat's sealed file: identities, nicknames, rooms and blocked authors kept; never in plain. */
class BtChatStoreTest {
    /** A sealer that turns every byte, so that a plain write would show. */
    private object Turned : SecretSealer {
        override fun seal(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x5a).toByte() }

        override fun open(sealed: ByteArray) = seal(sealed)
    }

    private val dir: File = Files.createTempDirectory("chat").toFile()
    private val file = File(dir, "chat-biglybt.bin")

    @Test
    fun everythingComesBackAfterARestartAndNothingIsInPlain() {
        val room = "Download: Été à Paris {0A0B}"
        val a = BtChatStore(file, Turned)
        a.save(room, byteArrayOf(1, 2, 3))
        a.setNick(room, "  marée  ")
        a.join(room)
        a.join("BiglyBT: General: Help")
        a.block("0123456789abcdef")
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("rien en clair sur le disque", "General" in raw || "marée" in raw)

        val b = BtChatStore(file, Turned)
        assertArrayEquals(byteArrayOf(1, 2, 3), b.load(room))
        assertEquals("le nom accentué du salon reste entier", "marée", b.nick(room))
        assertEquals(listOf(room, "BiglyBT: General: Help"), b.rooms())
        assertEquals(setOf("0123456789abcdef"), b.blocked())
        b.leave(room)
        b.unblock("0123456789abcdef")
        val c = BtChatStore(file, Turned)
        assertEquals(listOf("BiglyBT: General: Help"), c.rooms())
        assertTrue(c.blocked().isEmpty())
        assertArrayEquals("l'identité reste quand on quitte un salon", byteArrayOf(1, 2, 3), c.load(room))
    }

    /** Le Keystore peut refuser de lire pendant un moment, puis se remettre. */
    private class Capricious(var down: Boolean) : SecretSealer {
        override fun seal(plain: ByteArray) = Turned.seal(plain)

        override fun open(sealed: ByteArray) = if (down) error("Keystore occupé") else Turned.open(sealed)
    }

    @Test
    fun aPassingKeystoreErrorLosesNothing() {
        BtChatStore(file, Turned).save("salon", byteArrayOf(1, 2, 3))
        BtChatStore(file, Turned).join("salon")
        val keystore = Capricious(down = true)
        val s = BtChatStore(file, keystore)
        assertTrue(s.rooms().isEmpty())
        keystore.down = false
        s.join("autre")
        assertEquals(listOf("salon", "autre"), BtChatStore(file, Turned).rooms())
        assertArrayEquals(byteArrayOf(1, 2, 3), BtChatStore(file, Turned).load("salon"))
    }

    @Test
    fun anIdentityMadeDuringTheErrorNeverReplacesTheOldOne() {
        BtChatStore(file, Turned).save("salon", byteArrayOf(1, 2, 3))
        val keystore = Capricious(down = true)
        val s = BtChatStore(file, keystore)
        assertEquals(null, s.load("salon"))
        keystore.down = false
        s.save("salon", byteArrayOf(9))
        // le salon ouvert garde son identité provisoire en mémoire et l'enregistre de nouveau
        s.save("salon", byteArrayOf(9))
        assertArrayEquals(byteArrayOf(1, 2, 3), BtChatStore(file, Turned).load("salon"))
        assertArrayEquals(byteArrayOf(1, 2, 3), s.load("salon"))
        assertArrayEquals(byteArrayOf(1, 2, 3), BtChatStore(file, Turned).load("salon"))
    }

    @Test
    fun aFileThatNoLongerOpensIsPutAsideNotReplaced() {
        BtChatStore(file, Turned).join("salon")
        val before = file.readBytes()
        BtChatStore(file, Capricious(down = true)).join("neuf")
        val aside = dir.listFiles().orEmpty().single { it.name.startsWith(file.name + ".illisible") }
        assertArrayEquals(before, aside.readBytes())
        assertEquals(listOf("neuf"), BtChatStore(file, Turned).rooms())
    }

    @Test
    fun aFileThatNoLongerOpensStartsEmpty() {
        file.writeBytes(byteArrayOf(9, 9, 9))
        val s = BtChatStore(file, Turned)
        assertTrue(s.rooms().isEmpty())
        assertEquals("", s.nick("x"))
        s.setNick("x", "y".repeat(100))
        assertEquals(32, s.nick("x").length)
    }

    @Test
    fun filterHidesBlockedAndUnwantedButNeverOurs() {
        fun line(id: String, author: String, text: String, mine: Boolean = false) = VuzeChat.Line(id, "n", text, 0, mine, author)
        val lines = listOf(line("1", "a", "bonjour"), line("2", "b", "achetez du v\u0456\u0430gra"), line("3", "c", "salut"), line("4", "me", "viagra ?", mine = true))
        val shown = BtChatFilter.apply(lines, setOf("c"), listOf("viagra"), showHidden = false)
        assertEquals(listOf("1", "4"), shown.lines.map { it.id })
        assertEquals(2, shown.hidden)
        assertEquals("tout revient à la demande", 4, BtChatFilter.apply(lines, setOf("c"), listOf("viagra"), showHidden = true).lines.size)
    }
}
