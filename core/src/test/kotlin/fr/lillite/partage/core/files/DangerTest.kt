package fr.lillite.partage.core.files

import org.junit.Assert.assertEquals
import org.junit.Test

class DangerTest {
    @Test fun levels() {
        assertEquals(Danger.Level.NONE, Danger.check("Film 2020.mkv").level)
        assertEquals(Danger.Level.NONE, Danger.check("sans extension").level)
        assertEquals(Danger.Level.CAUTION, Danger.check("Partage.apk").level)
        assertEquals(Danger.Level.CAUTION, Danger.check("setup.exe").level)
        assertEquals(Danger.Level.DANGER, Danger.check("Film 2020.avi.exe").level)
        assertEquals(Danger.Level.DANGER, Danger.check("photo.JPG.scr").level)
        assertEquals(Danger.Level.DANGER, Danger.check("facture          .exe").level)
        assertEquals(Danger.Level.DANGER, Danger.check("photo‮gpj.exe").level)
    }
}
