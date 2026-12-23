package fr.lillite.partage.webui

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.IOException
import java.net.Socket

/**
 * LE-4: the first byte of a connection read without taking it (poll then recv with MSG_PEEK), so that
 * TLS is layered on the socket itself: Conscrypt on Android 9 layers it on the socket's own file
 * descriptor and cannot use a socket that gives a byte back. -1 at the end or after [timeoutMs].
 */
internal fun peekFirstByte(s: Socket, timeoutMs: Int): Int = try {
    ParcelFileDescriptor.fromSocket(s).use { pfd ->
        val fd = pfd.fileDescriptor
        val poll = StructPollfd().apply {
            this.fd = fd
            events = OsConstants.POLLIN.toShort()
        }
        if (Os.poll(arrayOf(poll), timeoutMs) <= 0) {
            -1
        } else {
            val b = ByteArray(1)
            if (Os.recvfrom(fd, b, 0, 1, OsConstants.MSG_PEEK, null) <= 0) -1 else b[0].toInt() and BYTE
        }
    }
} catch (e: ErrnoException) {
    throw IOException("lecture du premier octet impossible", e)
}

private const val BYTE = 0xff
