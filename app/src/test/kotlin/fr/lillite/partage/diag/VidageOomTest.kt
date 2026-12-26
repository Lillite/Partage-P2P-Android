package fr.lillite.partage.diag

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** #326: the heap is dumped on an out-of-memory crash, only when the robot asks, never on a phone. */
class VidageOomTest {
    private val oom = OutOfMemoryError("Failed to allocate a 56 byte allocation")

    @Test fun dumpedOnOutOfMemoryWhenTheRobotAsks() {
        assertTrue(OomDump.shouldDump(oom, debuggable = true, asked = true))
    }

    @Test fun outOfMemoryWrappedInAnotherExceptionStillCounts() {
        val wrapped = IllegalStateException("coroutine", RuntimeException(oom))
        assertTrue(OomDump.isOutOfMemory(wrapped))
        assertTrue(OomDump.shouldDump(wrapped, debuggable = true, asked = true))
    }

    @Test fun neverWithoutTheRobotsMarker() {
        assertFalse(OomDump.shouldDump(oom, debuggable = true, asked = false))
    }

    @Test fun neverInANonDebuggableBuild() {
        assertFalse(OomDump.shouldDump(oom, debuggable = false, asked = true))
    }

    @Test fun otherCrashesAreNotDumped() {
        assertFalse(OomDump.shouldDump(IllegalStateException("boom"), debuggable = true, asked = true))
    }

    @Test fun aCycleOfCausesEnds() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertFalse(OomDump.isOutOfMemory(a))
    }

    @Test fun theCrashHandlerDumpsBeforeWritingTheReport() {
        val src = File("src/main/kotlin/fr/lillite/partage/CrashReports.kt").readText()
        val handler = src.substringAfter("setDefaultUncaughtExceptionHandler")
        assertTrue(handler.indexOf("OomDump.dumpIfAsked") in 0 until handler.indexOf("stackTraceToString"))
    }

    @Test fun theTestScriptSetsTheMarkerAndReadsTheDump() {
        val script = File("../.github/scripts/tests-emulateur.sh").readText()
        assertTrue(script.contains(OomDump.MARKER))
        assertTrue(script.contains(OomDump.FILE))
    }
}
