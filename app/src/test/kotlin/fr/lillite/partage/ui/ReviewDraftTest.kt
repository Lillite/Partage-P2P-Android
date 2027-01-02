package fr.lillite.partage.ui

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** The review typed for a torrent is published for that one only. */
class ReviewDraftTest {
    private var saved: Map<String, List<Any?>>? = null

    /** The panel opened for the torrent [id] from the state left by the one before, as the list does, then closed. */
    private fun panel(id: String, use: (ReviewDraft) -> Unit) {
        val registry = SaveableStateRegistry(saved) { true }
        val composition = Composition(EditedFieldsTest.NoUi(), Recomposer(BroadcastFrameClock()))
        var draft: ReviewDraft? = null
        composition.setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { draft = rememberReviewDraft(id, null) }
        }
        use(draft!!)
        saved = registry.performSave()
        composition.dispose()
    }

    @Test fun aReviewBeingWrittenStaysWithItsTorrent() {
        panel("a") {
            it.stars.intValue = 1
            it.text.value = "avis du premier"
        }
        panel("b") { assertEquals(5 to "", it.stars.intValue to it.text.value) }
        panel("a") { assertEquals(1 to "avis du premier", it.stars.intValue to it.text.value) }
    }
}
