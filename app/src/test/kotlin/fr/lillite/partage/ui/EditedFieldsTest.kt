package fr.lillite.partage.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** The page that edits a .torrent: its fields, the screen turned or another file opened. */
class EditedFieldsTest {
    private val first = torrent("http://192.0.2.1/a", "premier", 1)
    private val second = torrent("http://192.0.2.2/b", "second", 0)
    private val ofSecond = listOf("http://192.0.2.2/b", "second", "second", false, "second")

    private fun torrent(tracker: String, text: String, private: Int): ByteArray {
        fun s(t: String) = "${t.length}:$t"
        return (
            "d" + s("announce") + s(tracker) + s("comment") + s(text) + s("created by") + s(text) + s("info") +
                "d" + s("length") + "i1e" + s("name") + s(text) + s("piece length") + "i16384e" + s("pieces") + s("a".repeat(20)) +
                s("private") + "i${private}e" + s("source") + s(text) + "ee"
            ).toByteArray()
    }

    private class NoUi : AbstractApplier<Unit>(Unit) {
        override fun onClear() = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun remove(index: Int, count: Int) = Unit
    }

    /** The page as it is made again with the [saved] state; no file is open yet. */
    private class Page(private val scope: CoroutineScope, saved: Map<String, List<Any?>>?) {
        private val clock = BroadcastFrameClock()
        private val recomposer = Recomposer(scope.coroutineContext)
        private val running = scope.launch(clock, CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
        private val registry = SaveableStateRegistry(saved) { true }
        private var file by mutableStateOf<ByteArray?>(null)
        private var edited: EditedFields? = null
        private val composition = Composition(NoUi(), recomposer).apply {
            setContent {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    edited = file?.let { f -> rememberParsed(f)?.let { rememberEditedFields(f, it.getOrThrow().first) } }
                }
            }
        }

        private suspend fun frames() = repeat(20) {
            Snapshot.sendApplyNotifications()
            clock.sendFrame(0)
            delay(5)
        }

        suspend fun open(f: ByteArray): EditedFields {
            file = f
            frames()
            return withTimeout(10_000) {
                while (edited == null) frames()
                edited!!
            }
        }

        /** The screen turns: this page goes, another one is made from its saved state. */
        fun turned(): Page = Page(scope, registry.performSave()).also { close() }

        fun close() {
            composition.dispose()
            recomposer.cancel()
            running.cancel()
        }
    }

    private fun EditedFields.all() = listOf(trackers.value, comment.value, creator.value, private.value, source.value)

    @Test fun anotherTorrentOpenedAfterTheScreenTurnedHasItsOwnFields() = runBlocking {
        val page = Page(this, null).apply { open(first) }.turned()
        assertEquals(ofSecond, page.open(second).all())
        page.close()
    }

    @Test fun anotherTorrentOpenedRightAwayHasItsOwnFields() = runBlocking {
        val page = Page(this, null).apply { open(first) }
        assertEquals(ofSecond, page.open(second).all())
        page.close()
    }

    @Test fun whatIsTypedStaysWithItsTorrentWhenTheScreenTurns() = runBlocking {
        val page = Page(this, null)
        page.open(first).comment.value = "tapé"
        val turned = page.turned()
        assertEquals("tapé", turned.open(first).comment.value)
        turned.close()
    }
}
