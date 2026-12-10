package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * DG-2 et DG-3 : un tombstone protobuf (champs d'AOSP debuggerd/proto/tombstone.proto) devient un
 * texte lisible, et la signature porte sur le fil en faute. Tombstone entièrement synthétique.
 */
class TombstoneTextTest {
    // ---- A tiny protobuf writer, enough for the fields used ----
    private class W {
        val out = ByteArrayOutputStream()
        private fun varint(v: Long) { var x = v; while (x and 0x7FL.inv() != 0L) { out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun int(f: Int, v: Long) = apply { varint((f shl 3).toLong()); varint(v) }
        fun bytes(f: Int, b: ByteArray) = apply { varint(((f shl 3) or 2).toLong()); varint(b.size.toLong()); out.write(b) }
        fun str(f: Int, s: String) = bytes(f, s.toByteArray())
        fun msg(f: Int, m: W) = bytes(f, m.out.toByteArray())
        fun done(): ByteArray = out.toByteArray()
    }

    private fun frame(pc: Long, fn: String, off: Long, file: String, id: String = "") =
        W().int(1, pc).int(2, pc + 0x7000_0000L).str(4, fn).int(5, off).str(6, file).apply { if (id.isNotEmpty()) str(8, id) }

    private fun thread(id: Int, name: String, vararg frames: W) = W().int(1, id.toLong()).str(2, name).apply { frames.forEach { msg(4, it) } }

    private fun tombstone(crashFn: String = "Java_org_libtorrent4j_swig_libtorrent_1jni_bdecode_1node_1dict_1size"): ByteArray {
        val lib = "/data/app/~~x==/fr.lillite.partage-y==/base.apk!libtorrent4j.so"
        val crashing = thread(
            4242, "SessionManager-alertsLoop",
            frame(0x1234, crashFn, 20, lib, "0123456789abcdef0123456789abcdef01234567"),
            frame(0x2000, "art_quick_generic_jni_trampoline", 148, "/apex/com.android.art/lib64/libart.so"),
            frame(0x3000, "fr.lillite.partage.bittorrent.TorrentEngine.onPingAnswer", 0, "[anon_shmem:dalvik-jit-code-cache]"),
        )
        val other = thread(4300, "DefaultDispatcher-worker-7", frame(0x10, "syscall", 28, "/apex/com.android.runtime/lib64/bionic/libc.so"))
        val signal = W().int(1, 11).str(2, "SIGSEGV").int(3, 1).str(4, "SEGV_MAPERR").int(8, 1).int(9, 0)
        val log = W().str(1, "12-10 09:35:04.000").int(2, 4000).int(3, 4242).int(4, 6).str(5, "libc").str(6, "Fatal signal 11 (SIGSEGV)")
        return W().int(1, 3).str(2, "test/fingerprint").int(5, 4000).int(6, 4242).int(7, 10677)
            .str(9, "fr.lillite.partage").msg(10, signal)
            .msg(15, W().str(1, "null pointer dereference"))
            .msg(16, W().int(1, 4300).msg(2, other))
            .msg(16, W().int(1, 4242).msg(2, crashing))
            .msg(17, W().str(7, lib).str(8, "0123456789abcdef0123456789abcdef01234567"))
            .msg(18, W().str(1, "main").msg(2, log))
            .done()
    }

    @Test fun nativeTombstoneBecomesReadable() {
        val d = TombstoneText.decode(tombstone())!!
        val t = d.text
        assertTrue(t, t.contains("Signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), adresse fautive 0x0"))
        assertTrue(t, t.contains("Cause : null pointer dereference"))
        assertTrue(t, t.contains("Fil en faute « SessionManager-alertsLoop » (tid 4242)"))
        assertTrue(t, t.contains("#00 pc 0000000000001234  /data/app/~~x==/fr.lillite.partage-y==/base.apk!libtorrent4j.so (Java_org_libtorrent4j_swig_libtorrent_1jni_bdecode_1node_1dict_1size+20) (BuildId: 0123456789abcdef0123456789abcdef01234567)"))
        assertTrue(t, t.contains("fr.lillite.partage.bittorrent.TorrentEngine.onPingAnswer"))
        assertTrue(t, t.contains("Autres fils (1)"))
        assertTrue(t, t.contains("« DefaultDispatcher-worker-7 »"))
        assertTrue(t, t.contains("Bibliothèques de l'appli"))
        assertTrue(t, t.contains("Fatal signal 11 (SIGSEGV)"))
        // The crash text holds the faulting thread only.
        assertFalse(d.crashText.contains("DefaultDispatcher-worker-7"))
    }

    @Test fun nativeSignatureIsRealAndNamesTheFunction() {
        val d = TombstoneText.decode(tombstone())!!
        val sig = CrashSignature.of(d.crashText)
        assertNotEquals("e3b0c44298fc", sig) // sha256 of nothing: every native crash in one ticket before DG-3
        assertEquals(sig, CrashSignature.of(TombstoneText.decode(tombstone())!!.crashText))
        assertNotEquals(sig, CrashSignature.of(TombstoneText.decode(tombstone("Java_org_libtorrent4j_swig_libtorrent_1jni_torrent_1handle_1status"))!!.crashText))
        assertEquals("Plantage natif · TorrentEngine.onPingAnswer", CrashSignature.title(d.crashText))
    }

    /** A tombstone cut by the read limit still gives its signal and threads (they come first). */
    @Test fun truncatedTombstoneStillDecodes() {
        val full = tombstone()
        val cut = full.copyOf(full.size - 10) // inside the log buffer, the last field
        val d = TombstoneText.decode(cut)!!
        assertTrue(d.text, d.text.contains("Fil en faute « SessionManager-alertsLoop »"))
        assertEquals(CrashSignature.of(TombstoneText.decode(full)!!.crashText), CrashSignature.of(d.crashText))
    }

    /** The same crash run from the JIT cache or from compiled code signs the same. */
    @Test fun managedFrameFileDoesNotChangeTheSignature() {
        val a = TombstoneText.decode(tombstone())!!.crashText
        val b = a.replace("[anon_shmem:dalvik-jit-code-cache]", "/data/app/~~z==/fr.lillite.partage-w==/oat/arm64/base.odex")
        assertEquals(CrashSignature.of(a), CrashSignature.of(b))
    }

    /** Only code is listed as the app's libraries, never a mapped download. */
    @Test fun onlyCodeMappingsAreListed() {
        assertTrue(TombstoneText.isAppCode("/data/app/~~x==/fr.lillite.partage-y==/base.apk!libtorrent4j.so"))
        assertTrue(TombstoneText.isAppCode("/data/app/~~x==/fr.lillite.partage-y==/oat/arm64/base.odex"))
        assertFalse(TombstoneText.isAppCode("/storage/emulated/0/Android/data/fr.lillite.partage/files/Download/Vol.2 Film.mkv"))
        assertFalse(TombstoneText.isAppCode("/data/user/0/fr.lillite.partage/files/ed2k/known.met"))
    }

    @Test fun notATombstone() {
        assertNull(TombstoneText.decode("pas un tombstone du tout".toByteArray()))
        assertNull(TombstoneText.decode(ByteArray(0)))
    }

    @Test fun neverTheEmptySignature() {
        assertNotEquals("e3b0c44298fc", CrashSignature.of("rien de reconnaissable ici"))
        assertNotEquals("e3b0c44298fc", CrashSignature.of(""))
        assertEquals("Plantage natif · bdecode_node_dict_size",
            CrashSignature.title("    #00 pc 0000000000001234  /x/base.apk!libtorrent4j.so (Java_org_libtorrent4j_swig_libtorrent_1jni_bdecode_1node_1dict_1size+20)"))
    }
}
