package fr.lillite.partage.ed2k

import fr.lillite.partage.core.SharedIndex
import fr.lillite.partage.core.chat.Attachment
import fr.lillite.partage.core.chat.ChatCodec
import fr.lillite.partage.core.index.Ed2kIndexShare
import fr.lillite.partage.core.index.Ed2kStoredFile
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.Serializable
import org.dkf.jed2k.protocol.tag.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The hexadecimal examples of docs/specs (public specifications of our protocol extensions) are
 * the output of the real codecs: each one marked `<!-- exemple: name -->` is rebuilt here and
 * compared byte for byte, and each example of the documents must be known here.
 */
class SpecExamplesTest {
    private val specs: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs/specs") }.first { it.isDirectory }

    /** Examples of each document (French and English): name → hex. */
    private val examples: Map<String, Map<String, String>> by lazy {
        val re = Regex("""<!-- exemple: ([a-z0-9-]+) -->\s*```text\s*([0-9a-f ]+?)\s*```""")
        specs.listFiles { f -> f.name.endsWith(".md") }!!.associate { f ->
            val text = f.readText()
            val list = re.findAll(text).map { it.groupValues[1] to it.groupValues[2] }.toList()
            assertEquals("exemple en double dans ${f.name}", list.size, list.map { it.first }.toSet().size)
            // a marker whose block is not a lowercase hex text block would silently escape the comparison
            assertEquals("marqueur d'exemple sans bloc hexadécimal lisible dans ${f.name}", Regex("<!-- exemple: [a-z0-9-]+ -->").findAll(text).count(), list.size)
            f.name to list.toMap()
        }
    }

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02x".format(it) }
    private fun hex(s: Serializable): String {
        val b = ByteBuffer.allocate(s.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        s.put(b)
        return hex(b.array())
    }

    private val id = 0x0102030405060708L
    private val at = 1_765_360_800_000L
    private val user = ByteArray(16) { it.toByte() }

    private fun built(): Map<String, String> {
        val nat = NatTraversal(null, 0, user, { emptyList() }, {})
        val index = IndexExchange({ null })
        try {
            val entry = SharedIndex.Entry("0123456789abcdef0123456789abcdef01234567", "ubuntu-26.04.iso", 5_000_000_000L, 1, "iso")
            return mapOf(
                "hello-ppx" to hex(Tag.tag(0.toByte(), Ed2kLinks.TAG_VERSION, Ed2kLinks.VERSION)),
                "hello-ppv6" to hex(Tag.tag(0.toByte(), Ed2kLinks.TAG_IPV6, "[2001:db8::10]:4662")),
                "hello-ppnt" to hex(Tag.tag(0.toByte(), Ed2kLinks.TAG_NAT, "192.0.2.10:4665")),
                "annuaire-fiche" to hex(Directory.entryOf(
                    DirectoryConfig(enabled = true, pseudo = "Alice"),
                    DirectoryMe(Hash.fromString("00112233445566778899AABBCCDDEEFF"), "192.0.2.10", 4662, 42, false),
                )),
                "chat-message" to hex(ChatCodec.message(id, at, "Salut")),
                "chat-salon" to hex(ChatCodec.message(id, at, "Salut", room = "linux")),
                "chat-piece-jointe" to hex(ChatCodec.message(id, at, "", listOf(Attachment("photo.jpg", 123_456, "0123456789abcdef0123456789abcdef", "image/jpeg")))),
                "chat-lu" to hex(ChatCodec.receipt(ChatCodec.KIND_READ, listOf(1L, 2L))),
                "index-requete" to hex(index.packet(IndexExchange.KIND_REQUEST, 7, SharedIndex.encodeRequest(SharedIndex.Request("ubuntu", 0, 50)))),
                "index-reponse" to hex(index.packet(IndexExchange.KIND_ANSWER, 7, SharedIndex.encodeAnswer(SharedIndex.Answer(listOf(entry), false)))),
                "index-reponse-v2" to hex(index.packet(IndexExchange.KIND_ANSWER, 7, SharedIndex.encodeAnswer(
                    SharedIndex.Answer(listOf(entry.copy(seeds = 12, seen = 1_765_000_000_000L)), false), SharedIndex.VERSION_POPULARITY,
                ))),
                "index-refus" to hex(index.packet(IndexExchange.KIND_REFUSED, 7, ByteArray(0))),
                "index-emule-requete" to hex(index.packet(IndexExchange.KIND_ED2K_REQUEST, 7, Ed2kIndexShare.encodeRequest(0))),
                "index-emule-reponse" to hex(index.packet(IndexExchange.KIND_ED2K_ANSWER, 7, Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(0), { _, _ ->
                    listOf(1L to Ed2kStoredFile("0123456789abcdef0123456789abcdef", "ubuntu-26.04.iso", 5_000_000_000L, 12, 3, 1_765_000_000_000L))
                }, emptySet())!!)),
                "natt-punch" to hex(nat.packet(NatTraversal.PUNCH, 0x01020304) { put(user).put(NatTraversal.ROLE_INIT) }),
                "natt-data" to hex(nat.packet(NatTraversal.DATA, 0x01020304) { putInt(0).put("AB".toByteArray()) }),
                "natt-ack" to hex(nat.packet(NatTraversal.ACK, 0x01020304) { putInt(1).putShort(64) }),
                "natt-ack-sack" to hex(nat.packet(NatTraversal.ACK, 0x01020304) { putInt(1).putShort(64).putLong(0b101) }),
                "lan" to hex(LanCast.packet(user, 4662)),
            )
        } finally {
            nat.close()
        }
    }

    @Test fun everyExampleIsTheOutputOfTheRealCodec() {
        val b = built()
        assertEquals("exemples des spécifications sans test, ou tests sans exemple", b.keys, examples.values.flatMap { it.keys }.toSet())
        for ((file, list) in examples) for ((name, expected) in list) {
            assertEquals("exemple « $name » de $file", b.getValue(name), expected.trim().replace(Regex("\\s+"), " "))
        }
        // the English version of a specification carries the same examples as the French one
        for ((file, list) in examples) if (file.endsWith(".en.md")) {
            assertEquals("exemples de $file", examples[file.removeSuffix(".en.md") + ".md"]?.keys, list.keys)
        }
    }

    @Test fun examplesDecodeBack() {
        val dir = Directory.parse(listOf(Directory.entryOf(
            DirectoryConfig(enabled = true, pseudo = "Alice"),
            DirectoryMe(Hash.fromString("00112233445566778899AABBCCDDEEFF"), "192.0.2.10", 4662, 42, false),
        ))).single()
        assertEquals("Alice", dir.pseudo)
        assertEquals("192.0.2.10", dir.host)
        assertEquals(4662, dir.port)
        assertEquals(42, dir.fileCount)
        val msg = ChatCodec.decode(ChatCodec.message(id, at, "Salut", room = "linux"))!!
        assertEquals(id, msg.id); assertEquals(at, msg.sentAt); assertEquals("Salut", msg.text); assertEquals("linux", msg.room)
        assertEquals(listOf(1L, 2L), ChatCodec.decode(ChatCodec.receipt(ChatCodec.KIND_READ, listOf(1L, 2L)))!!.ids)
        assertEquals("ubuntu", SharedIndex.decodeRequest(SharedIndex.encodeRequest(SharedIndex.Request("ubuntu", 0, 50)))!!.text)
        val lan = LanCast.parse(LanCast.packet(user, 4662))!!
        assertTrue(lan.first.contentEquals(user)); assertEquals(4662, lan.second)
    }
}
