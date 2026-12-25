package fr.lillite.partage.bittorrent.mutable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** LF-12: a shared folder becomes a new version only once its files stopped changing. */
class MutableFoldersTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aChangeIsSharedOnceStable() {
        var now = 10_000_000L
        val dir = tmp.newFolder("serie")
        val old = now - 10 * MutableFolders.STABLE_MS
        File(dir, "e01.mkv").apply { writeBytes(ByteArray(10)) }.setLastModified(old)
        File(dir, ".cache").apply { writeBytes(ByteArray(3)) }.setLastModified(old)
        val folders = MutableFolders(File(tmp.root, "mutable-dossiers.json")) { now }
        val first = MutableFolders.stateOf(dir, MutableFolders.walk(dir))
        assertEquals(listOf("e01.mkv"), MutableFolders.walk(dir).map { it.name }) // hidden files left out, as in the torrent
        folders.add(MutableFolder("aa", dir.path, "Série", published = first))
        assertEquals(FolderLook.Same, folders.look(folders.list.value.single()))
        assertTrue(folders.due().isEmpty())

        // a file being written: never shared half-way
        val e02 = File(dir, "e02.mkv").apply { writeBytes(ByteArray(5)) }
        e02.setLastModified(now - 1_000)
        assertEquals(FolderLook.Settling, folders.look(folders.list.value.single()))
        // looked at again a minute later, not at the usual pace
        now += 61_000
        assertEquals(1, folders.due().size)

        // finished: seen once more unchanged, then shared
        e02.writeBytes(ByteArray(20))
        e02.setLastModified(now - 2 * MutableFolders.STABLE_MS)
        assertEquals(FolderLook.Settling, folders.look(folders.list.value.single()))
        val changed = folders.look(folders.list.value.single())
        assertTrue(changed is FolderLook.Changed)
        folders.published("aa", (changed as FolderLook.Changed).state)
        assertEquals(FolderLook.Same, folders.look(folders.list.value.single()))

        // the app saw a change: looked at at the next pass
        assertTrue(folders.due().isEmpty())
        folders.poke(dir.path)
        assertEquals(1, folders.due().size)

        // emptied, then gone: said on the page
        dir.listFiles()!!.forEach { it.delete() }
        assertEquals(FolderLook.Unusable(MutableFolders.EMPTY), folders.look(folders.list.value.single()))
        dir.delete()
        assertEquals(FolderLook.Unusable(MutableFolders.GONE), folders.look(folders.list.value.single()))
        assertEquals(MutableFolders.GONE, MutableFolders(File(tmp.root, "mutable-dossiers.json")).list.value.single().problem)
        folders.remove("aa")
        assertTrue(folders.list.value.isEmpty())
    }
}
