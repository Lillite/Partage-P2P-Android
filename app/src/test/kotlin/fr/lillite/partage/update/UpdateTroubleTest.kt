package fr.lillite.partage.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** What Android and the network say in English for developers becomes a reason the user can act on. */
class UpdateTroubleTest {
    @Test fun eachFailureHasItsReason() {
        mapOf(
            FileNotFoundException("/data/user/0/app/cache/mise-a-jour/a.apk: open failed: ENOENT (No such file or directory)") to UpdateTrouble.CLEARED,
            IOException("write failed: ENOSPC (No space left on device)") to UpdateTrouble.NO_ROOM,
            FileNotFoundException("a.apk: open failed: ENOSPC (No space left on device)") to UpdateTrouble.NO_ROOM,
            UnknownHostException("Unable to resolve host \"api.github.com\"") to UpdateTrouble.OFFLINE,
            SocketTimeoutException("timeout") to UpdateTrouble.SLOW,
            java.io.InterruptedIOException("timeout") to UpdateTrouble.SLOW,
            SSLHandshakeException("Chain validation failed") to UpdateTrouble.SECURE,
            IOException("unexpected end of stream") to UpdateTrouble.CUT,
            RuntimeException(IOException("write failed", IOException("ENOSPC"))) to UpdateTrouble.NO_ROOM,
        ).forEach { (e, expected) -> assertEquals(e.toString(), expected, UpdateTrouble.of(e)) }
    }

    @Test fun theAppsOwnMessagesStay() {
        assertNull(UpdateTrouble.of(IllegalStateException("GitHub a répondu HTTP 403")))
        assertEquals("GitHub a répondu HTTP 403", updateWords(IllegalStateException("GitHub a répondu HTTP 403"), 0))
    }

    @Test fun theInstallersAnswersHaveTheirReason() {
        // the values of PackageInstaller.STATUS_*
        assertEquals(
            listOf(null, UpdateTrouble.BLOCKED, UpdateTrouble.CANCELLED, UpdateTrouble.INVALID, UpdateTrouble.CONFLICT, UpdateTrouble.NO_ROOM, UpdateTrouble.INCOMPATIBLE, UpdateTrouble.TOO_LONG),
            (1..8).map { UpdateTrouble.of(it) },
        )
    }
}
