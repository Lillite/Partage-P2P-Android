package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CollectionTest {
    private val md4 = "0123456789abcdef0123456789abcdef"

    @Test fun readsEmuleBinaryCollection() {
        val name = "Vacances 2024".toByteArray()
        val file = "Plage.jpg".toByteArray()
        val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(2).putInt(1)
        b.put(0x02).putShort(1).put(0x01).putShort(name.size.toShort()).put(name) // FT_FILENAME, named form
        b.putInt(1) // one file
        b.putInt(3)
        b.put((0x80 or 0x01).toByte()).put(0x28).put(ByteArray(16) { md4.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
        b.put((0x80 or 0x0B).toByte()).put(0x02).putLong(5_000_000_000L)
        b.put((0x80 or (0x10 + file.size)).toByte()).put(0x01).put(file)
        val c = Ed2kCollection.parse(b.array().copyOf(b.position()))
        assertEquals("Vacances 2024", c.name)
        assertEquals(listOf(CollectionFile("Plage.jpg", 5_000_000_000L, md4)), c.files)
    }

    @Test fun readsAndWritesTextCollection() {
        val c = Ed2kCollection("x", "", listOf(CollectionFile("Été.mkv", 1234, md4)))
        val back = Ed2kCollection.parse(c.toText().toByteArray(), "Ma collection")
        assertEquals("Ma collection", back.name)
        assertEquals(c.files, back.files)
    }
}
