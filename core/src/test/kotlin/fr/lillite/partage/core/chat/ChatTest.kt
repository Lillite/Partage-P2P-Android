package fr.lillite.partage.core.chat

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ChatTest {
    @Test fun codecRoundTrip() {
        val a = Attachment("photo d'été.jpg", 123_456, "0123456789abcdef0123456789abcdef", "image/jpeg")
        val f = ChatCodec.decode(ChatCodec.message(42, 1_700_000_000_000, "Salut\nça va ?", listOf(a), "films"))!!
        assertEquals(ChatCodec.KIND_MESSAGE, f.kind)
        assertEquals(42L, f.id)
        assertEquals(1_700_000_000_000, f.sentAt)
        assertEquals("Salut\nça va ?", f.text)
        assertEquals(listOf(a), f.attachments)
        assertEquals("films", f.room)
        val r = ChatCodec.decode(ChatCodec.receipt(ChatCodec.KIND_READ, listOf(1, 2, 3)))!!
        assertEquals(listOf(1L, 2L, 3L), r.ids)
    }

    @Test fun codecNeverThrows() {
        val rnd = java.util.Random(7)
        repeat(5_000) { val b = ByteArray(rnd.nextInt(80)); rnd.nextBytes(b); ChatCodec.decode(b) }
        assertNull(ChatCodec.decode(ByteArray(0)))
        // a hostile file name loses its path
        val f = ChatCodec.decode(ChatCodec.message(1, 0, "", listOf(Attachment("../../etc/passwd", 1, "ab")), ""))!!
        assertEquals("passwd", f.attachments.single().name)
    }

    @Test fun statesOnlyMoveForward() {
        assertTrue(MessageState.SENT.before(MessageState.RECEIVED))
        assertTrue(MessageState.RECEIVED.before(MessageState.READ))
        assertTrue(!MessageState.READ.before(MessageState.RECEIVED))
        assertTrue(!MessageState.SENT.before(MessageState.FAILED))
    }

    @Test fun outboxKeepsAndBacksOff() {
        val dir = Files.createTempDirectory("outbox").toFile()
        var now = 1_000_000L
        val f = java.io.File(dir, "envois.tsv")
        val o = Outbox(f) { now }
        o.add(Outbox.Item(7, "abc", "10.0.0.1", 4662, "bonjour\tà toi", listOf(Attachment("a b.txt", 3, "ff")), created = now))
        assertEquals(1, o.due().size)
        o.tried(7)
        assertTrue(o.due().isEmpty())
        now += Outbox.FIRST_RETRY
        assertEquals(1, o.due().size)
        // kept on disk: a restart finds it again
        val again = Outbox(f) { now }.all().single()
        assertEquals("bonjour\tà toi", again.text)
        assertEquals("a b.txt", again.attachments.single().name)
        o.readdress("abc", "10.0.0.9", 1234)
        assertEquals("10.0.0.9", o.all().single().host)
        now += Outbox.MAX_RETRY * 100
        assertEquals(1, o.expired(Outbox.MAX_RETRY).size)
        assertTrue(o.all().isEmpty())
        dir.deleteTree()
    }

    /** The type holds a "/" (image/png), which also separates two attachments. */
    @Test fun attachmentsSurviveARestart() {
        val list = listOf(
            Attachment("photo d'été / plage|1+1 %.png", 123_456, "0123456789abcdef0123456789abcdef", "image/png"),
            Attachment("dessin.svg", 0, "ff", "image/svg+xml"),
            Attachment("sans type.bin", 5_000_000_000, "ab"),
            Attachment("", 1, "cd", "application/octet-stream"),
        )
        for (n in 0..list.size) assertEquals(list.take(n), AttachmentText.decode(AttachmentText.encode(list.take(n))))
        assertEquals(list.reversed(), AttachmentText.decode(AttachmentText.encode(list.reversed())))
        assertEquals(emptyList<Attachment>(), AttachmentText.decode("abîmé"))
        assertEquals("a damaged entry does not take the next one away", list.take(1), AttachmentText.decode("ab|x|image/png|f.png/" + AttachmentText.encode(list.take(1))))

        val dir = Files.createTempDirectory("outbox").toFile()
        val f = java.io.File(dir, "envois.tsv")
        Outbox(f).add(Outbox.Item(7, "abc", "10.0.0.1", 4662, "", list, created = 1))
        assertEquals(list, Outbox(f).all().single().attachments)
        dir.deleteTree()
    }

    @Test fun learnerLearns() {
        val dir = Files.createTempDirectory("filtre").toFile()
        val l = SpamLearner(java.io.File(dir, "f.tsv"))
        assertNull(l.score("gagne un iphone gratuit"))
        repeat(6) {
            l.learn("gagne un iphone gratuit clique vite promo $it", true)
            l.learn("salut tu aurais la suite de la série $it ?", false)
        }
        assertTrue(l.score("iphone gratuit promo")!! > SpamLearner.THRESHOLD)
        assertTrue(l.score("tu as la suite de la série ?")!! < 0.5)
        // kept on disk
        assertNotNull(SpamLearner(java.io.File(dir, "f.tsv")).score("iphone gratuit promo"))
        dir.deleteTree()
    }

    @Test fun trapsSeeTricks() {
        assertNotNull(SpamTraps.disguised("vіagra pas chère")) // Cyrillic i
        assertNull(SpamTraps.disguised("Привет, как дела ?")) // plain Russian is not a trick
        assertNotNull(SpamTraps.disguised("pro​mo"))
        assertEquals("viagra", SpamTraps.fold("vіаgrа"))
        assertNotNull(SpamTraps.shortLink("regarde bit.ly/abc"))
        assertNotNull(SpamTraps.rawAddress("viens sur 45.12.33.1:8080"))
        assertNull(SpamTraps.rawAddress("version 1.2.3"))
        val w = SpamTraps.Waves { 0 }
        assertNull(w.check("u1", "a", "Super offre du jour"))
        assertNull(w.check("u2", "b", "Super offre du jour"))
        assertNotNull(w.check("u3", "c", "super  offre du JOUR"))
        assertNull(w.check("u9", "x", "1"))
        assertNull(w.check("u9", "y", "2"))
        assertNotNull(w.check("u9", "z", "3"))
    }
}
