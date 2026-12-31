package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FriendsTogetherTest {
    /** One change was written over the other: a friend added while another was being updated disappeared. */
    @Test fun aFriendAddedDuringAnotherChangeStays() {
        val root = Files.createTempDirectory("amis").toFile()
        try {
            fun open() = Community(File(root, "data").apply { mkdirs() }, { emptyList() }, { null }, { 0 }, { 0 })
            val c = open()
            c.addFriend("un", "10.0.0.1", 4662)
            val other = Thread { c.addFriend("deux", "10.0.0.2", 4662) }
            c.editFriend("10.0.0.1:4662") {
                other.start()
                // long enough to be written if nothing holds it back
                other.join(300)
                it.copy(alias = "premier")
            }
            other.join()
            assertEquals(listOf("premier", "deux"), c.friends.value.map { it.shown })
            assertEquals(listOf("premier", "deux"), open().friends.value.map { it.shown })
        } finally { root.deleteTree() }
    }
}
