package fr.lillite.partage.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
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
            IOException("No special requests, but no room on allowed volumes") to UpdateTrouble.NO_ROOM,
            SSLException("Read error: I/O error during system call, Connection reset by peer") to UpdateTrouble.CUT,
            SSLHandshakeException("Chain validation failed") to UpdateTrouble.SECURE,
            IOException("unexpected end of stream") to UpdateTrouble.CUT,
            RuntimeException(IOException("write failed", IOException("ENOSPC"))) to UpdateTrouble.NO_ROOM,
        ).forEach { (e, expected) -> assertEquals(e.toString(), expected, UpdateTrouble.of(e)) }
    }

    @Test fun theAppsOwnMessagesStay() {
        assertNull(UpdateTrouble.of(IllegalStateException("GitHub a répondu HTTP 403")))
        assertEquals("GitHub a répondu HTTP 403", updateWords(IllegalStateException("GitHub a répondu HTTP 403"), 0))
    }

    /** One status stands for several reasons: the code of the message says which. */
    @Test fun theInstallersCodeIsReadFirst() {
        fun of(status: Int, raw: String) = UpdateTrouble.of(status, raw)
        assertEquals(UpdateTrouble.CHECKED, of(3, "INSTALL_FAILED_VERIFICATION_FAILURE: refused"))
        assertEquals(UpdateTrouble.CANCELLED, of(3, "INSTALL_FAILED_ABORTED: User rejected permissions"))
        assertEquals(UpdateTrouble.OLDER, of(4, "INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected"))
        assertEquals(UpdateTrouble.BLOCKED, of(7, "INSTALL_FAILED_USER_RESTRICTED: Install canceled by user"))
        assertEquals(UpdateTrouble.INVALID, of(4, "INSTALL_PARSE_FAILED_NOT_APK: bad"))
        assertNull(of(1, "INSTALL_FAILED_INTERNAL_ERROR: x"))
    }

    /** Nothing is transferred any more while it is installed: the reason given is not a cut transfer. */
    @Test fun anInstallationIsNeverACutTransfer() {
        assertEquals("refus inconnu", updateWords(IOException("refus inconnu"), 0, installing = true))
    }

    @Test fun theInstallersAnswersHaveTheirReason() {
        // the values of PackageInstaller.STATUS_*
        assertEquals(
            listOf(null, UpdateTrouble.BLOCKED, UpdateTrouble.CANCELLED, UpdateTrouble.INVALID, UpdateTrouble.CONFLICT, UpdateTrouble.NO_ROOM, UpdateTrouble.INCOMPATIBLE, UpdateTrouble.TOO_LONG),
            (1..8).map { UpdateTrouble.of(it) },
        )
    }
}
