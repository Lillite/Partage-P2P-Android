package fr.lillite.partage.webui

import android.os.Build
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
    val pfd = ParcelFileDescriptor.fromSocket(s)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        // a copy of the socket's descriptor since Android 10: closed here
        pfd.use { peekOn(s, it.fileDescriptor, timeoutMs) }
    } else {
        // Up to Android 9 it wraps the socket's OWN descriptor: closing it (or letting the collector
        // finalize it) would close the connection before TLS. It is kept as long as the socket lives;
        // once the socket is closed its descriptor is -1 and the late finalize closes nothing.
        synchronized(kept) { kept[s] = pfd }
        peekOn(s, pfd.fileDescriptor, timeoutMs)
    }
} catch (e: ErrnoException) {
    throw IOException("lecture du premier octet impossible", e)
}

private val kept = java.util.WeakHashMap<Socket, ParcelFileDescriptor>()

private fun peekOn(s: Socket, fd: java.io.FileDescriptor, timeoutMs: Int): Int {
    val poll = StructPollfd().apply {
        this.fd = fd
        events = OsConstants.POLLIN.toShort()
    }
    if (!readable(s, poll, timeoutMs)) return -1
    val b = ByteArray(1)
    return if (Os.recvfrom(fd, b, 0, 1, OsConstants.MSG_PEEK, null) <= 0) -1 else b[0].toInt() and BYTE
}

/**
 * Waits in short slices, so that a server being closed (the original socket closed) is seen within a
 * slice rather than after the whole delay; an interrupted wait (EINTR) just goes on.
 */
private fun readable(s: Socket, poll: StructPollfd, timeoutMs: Int): Boolean {
    val end = System.currentTimeMillis() + timeoutMs
    while (!s.isClosed) {
        val left = end - System.currentTimeMillis()
        if (left <= 0) return false
        val ready = try {
            Os.poll(arrayOf(poll), minOf(left, SLICE_MS).toInt())
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EINTR) throw e
            0
        }
        if (ready > 0) return true
    }
    return false
}

private const val BYTE = 0xff
private const val SLICE_MS = 500L
