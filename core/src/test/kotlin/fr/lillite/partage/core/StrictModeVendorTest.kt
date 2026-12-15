package fr.lillite.partage.core

import fr.lillite.partage.core.StrictModeText.Tally
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Cahier DG-25 : les violations StrictMode venues du seul code du fabricant du téléphone. */
class StrictModeVendorTest {
    private val vendor = listOf(
        "android.os.StrictMode\$AndroidBlockGuardPolicy.onReadFromDisk", "libcore.io.BlockGuardOs.fstat",
        "java.io.FileOutputStream.<init>", "com.oplus.uifirst.Utils.writeProcNode", "android.os.Handler.dispatchMessage",
    )

    @Test fun aVendorOnlyStackNamesTheComponent() = assertEquals("com.oplus.uifirst.Utils", StrictModeText.vendorOrigin(vendor))

    @Test fun aStackWithTheAppStaysTheApps() {
        assertNull(StrictModeText.vendorOrigin(vendor + "fr.lillite.partage.MainViewModel.totalSpace"))
        assertNull(StrictModeText.vendorOrigin(listOf("org.dkf.jed2k.Session.run", "com.miui.Foo.bar")))
    }

    @Test fun aStackWithoutVendorIsLeftAlone() = assertNull(StrictModeText.vendorOrigin(listOf("android.app.ActivityThread.main")))

    @Test fun firstInFullThenOneLinePerPeriod() {
        var now = 0L
        val t = StrictModeText.VendorTally(periodMs = 600_000, clock = { now })
        assertEquals(Tally.First, t.record("c"))
        repeat(1141) { now += 100; assertEquals(Tally.Silent, t.record("c")) }
        now = 600_000
        assertEquals(Tally.Summary(1142, 10), t.record("c"))
        assertEquals(Tally.Silent, t.record("c"))
        assertEquals("autre composant", Tally.First, t.record("d"))
    }
}
