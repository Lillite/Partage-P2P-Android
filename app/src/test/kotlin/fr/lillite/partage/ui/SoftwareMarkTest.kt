package fr.lillite.partage.ui

import fr.lillite.partage.ui.SoftwareMark.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** ED-99: the mark of each eMule software and mod, and the lists of clients that show it. */
class SoftwareMarkTest {
    @Test fun eachSoftwareAndModHasItsLetters() {
        assertEquals(SoftwareMark("e", Kind.EMULE), SoftwareMark.of("eMule v0.50a"))
        assertEquals(SoftwareMark("a", Kind.OTHER), SoftwareMark.of("aMule 2.3.3"))
        assertEquals(SoftwareMark("e+", Kind.OTHER), SoftwareMark.of("eMule Plus 1.2.5"))
        assertEquals(SoftwareMark("SA", Kind.MOD), SoftwareMark.of("eMule v0.50a [ScarAngel v3.0]"))
        assertEquals(SoftwareMark("X", Kind.MOD), SoftwareMark.of("eMule v0.50a [Xtreme 8.1]"))
        assertEquals(SoftwareMark("?", Kind.OTHER), SoftwareMark.of("client 77 1.0.0"))
        // a mod that says only digits is no name: the software is shown
        assertEquals(SoftwareMark("e", Kind.EMULE), SoftwareMark.of("eMule v0.50a [1.0]"))
        assertNull(SoftwareMark.of(null))
        assertNull(SoftwareMark.of(" "))
    }

    private fun source(name: String) = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()

    @Test fun theListsShowItAndNeverTwoLinesWithOneKey() {
        val sharing = source("EmuleUploadRows")
        assertTrue("ClientLine(" in sharing && "SoftwareBadge(" in source("EmuleDownloads"))
        assertTrue("uploadRows(up.uploads, friends," in source("EmuleSharingTabs") && "waitingRows(up.queue, friends," in source("EmuleSharingTabs"))
        // many clients keep the default nickname: a key made from it stops the app on the second one
        assertFalse(""""u" + it.client""" in sharing || """"q" + it.client""" in sharing)
        assertTrue(""""u" + it.user""" in sharing && """"q" + it.user""" in sharing)
    }
}
