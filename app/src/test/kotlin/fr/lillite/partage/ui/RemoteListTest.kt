package fr.lillite.partage.ui

import fr.lillite.partage.search.seedbox.remote.RemoteState
import fr.lillite.partage.search.seedbox.remote.RemoteTorrent
import org.junit.Assert.assertEquals
import org.junit.Test

/** LE-38: the filter and the sort of the remote torrent list. */
class RemoteListTest {
    private val list = listOf(
        RemoteTorrent("a", "Film", 10, 0.5, 100, 0, RemoteState.DOWNLOADING, addedOn = 3),
        RemoteTorrent("b", "album", 10, 1.0, 0, 50, RemoteState.SEEDING, addedOn = 1),
        RemoteTorrent("c", "Concert", 10, 0.1, 0, 0, RemoteState.STOPPED, addedOn = 2),
    )

    private fun ids(f: RemoteFilter, s: RemoteSort, t: String = "") = shownTorrents(list, f, s, t).map { it.hash }

    @Test fun filters() {
        assertEquals(listOf("a", "c", "b"), ids(RemoteFilter.ALL, RemoteSort.ADDED))
        assertEquals(listOf("a", "b"), ids(RemoteFilter.ACTIVE, RemoteSort.ADDED))
        assertEquals(listOf("b"), ids(RemoteFilter.DONE, RemoteSort.ADDED))
        assertEquals(listOf("c"), ids(RemoteFilter.STOPPED, RemoteSort.ADDED))
        assertEquals(listOf("c"), ids(RemoteFilter.ALL, RemoteSort.ADDED, " conc "))
    }

    @Test fun sorts() {
        assertEquals(listOf("b", "c", "a"), ids(RemoteFilter.ALL, RemoteSort.NAME))
        assertEquals(listOf("b", "a", "c"), ids(RemoteFilter.ALL, RemoteSort.PROGRESS))
        assertEquals(listOf("a", "b", "c"), ids(RemoteFilter.ALL, RemoteSort.SPEED))
    }
}
