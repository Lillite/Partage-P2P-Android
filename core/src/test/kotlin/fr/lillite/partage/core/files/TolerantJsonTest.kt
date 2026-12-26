package fr.lillite.partage.core.files

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

/** One value that no longer reads never takes the rest of a saved document with it. */
class TolerantJsonTest {
    enum class Color { RED, BLUE }

    @Serializable data class Inner(val limit: Int = 5, val color: Color = Color.RED)

    @Serializable data class Item(val id: String, val color: Color = Color.RED)

    @Serializable data class Doc(val name: String = "", val inner: Inner = Inner(), val items: List<Item> = emptyList(), val on: Boolean = false)

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun onlyTheUnreadableValuesTakeTheirDefault() {
        val lost = ArrayList<String>()
        val raw = """{"name":"moi","inner":{"limit":9,"color":"GREEN"},"items":[{"id":"a","color":"BLUE"},{"id":"b","color":"GREEN"},{"color":"BLUE"}],"on":true,"later":1}"""
        val d = json.decodeKeepingTheRest(Doc.serializer(), raw) { lost += it }
        assertEquals(Doc("moi", Inner(9), listOf(Item("a", Color.BLUE), Item("b")), true), d)
        assertEquals(listOf("inner.color", "items[1].color", "items[2]"), lost)
    }

    @Test fun aHealthyDocumentLosesNothingAndACutOneIsToldApart() {
        val lost = ArrayList<String>()
        assertEquals(Doc("x"), json.decodeKeepingTheRest(Doc.serializer(), """{"name":"x"}""") { lost += it })
        assertEquals(emptyList<String>(), lost)
        assertNull(json.decodeKeepingTheRest(Doc.serializer(), """{"name":"x","inn"""))
    }

    @Test fun theFileOfAStoreIsCopiedBeforeAnythingIsLost() {
        val dir = Files.createTempDirectory("abime").toFile()
        val f = java.io.File(dir, "liste.json").apply { writeText("""[{"id":"a"},{"id":7,"color":[]}]""") }
        // 7 reads as text only for a lenient reader; here the second entry has an unreadable colour
        val read = json.decodeStored(ListSerializer(Item.serializer()), f.readText(), f)
        assertEquals("a", read!!.first().id)
        json.decodeStored(ListSerializer(Item.serializer()), f.readText(), f) // the next start: not one more copy
        assertEquals(1, dir.listFiles()!!.count { it.name.startsWith("liste.json.illisible-") && it.readText() == f.readText() })
        dir.deleteRecursively()
    }
}
