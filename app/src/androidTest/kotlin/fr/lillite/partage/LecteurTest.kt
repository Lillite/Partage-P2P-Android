package fr.lillite.partage

import android.content.Intent
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.media.DefaultPlayer
import fr.lillite.partage.core.media.ExternalPlayers
import fr.lillite.partage.core.media.ResumeBook
import fr.lillite.partage.core.media.VoiceBoost
import fr.lillite.partage.player.MediaInspect
import fr.lillite.partage.player.Play
import fr.lillite.partage.player.PlayItems
import fr.lillite.partage.player.PlayRequests
import fr.lillite.partage.player.PlaybackService
import fr.lillite.partage.player.PlayerActivity
import fr.lillite.partage.player.PlayerFactory
import fr.lillite.partage.player.ResumeStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * LG-1 to LG-11: the built-in player on a small MKV made by ffmpeg (lecteur-essai.sh): two audio
 * tracks, two subtitle tracks plus a subtitle file next to it, three chapters. Tracks, chapters,
 * speed, info, contact sheet and the outside players' Intent are checked; captures light and dark
 * go with the CI reports (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class LecteurTest {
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
        app.prefs.update { it.copy(player = it.player.copy(defaultPlayer = DefaultPlayer.BUILT_IN, gestures = true)) }
        val dir = File(app.filesDir, "telechargements/lecteur-essai").apply { mkdirs() }
        for (name in listOf("essai.mkv", "essai.fr.srt")) {
            instr.context.assets.open("lecteur/$name").use { i -> File(dir, name).outputStream().use { i.copyTo(it) } }
        }
        film = File(dir, "essai.mkv")
    }

    @After
    fun remettre() {
        instr.runOnMainSync { PlaybackService.current?.stop() }
        app.prefs.update { avant }
    }

    private fun attendre(etape: String, attendu: SemanticsMatcher, ms: Long = 20_000) {
        runCatching { compose.waitUntil(ms) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après ${ms / 1000} s", it) }
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun <T> main(read: () -> T): T {
        var v: T? = null
        instr.runOnMainSync { v = read() }
        @Suppress("UNCHECKED_CAST")
        return v as T
    }

    private fun ouvrir(): ActivityScenario<PlayerActivity> {
        val items = PlayItems.ofFile(film, nearby = true)
        // LG-4: the subtitle file next to the film is found and loaded with it
        assertEquals("sous-titres voisins", listOf("essai.fr.srt"), items.first().subtitles.map { it.label })
        val intent = Intent(app, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_TICKET, PlayRequests.put(PlayRequests.Request(items, 0)))
        val s = ActivityScenario.launch<PlayerActivity>(intent)
        // the player of this opening, not the one a previous test left in the service: same queue, ready
        runCatching {
            compose.waitUntil(30_000) {
                main {
                    val p = PlaybackService.current
                    p != null && p.mediaItemCount == items.size && p.currentMediaItem?.mediaId == items.first().key && p.playbackState == Player.STATE_READY
                }
            }
        }
            .onFailure { throw AssertionError("lecteur pas prêt après 30 s : état ${main { PlaybackService.current?.playbackState }}, erreur ${main { PlaybackService.current?.playerError?.message }}", it) }
        instr.runOnMainSync { PlaybackService.current!!.pause() }
        attendre("commandes du lecteur", hasTestTag("lecteur-lecture"))
        return s
    }

    @Test
    fun pistesChapitresVitesseInfosEtPlanche() {
        app.prefs.update { it.copy(theme = "light") }
        ouvrir().use {
            val p = main { PlaybackService.current!! }
            // LG-3: two audio tracks, the subtitle tracks of the file plus the file next to it, three chapters
            val audio = main { p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.sumOf { it.length } }
            val text = main { p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.sumOf { it.length } }
            assertEquals("pistes audio", 2, audio)
            assertTrue("pistes de sous-titres : $text", text >= 3)
            val chapters = main { p.currentTracks.groups.flatMap { g -> (0 until g.length).flatMap { MediaInspect.chapters(g.getTrackFormat(it).metadata) } }.distinctBy { it.startMs } }
            assertEquals("chapitres lus : $chapters", listOf(0L, 2_000L, 4_000L), chapters.map { it.startMs })
            capturer("lecteur-clair")

            compose.onNode(hasTestTag("lecteur-audio")).performClick()
            attendre("liste des pistes audio", hasTestTag("piste-${C.TRACK_TYPE_AUDIO}-1"))
            capturer("lecteur-pistes-clair")
            compose.onNode(hasTestTag("piste-${C.TRACK_TYPE_AUDIO}-1")).performClick()
            compose.waitUntil(5_000) {
                main { p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }.any { g -> (0 until g.length).any { g.isTrackSelected(it) && g.getTrackFormat(it).language == "en" } } }
            }

            compose.onNode(hasTestTag("lecteur-sous-titres")).performClick()
            attendre("menu des sous-titres", hasTestTag("sous-titres-ajouter"))
            capturer("lecteur-sous-titres-clair")
            compose.onNode(hasTestTag("sous-titres-aucun")).performClick()
            compose.waitUntil(5_000) { main { p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) } }

            // LG-1: 1.5× from the speed list
            compose.onNode(hasTestTag("lecteur-vitesse")).performClick()
            attendre("vitesses", hasTestTag("vitesse-150"))
            // the list of speeds scrolls on a small screen: 1.5× brought into view before the tap
            compose.onNode(hasTestTag("vitesse-150")).performScrollTo().performClick()
            compose.waitUntil(5_000) { main { p.playbackParameters.speed } == 1.5f }

            // LG-8: the facts, read by the inspector
            compose.onNode(hasTestTag("lecteur-infos")).performClick()
            val words = MediaInspect.words(app)
            attendre("infos du média", hasText(words.video, substring = true))
            attendre("codec dans les infos", hasText("H.264", substring = true))
            attendre("pistes audio dans les infos", hasText(words.quote("VO"), substring = true))
            capturer("lecteur-infos-clair")
            compose.onNode(hasText(app.getString(R.string.lecteur_fermer))).performClick()

            // LG-9: the contact sheet of 9 frames
            compose.onNode(hasTestTag("lecteur-plus")).performClick()
            compose.onNode(hasText(app.getString(R.string.lecteur_planche))).performClick()
            attendre("choix de la planche", hasTestTag("planche-faire"))
            compose.onNode(hasTestTag("planche-faire")).performClick()
            attendre("planche faite", hasTestTag("planche-image"), 60_000)
            capturer("lecteur-planche-clair")
        }
    }

    @Test
    fun lImageSuitLeDoigtPuisLaLectureReprendLaOuIlSeLeve() {
        // LG-26, LG-27, LG-29 : le doigt glisse sur l'image, les images défilent avant qu'il se lève
        app.prefs.update { it.copy(theme = "dark", player = it.player.copy(scrubPicture = true)) }
        ouvrir().use {
            val p = main { PlaybackService.current!! }
            instr.runOnMainSync { p.seekTo(0) }
            compose.waitUntil(5_000) { main { p.playbackState == Player.STATE_READY && p.currentPosition < 100 } }
            fun images() = main { p.videoDecoderCounters?.apply { ensureUpdated() }?.renderedOutputBufferCount ?: 0 }
            val avantGeste = images()
            val ecran = compose.onNode(hasTestTag("lecteur"))
            ecran.performTouchInput {
                down(Offset(width * 0.2f, height * 0.3f))
                moveBy(Offset(width * 0.05f, 0f))
            }
            for (i in 1..5) {
                ecran.performTouchInput { moveBy(Offset(width * 0.08f, 0f)) }
                compose.waitUntil(10_000) { main { p.playbackState == Player.STATE_READY } }
            }
            assertTrue("pas en défilement sous le doigt", main { p.isScrubbingModeEnabled })
            compose.waitUntil(10_000) { images() >= avantGeste + 3 }
            val sousLeDoigt = main { p.currentPosition }
            assertTrue("l'image n'a pas suivi : $sousLeDoigt ms", sousLeDoigt > 1_500)
            capturer("lecteur-defilement-sombre")
            ecran.performTouchInput { up() }
            compose.waitUntil(5_000) { !main { p.isScrubbingModeEnabled } }
            // 45 % d'un film de 6 s, à une image près
            compose.waitUntil(5_000) { main { p.currentPosition } in 2_400..3_000 }

            // un second doigt annule : retour au départ
            val depart = main { p.currentPosition }
            ecran.performTouchInput {
                down(0, Offset(width * 0.3f, height * 0.3f))
                moveBy(0, Offset(width * 0.3f, 0f))
                down(1, Offset(width * 0.7f, height * 0.6f))
                moveBy(1, Offset(2f, 2f))
            }
            compose.waitUntil(5_000) { !main { p.isScrubbingModeEnabled } }
            ecran.performTouchInput {
                up(1)
                up(0)
            }
            compose.waitUntil(5_000) { kotlin.math.abs(main { p.currentPosition } - depart) < 50 }

            // LG-30 : réglage éteint, l'image attend le lever du doigt
            app.prefs.update { it.copy(player = it.player.copy(scrubPicture = false)) }
            compose.waitForIdle()
            ecran.performTouchInput {
                down(Offset(width * 0.6f, height * 0.3f))
                moveBy(Offset(-width * 0.3f, 0f))
            }
            assertFalse(main { p.isScrubbingModeEnabled })
            assertEquals(depart.toDouble(), main { p.currentPosition }.toDouble(), 50.0)
            ecran.performTouchInput { up() }
            compose.waitUntil(5_000) { main { p.currentPosition } < depart - 1_000 }
        }
    }

    @Test
    fun laBarreAussiMontreLImageSousLeDoigt() {
        // LG-27 : le doigt posé sur la barre au-delà des 4 s d'affichage, les commandes restent
        ouvrir().use {
            val p = main { PlaybackService.current!! }
            instr.runOnMainSync {
                p.seekTo(0)
                p.play()
            }
            compose.waitUntil(10_000) { main { p.isPlaying } }
            val barre = compose.onNode(hasTestTag("lecteur-progression"))
            barre.performTouchInput {
                down(Offset(width * 0.1f, height / 2f))
                moveBy(Offset(width * 0.2f, 0f))
                moveBy(Offset(width * 0.2f, 0f))
            }
            compose.waitUntil(5_000) { main { p.isScrubbingModeEnabled } }
            compose.waitUntil(10_000) { main { p.currentPosition } > 2_000 }
            compose.mainClock.advanceTimeBy(5_000)
            compose.onNode(hasTestTag("lecteur-lecture")).assertExists()
            assertTrue(main { p.isScrubbingModeEnabled })
            barre.performTouchInput { up() }
            compose.waitUntil(5_000) { !main { p.isScrubbingModeEnabled } }
            compose.waitUntil(10_000) { main { p.isPlaying } }
        }
    }

    @Test
    fun voixEtSilencesSeReglentDansLeMenuAudio() {
        // LG-35 à LG-37 : éteints au départ, réglés dans le lecteur, appliqués tout de suite et gardés
        app.prefs.update { it.copy(theme = "light", player = it.player.copy(voiceBoost = VoiceBoost.OFF, skipSilence = false)) }
        ouvrir().use {
            val p = main { PlaybackService.current!! }
            assertFalse(main { p.skipSilenceEnabled })
            compose.onNode(hasTestTag("lecteur-audio")).performClick()
            attendre("choix des voix", hasTestTag("voix-STRONG"))
            compose.onNode(hasTestTag("voix-STRONG")).performScrollTo().performClick()
            compose.onNode(hasTestTag("silences")).performScrollTo().performClick()
            compose.waitUntil(5_000) { main { p.skipSilenceEnabled } }
            assertEquals(VoiceBoost.STRONG, app.prefs.settings.value.player.voiceBoost)
            capturer("lecteur-voix-clair")
            app.prefs.update { it.copy(theme = "dark") }
            capturer("lecteur-voix-sombre")
            compose.onNode(hasText(app.getString(R.string.lecteur_fermer))).performClick()
            instr.runOnMainSync {
                p.seekTo(0)
                p.play()
            }
            compose.waitUntil(20_000) { main { p.currentPosition } > 2_000 }
            assertNull("le son traité arrête la lecture", main { p.playerError })
        }
    }

    @Test
    fun leFichierSuivantEstPrepareSaufSiLeReglageEstEteint() {
        // LG-31, LG-34
        val second = File(film.parentFile, "essai2.mkv")
        film.copyTo(second, overwrite = true)
        try {
            ouvrir().use {
                val p = main { PlaybackService.current!! }
                val memoire = main { PlayerFactory.roomForNext(p) }
                if (memoire) compose.waitUntil(15_000) { main { p.preloadConfiguration.targetPreloadDurationUs } == 10_000_000L }
                app.prefs.update { it.copy(player = it.player.copy(prepareNext = false)) }
                compose.waitUntil(15_000) { main { p.preloadConfiguration.targetPreloadDurationUs } == C.TIME_UNSET }
                instr.runOnMainSync {
                    p.seekToNextMediaItem()
                    p.play()
                }
                attendre("titre du fichier suivant", hasText("essai2.mkv"))
                compose.waitUntil(20_000) { main { p.isPlaying } }
            }
        } finally {
            second.delete()
        }
    }

    @Test
    fun lesCommandesCacheesSeRappellentSansToucherLImage() {
        // AL-6 : après leurs quelques secondes, les commandes ne revenaient que d'un appui sur l'image,
        // que TalkBack et le clavier ne voient pas
        ouvrir().use {
            instr.runOnMainSync {
                PlaybackService.current!!.repeatMode = Player.REPEAT_MODE_ONE
                PlaybackService.current!!.play()
            }
            compose.waitUntil(20_000) { main { PlaybackService.current!!.isPlaying } }
            compose.waitUntil(20_000) {
                compose.mainClock.advanceTimeBy(5_000)
                compose.onAllNodes(hasTestTag("lecteur-lecture")).fetchSemanticsNodes().isEmpty()
            }
            instr.runOnMainSync { PlaybackService.current!!.pause() }
            compose.onNode(hasContentDescription(app.getString(R.string.al_afficher_commandes))).performSemanticsAction(SemanticsActions.OnClick)
            attendre("commandes rappelées", hasTestTag("lecteur-lecture"))
            // au clavier : une vraie touche (elle sort du mode tactile, où un bouton ne prend pas la main ;
            // Android peut garder la première pour ce passage)
            compose.onNode(hasContentDescription(app.getString(R.string.al_masquer_commandes))).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("lecteur-lecture")).fetchSemanticsNodes().isEmpty() }
            val prise = (1..2).any {
                instr.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                runCatching {
                    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("lecteur-lecture") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
                }.isSuccess
            }
            assertTrue("la touche ne donne pas la main au bouton « Lecture »", prise)
        }
    }

    @Test
    fun capturesSombres() {
        app.prefs.update { it.copy(theme = "dark") }
        ouvrir().use {
            capturer("lecteur-sombre")
            compose.onNode(hasTestTag("lecteur-audio")).performClick()
            attendre("liste des pistes audio", hasTestTag("piste-${C.TRACK_TYPE_AUDIO}-1"))
            capturer("lecteur-pistes-sombre")
        }
    }

    @Test
    fun vlcRecoitTitrePositionEtSousTitres() {
        // LG-7: what VLC gets, through the app's FileProvider with a read grant
        val item = PlayItems.ofFile(film, nearby = true).first()
        val i = Play.external(app, item, ExternalPlayers.VLC, 61_000, 120_000, item.subtitles.first())
        assertEquals(ExternalPlayers.VLC, i.`package`)
        assertEquals("content", i.data?.scheme)
        assertEquals(61_000L, i.getLongExtra("position", -1))
        assertEquals("essai.mkv", i.getStringExtra("title"))
        assertTrue(i.getStringExtra("subtitles_location")!!.startsWith("content://"))
        assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        // LG-5: a position given back is kept, and found again
        val key = ResumeBook.fileKey(film.absolutePath)
        ResumeStore.of(app).put(ResumeBook.Entry(key, "essai.mkv", 600_000, 3_600_000, System.currentTimeMillis(), film.absolutePath))
        assertNotNull(ResumeStore.of(app).get(key))
        assertEquals(key, ResumeStore.of(app).recent(1).single().key)
        ResumeStore.of(app).forget(key)
    }

    @Test
    fun vlcDepuisLeDossierPublicDesTelechargements() {
        // LG-7: the default BitTorrent and eMule folders are in the public Download folder: the
        // file goes through the FileProvider too (never a file:// that Android refuses), and the
        // video activity of VLC is named so it gives the position back
        val f = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "BitTorrent/essai.mkv")
        val item = fr.lillite.partage.player.PlayItem(ResumeBook.fileKey(f.absolutePath), "essai.mkv", android.net.Uri.fromFile(f).toString(), mime = "video/x-matroska")
        val i = Play.external(app, item, ExternalPlayers.VLC, 0, -1, null)
        assertEquals("content", i.data?.scheme)
        assertEquals("org.videolan.vlc.gui.video.VideoPlayerActivity", i.component?.className)
        assertTrue(i.getBooleanExtra("from_start", false))
    }

    @Test
    fun fichierSuivantGardeLaPositionEtChangeLeTitre() {
        // LG-5: « Suivant » keeps where the first file was left, and the screen follows the new file
        val second = File(film.parentFile, "essai2.mkv")
        film.copyTo(second, overwrite = true)
        app.prefs.update { it.copy(theme = "light", player = it.player.copy(resume = true, resumeWithoutAsking = true)) }
        val key = ResumeBook.fileKey(film.absolutePath)
        ResumeStore.of(app).forget(key)
        try {
            ouvrir().use {
                val p = main { PlaybackService.current!! }
                assertEquals("file de lecture", 2, main { p.mediaItemCount })
                // an older place of the first file, kept: « Suivant » must write the place it is left at over it
                ResumeStore.of(app).put(ResumeBook.Entry(key, "essai.mkv", 5_000, -1, System.currentTimeMillis(), film.absolutePath))
                assertEquals(5_000L, ResumeStore.of(app).get(key)?.positionMs)
                instr.runOnMainSync { p.seekTo(3_000) }
                compose.waitUntil(5_000) { main { p.currentPosition } >= 2_900 }
                instr.runOnMainSync { p.seekToNextMediaItem() }
                attendre("titre du fichier suivant", hasText("essai2.mkv"))
                // the test file lasts 6 s: left at 3 s, it is within the last 30 s, so the place written is
                // « nothing to resume » (ResumeBook.worthKeeping, tested on long files in MediaCoreTest): the old place goes
                compose.waitUntil(5_000) { ResumeStore.of(app).get(key) == null }
            }
        } finally {
            ResumeStore.of(app).forget(key)
            second.delete()
        }
    }
}
