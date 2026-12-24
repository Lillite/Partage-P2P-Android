package fr.lillite.partage

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.decoder.av1.Dav1dLibrary
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.media.Decoding
import fr.lillite.partage.core.media.DefaultPlayer
import fr.lillite.partage.player.AssSupport
import fr.lillite.partage.player.PlayItems
import fr.lillite.partage.player.PlayRequests
import fr.lillite.partage.player.PlaybackService
import fr.lillite.partage.player.PlayerActivity
import fr.lillite.partage.player.PlayerFactory
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * LG-17, LG-18 (lot 6c): essai-decodeurs.mkv (lecteur-essai.sh) holds AV1 video, AC-3 audio and an
 * ASS track with styles, positions, a rotation and karaoke. The emulator has no AC-3 decoder, so
 * FFmpeg must play it; with « software first » dav1d must decode the AV1; libass must draw the ASS
 * in its overlay. Screen captures (light, dark) show the ASS over the picture.
 */
@RunWith(AndroidJUnit4::class)
class DecodeursTest {
    private val compose = createEmptyComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(compose)

    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instr.targetContext.applicationContext as PartageApp
    private lateinit var film: File
    private lateinit var avant: UserSettings

    @Before
    fun prepare() {
        avant = app.prefs.settings.value
        val dir = File(app.filesDir, "telechargements/lecteur-decodeurs").apply { mkdirs() }
        instr.context.assets.open("lecteur/essai-decodeurs.mkv").use { i -> File(dir, "essai-decodeurs.mkv").outputStream().use { i.copyTo(it) } }
        film = File(dir, "essai-decodeurs.mkv")
    }

    @After
    fun remettre() {
        instr.runOnMainSync { PlaybackService.current?.stop() }
        app.prefs.update { avant }
    }

    private fun <T> main(read: () -> T): T {
        var v: T? = null
        instr.runOnMainSync { v = read() }
        @Suppress("UNCHECKED_CAST")
        return v as T
    }

    private fun lire(decoding: Decoding, theme: String, ready: Boolean = true): ActivityScenario<PlayerActivity> {
        app.prefs.update { it.copy(theme = theme, player = it.player.copy(defaultPlayer = DefaultPlayer.BUILT_IN, decoding = decoding, subtitlesOn = true)) }
        val items = PlayItems.ofFile(film, nearby = false)
        val intent = Intent(app, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_TICKET, PlayRequests.put(PlayRequests.Request(items, 0)))
        val before = main { PlaybackService.current }
        val s = ActivityScenario.launch<PlayerActivity>(intent)
        // the player of this launch, never the one a test before left behind
        runCatching { compose.waitUntil(15_000) { main { PlaybackService.current?.let { it !== before && it.mediaItemCount > 0 } == true } } }
            .onFailure { throw AssertionError("aucun nouveau lecteur pour ce fichier", it) }
        if (!ready) return s
        runCatching { compose.waitUntil(30_000) { main { PlaybackService.current?.playbackState == Player.STATE_READY } } }
            .onFailure { throw AssertionError("lecteur pas prêt : erreur ${main { PlaybackService.current?.playerError?.message }}, décodeurs ${main { PlaybackService.current?.let(PlayerFactory::decoders) }}", it) }
        return s
    }

    private fun decodeurs(): List<String> {
        var d = emptyList<String>()
        runCatching {
            compose.waitUntil(15_000) {
                d = main { PlaybackService.current?.let(PlayerFactory::decoders).orEmpty() }
                d.size >= 2
            }
        }
        return d
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        Thread.sleep(1_500) // a few frames drawn by the GL overlay
        val image = instr.uiAutomation.takeScreenshot()
        assertTrue("capture vide : $nom", image != null && image.width > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun lesBibliothequesNativesSontLa() {
        // LG-18: built by the « decodeurs » CI job, packed in the APK, and loaded on this phone
        assertTrue("FFmpeg chargé", FfmpegLibrary.isAvailable())
        assertTrue("dav1d chargé", Dav1dLibrary.isAvailable())
        assertTrue("libass chargé", AssSupport.available)
        for (mime in listOf("audio/ac3", "audio/eac3", "audio/true-hd", "audio/vnd.dts", "audio/flac", "audio/alac", "audio/opus", "audio/vorbis", "audio/mpeg")) {
            assertTrue("FFmpeg lit $mime", FfmpegLibrary.supportsFormat(mime))
        }
    }

    @Test
    fun ac3ParFfmpegEtAssParLibass() {
        lire(Decoding.AUTO, "light").use {
            val d = decodeurs()
            // LG-18: hardware first, so the AC-3 the emulator cannot decode goes to FFmpeg
            assertTrue("AC-3 par FFmpeg : $d", d.any { it.startsWith("ffmpeg") && it.endsWith("-ac3") })
            // LG-17: the ASS track goes to libass, drawn by its overlay in the SubtitleView
            val text = main { PlaybackService.current!!.currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT && it.isSelected } }
            assertEquals("piste ASS choisie", 1, text)
            compose.waitUntil(10_000) { overlays(it) > 0 }
            assertEquals("une seule surimpression libass", 1, overlays(it))
            main { PlaybackService.current!!.play() }
            capturer("lecteur-ass-clair")
        }
    }

    @Test
    fun av1ParDav1dEnLogicielDAbord() {
        lire(Decoding.SOFTWARE_FIRST, "dark").use {
            val d = decodeurs()
            assertTrue("AV1 par dav1d : $d", d.contains("libdav1d"))
            assertTrue("AC-3 par FFmpeg : $d", d.any { it.startsWith("ffmpeg") })
            main { PlaybackService.current!!.play() }
            compose.waitUntil(10_000) { main { PlaybackService.current!!.currentPosition } > 1_000 }
            assertTrue("images décodées", main { PlaybackService.current!!.videoDecoderCounters?.renderedOutputBufferCount ?: 0 } > 0)
            capturer("lecteur-ass-sombre")
        }
    }

    @Test
    fun materielSeulementSansExtension() {
        // LG-18: « hardware only » keeps every extension out; AC-3 then has no decoder at all
        lire(Decoding.HARDWARE_ONLY, "light", ready = false).use {
            // with no decoder for a track the player may stay unready or fail: only what it chose counts
            runCatching { compose.waitUntil(15_000) { main { PlaybackService.current?.let { it.playbackState == Player.STATE_READY || it.playerError != null } == true } } }
            val d = main { PlaybackService.current?.let(PlayerFactory::decoders).orEmpty() }
            assertTrue("aucun décodeur logiciel : $d", d.none { it.startsWith("ffmpeg") || it == "libdav1d" })
            // and the AC-3 track is really there but has no decoder left: not supported, not chosen
            val audio = main { PlaybackService.current!!.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO } }
            assertEquals("une piste AC-3 vue", 1, audio.size)
            assertTrue("AC-3 sans décodeur en matériel seulement", main { !audio[0].isTrackSupported(0) && !audio[0].isSelected })
        }
    }

    private fun overlays(s: ActivityScenario<PlayerActivity>): Int {
        var n = 0
        s.onActivity { a ->
            fun walk(v: android.view.View) {
                if (v is AssSubtitleView) n++
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(a.window.decorView)
        }
        return n
    }
}
