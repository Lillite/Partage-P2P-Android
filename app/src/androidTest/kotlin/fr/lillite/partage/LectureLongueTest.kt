package fr.lillite.partage

import android.content.Intent
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.media.DefaultPlayer
import fr.lillite.partage.player.PlayItems
import fr.lillite.partage.player.PlayRequests
import fr.lillite.partage.player.PlaybackService
import fr.lillite.partage.player.PlayerActivity
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/**
 * LG-1: a video really watched, not opened then paused: it plays by itself for 40 s, long enough for
 * the buffer to fill, the controls to hide, the notification to show and the position to be saved.
 * The film has the weight of a real one (about 40 Mbit/s): the frames of the small test film,
 * repeated and padded with H.264 filler data, which the decoders skip.
 */
@RunWith(AndroidJUnit4::class)
class LectureLongueTest {
    @get:Rule
    val permissions = AutorisationsAccordees()

    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instr.targetContext.applicationContext as PartageApp
    private lateinit var avant: UserSettings
    private val dir by lazy { File(app.filesDir, "telechargements/lecture-longue").apply { mkdirs() } }

    @Before
    fun prepare() {
        avant = app.prefs.settings.value
        app.prefs.update { it.copy(player = it.player.copy(defaultPlayer = DefaultPlayer.BUILT_IN)) }
    }

    @After
    fun remettre() {
        instr.runOnMainSync { PlaybackService.current?.stop() }
        app.prefs.update { avant }
        dir.deleteTree()
    }

    private fun <T> main(read: () -> T): T {
        var v: T? = null
        instr.runOnMainSync { v = read() }
        @Suppress("UNCHECKED_CAST")
        return v as T
    }

    private fun asset(name: String): File = File(dir, name).also { f ->
        instr.context.assets.open("lecteur/$name").use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    /** The video of essai.mkv repeated for [seconds], each frame padded to [frameBytes]. */
    private fun filmLourd(seconds: Int, frameBytes: Int): File {
        val source = asset("essai.mkv")
        val out = File(dir, "lourd.mp4")
        val x = MediaExtractor().apply { setDataSource(source.path) }
        val track = (0 until x.trackCount).first { x.getTrackFormat(it).getString("mime") == "video/avc" }
        x.selectTrack(track)
        val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val t = m.addTrack(x.getTrackFormat(track))
        m.start()
        val buf = ByteBuffer.allocateDirect(frameBytes + (1 shl 20))
        var base = 0L
        while (base < seconds * 1_000_000L) {
            x.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            var last = 0L
            while (true) {
                buf.clear()
                val n = x.readSampleData(buf, 0)
                if (n < 0) break
                last = x.sampleTime
                var size = n
                if (n + 6 < frameBytes) {
                    // filler data: NAL type 12, bytes 0xFF, then the stop bit
                    buf.position(n)
                    buf.limit(buf.capacity())
                    buf.put(byteArrayOf(0, 0, 0, 1, 12))
                    buf.put(ByteArray(frameBytes - n - 6) { -1 })
                    buf.put(0x80.toByte())
                    size = frameBytes
                }
                val key = x.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                m.writeSampleData(t, buf, MediaCodec.BufferInfo().apply { set(0, size, base + last, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) })
                x.advance()
            }
            base += last + FRAME_US
        }
        m.stop()
        m.release()
        x.release()
        source.delete()
        return out
    }

    /** Plays [film] for [seconds] without a touch, and checks it is still going at every second. */
    private fun regarder(film: File, seconds: Int, repeat: Boolean = false) {
        val items = PlayItems.ofFile(film, nearby = false).take(1)
        val intent = Intent(app, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_TICKET, PlayRequests.put(PlayRequests.Request(items, 0)))
        val avantLecture = Journal.actions().size
        ActivityScenario.launch<PlayerActivity>(intent).use {
            val limit = SystemClock.elapsedRealtime() + 30_000
            while (!main { PlaybackService.current?.isPlaying == true } && SystemClock.elapsedRealtime() < limit) Thread.sleep(200)
            val p = main { PlaybackService.current?.takeIf { it.isPlaying } } ?: throw AssertionError("la lecture n'a pas commencé en 30 s")
            if (repeat) main { p.repeatMode = Player.REPEAT_MODE_ONE }
            val rt = Runtime.getRuntime()
            var peak = 0L
            var slowest = 0L
            for (s in 1..seconds) {
                Thread.sleep(1_000)
                val asked = SystemClock.elapsedRealtime()
                val state = main { Triple(p.playbackState, p.currentPosition, p.playerError) }
                val waited = SystemClock.elapsedRealtime() - asked
                slowest = maxOf(slowest, waited)
                val used = (rt.totalMemory() - rt.freeMemory()) / MIB
                peak = maxOf(peak, used)
                Log.i(TAG, "${film.name} ${s}s : état ${state.first}, position ${state.second} ms, en avance ${main { p.totalBufferedDuration }} ms, tas $used/${rt.maxMemory() / MIB} Mo, fil principal $waited ms")
                assertNull("erreur de lecture à $s s", state.third)
            }
            val at = main { p.currentPosition }
            val images = main { p.videoDecoderCounters?.apply { ensureUpdated() }?.renderedOutputBufferCount ?: 0 }
            Log.i(TAG, "${film.name} : $images images, pic du tas $peak Mo sur ${rt.maxMemory() / MIB}, fil principal au pire $slowest ms")
            assertTrue("la lecture n'avance plus : $at ms après $seconds s", repeat || at > seconds * 500L)
            assertTrue("images affichées : $images", images > seconds * 5)
            assertTrue("fil principal figé $slowest ms", slowest < 3_000)
            // a crash report lists the last actions: the player is there, the name of the file never
            val gestes = Journal.actions().drop(avantLecture)
            assertTrue("lecteur absent des dernières actions", gestes.any { "lecteur ouvert" in it })
            assertTrue("nom du fichier dans les dernières actions", gestes.none { film.name in it })
        }
    }

    @Test
    fun unFilmLourdSeLitQuaranteSecondes() = regarder(filmLourd(60, 200_000), 40)

    /**
     * The app already holds most of its heap (feeds, lists, downloads): [LEFT_MIB] MiB are left, less
     * than the video the player would like to keep ahead. It must play with less, never end the app.
     */
    @Test
    fun unFilmLourdSeLitQuandLaMemoireEstDejaPrise() {
        val film = filmLourd(60, 200_000)
        val rt = Runtime.getRuntime()
        val held = ArrayList<ByteArray>()
        fun left(): Long {
            @Suppress("ExplicitGarbageCollectionCall") // what is left only counts once the garbage is gone
            rt.gc()
            return (rt.maxMemory() - rt.totalMemory() + rt.freeMemory()) / MIB
        }
        while (left() > LEFT_MIB) held += ByteArray(2 * MIB)
        Log.i(TAG, "mémoire prise avant la lecture : ${held.size * 2} Mo, reste ${left()} Mo sur ${rt.maxMemory() / MIB}")
        regarder(film, 40)
        assertTrue("mémoire toujours prise", held.isNotEmpty() && held.all { it.size == 2 * MIB })
    }

    @Test
    fun desSousTitresAssSeLisentQuaranteSecondes() {
        app.prefs.update { it.copy(player = it.player.copy(subtitlesOn = true)) }
        regarder(asset("essai-decodeurs.mkv"), 40, repeat = true)
    }

    private companion object {
        const val TAG = "PartageEssai"
        const val MIB = 1024 * 1024
        const val LEFT_MIB = 40L
        const val FRAME_US = 41_667L
    }
}
