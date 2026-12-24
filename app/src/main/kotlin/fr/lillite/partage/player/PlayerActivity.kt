package fr.lillite.partage.player

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.media.DefaultPlayer
import fr.lillite.partage.core.media.ExternalPlayers
import fr.lillite.partage.core.media.PlayerSettings
import fr.lillite.partage.core.media.ResumeBook
import fr.lillite.partage.core.media.Rotation

/**
 * LG-1 to LG-11: the built-in player, full screen. It opens a queue handed by [Play.open], or the
 * one already playing when its notification is tapped. « Lecteur par défaut » VLC or « Demander »
 * is decided here too, so an outside player's result (its position, LG-7) comes back to one place.
 */
// An Activity holds its lifecycle callbacks (create, stop, PiP, new intent, destroy…) besides its
// own steps: splitting them into helpers would only move the same state around.
@Suppress("TooManyFunctions")
class PlayerActivity : ComponentActivity() {
    private var controller: ListenableFuture<MediaController>? = null
    private var player by mutableStateOf<ExoPlayer?>(null)
    private var inPip by mutableStateOf(false)
    private var asking by mutableStateOf(false)
    private var request: PlayRequests.Request? = null
    private lateinit var settings: PlayerSettings
    private var externalFor: PlayItem? = null

    private val external = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val item = externalFor
        externalFor = null
        // VLC gives a Long, mpv and MX an Int: read untyped (Bundle.get is the only way)
        @Suppress("DEPRECATION")
        val pos = r.data?.extras?.let { b ->
            ExternalPlayers.position(b.get("extra_position")) ?: ExternalPlayers.position(b.get("position"))
        }
        if (item != null && pos != null) {
            PlayerSaver.save(this, ResumeBook.Entry(item.key, item.title, pos, -1, System.currentTimeMillis(), item.path ?: item.uri))
        }
        if (player == null) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as PartageApp
        settings = app.prefs.settings.value.player.clamped()
        request = PlayRequests.take(intent.getStringExtra(EXTRA_TICKET))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        immersive()
        route(request)
        setContent {
            MaterialTheme(colorScheme = if (dark(app)) darkColorScheme() else lightColorScheme()) {
                PlayerScreen(
                    player = player, settings = settings, inPip = inPip, asking = asking,
                    items = request?.items ?: PlayerSaver.items.values.toList(),
                    onAnswer = ::answer, onOutside = { item, pkg -> outsideFromPlayer(item, pkg) },
                    onClose = { finish() }, onRotation = ::rotation, onPip = ::enterPip,
                )
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun dark(app: PartageApp): Boolean = when (app.prefs.settings.value.theme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }

    /** LG-7: the built-in player, VLC, or the question first. */
    private fun route(r: PlayRequests.Request?) {
        when {
            r == null && PlaybackService.current == null -> {
                finish()
                return
            }

            r != null && !r.forceBuiltIn && settings.defaultPlayer == DefaultPlayer.VLC && Play.installed(this, ExternalPlayers.VLC) ->
                openOutside(r.items[r.start], ExternalPlayers.VLC, startPosition(r.items[r.start]))

            r != null && !r.forceBuiltIn && settings.defaultPlayer == DefaultPlayer.ASK -> asking = true

            else -> connect()
        }
    }

    /** « Demander » (LG-7): the choice made on the first dialog. */
    private fun answer(builtIn: Boolean, pkg: String?) {
        asking = false
        val r = request ?: return finish()
        if (builtIn) connect() else openOutside(r.items[r.start], pkg, startPosition(r.items[r.start]))
    }

    private fun startPosition(item: PlayItem): Long =
        if (settings.resume) ResumeStore.of(this).get(item.key)?.positionMs ?: 0 else 0

    private fun openOutside(item: PlayItem, pkg: String?, positionMs: Long) {
        externalFor = item
        val intent = Play.external(this, item, pkg, positionMs, -1, item.subtitles.firstOrNull())
        val launched = runCatching {
            external.launch(if (pkg == null) Intent.createChooser(intent, getString(fr.lillite.partage.R.string.lecteur_ouvrir_avec)) else intent)
        }.isSuccess
        if (!launched) {
            externalFor = null
            connect()
        }
    }

    /** « Ouvrir avec » from the player: it pauses here and the outside player starts at the same place. */
    private fun outsideFromPlayer(item: PlayItem, pkg: String?) {
        val p = player ?: return
        p.pause()
        PlayerSaver.snapshot(p)?.let { PlayerSaver.save(this, it) }
        externalFor = item
        val intent = Play.external(this, item, pkg, p.currentPosition, p.duration.coerceAtLeast(-1), item.subtitles.firstOrNull())
        runCatching { external.launch(if (pkg == null) Intent.createChooser(intent, getString(fr.lillite.partage.R.string.lecteur_ouvrir_avec)) else intent) }
    }

    /** Binds to the session service (it starts it), then plays the queue on its player. */
    private fun connect() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        controller = f
        f.addListener({
            if (isDestroyed) return@addListener
            val p = PlaybackService.current ?: return@addListener finish()
            request?.let { load(p, it) }
            request = null
            p.addListener(watcher)
            player = p
            follow(p.videoSize)
        }, mainExecutor)
    }

    private fun load(p: ExoPlayer, r: PlayRequests.Request) {
        PlayerSaver.saveNow(this)
        PlayerSaver.items = r.items.associateBy { it.key }
        val start = r.items[r.start]
        p.setMediaItems(r.items.map(::mediaItem), r.start, startPosition(start))
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.pauseAtEndOfMediaItems = !settings.playNext
        p.prepare()
        p.playWhenReady = true
    }

    private val watcher = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) = follow(videoSize)

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val p = player ?: return
            if (settings.keepScreenOn && isPlaying && p.videoSize.width > 0) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (!isPlaying) PlayerSaver.snapshot(p)?.let { PlayerSaver.save(this@PlayerActivity, it) }
            updatePip()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = player ?: return
            // the next file starts where it was left (LG-5)
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && settings.resume) {
                val key = mediaItem?.mediaId ?: return
                ResumeStore.of(this@PlayerActivity).get(key)?.let { p.seekTo(it.positionMs) }
            }
        }
    }

    /** LG-6: rotation that follows the picture, the phone, or stays put. */
    private var rotationMode: Rotation = Rotation.FOLLOW_VIDEO
    private var rotationSet = false

    private fun follow(v: VideoSize) {
        if (!rotationSet) {
            rotationMode = settings.rotation
            rotationSet = true
        }
        requestedOrientation = when (rotationMode) {
            Rotation.FOLLOW_PHONE -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR

            Rotation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            Rotation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

            Rotation.FOLLOW_VIDEO -> when {
                v.width <= 0 || v.height <= 0 -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                v.width * v.pixelWidthHeightRatio >= v.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
        }
        updatePip()
    }

    /** The rotation button: locks the current orientation, or gives it back to the settings' rule. */
    private fun rotation(lock: Boolean) {
        rotationMode = if (!lock) settings.rotation else if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) Rotation.LANDSCAPE else Rotation.PORTRAIT
        follow(player?.videoSize ?: VideoSize.UNKNOWN)
    }

    private fun pipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val v = player?.videoSize ?: return null
        val b = PictureInPictureParams.Builder()
        if (v.width > 0 && v.height > 0) {
            val ratio = (v.width * v.pixelWidthHeightRatio / v.height).coerceIn(PIP_MIN, PIP_MAX)
            b.setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) b.setAutoEnterEnabled(canPip()).setSeamlessResizeEnabled(true)
        return b.build()
    }

    private fun canPip(): Boolean = settings.pictureInPicture && player?.let { it.isPlaying && it.videoSize.width > 0 } == true

    private fun updatePip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pipParams()?.let { runCatching { setPictureInPictureParams(it) } }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pipParams()?.let { runCatching { enterPictureInPictureMode(it) } }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && canPip()) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        val p = player ?: return
        PlayerSaver.snapshot(p)?.let { PlayerSaver.save(this, it) }
        // a video left without picture in picture pauses; audio goes on when allowed (LG-1)
        val video = p.videoSize.width > 0
        if (!isInPictureInPictureMode && ((video) || !settings.backgroundAudio)) p.pause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    private fun immersive() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        PlayRequests.take(intent.getStringExtra(EXTRA_TICKET))?.let { r ->
            val p = player
            if (p != null) load(p, r) else {
                request = r
                connect()
            }
        }
    }

    override fun onDestroy() {
        player?.removeListener(watcher)
        // closing the screen ends a video; audio may go on in the background
        player?.let { p -> if (isFinishing && (p.videoSize.width > 0 || !settings.backgroundAudio)) {
            PlayerSaver.snapshot(p)?.let { PlayerSaver.save(this, it) }
            p.stop()
        } }
        player = null
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TICKET = "lecteur.ticket"
        private const val PIP_MIN = 0.42f
        private const val PIP_MAX = 2.39f

        /** The MediaItem of [item]: its key as id (LG-5), its title, its subtitles (LG-4). */
        fun mediaItem(item: PlayItem): MediaItem = MediaItem.Builder()
            .setMediaId(item.key)
            .setUri(item.uri)
            .apply { item.mime?.let { setMimeType(it) } }
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).setDisplayTitle(item.title).build())
            .setSubtitleConfigurations(
                item.subtitles.map { s ->
                    MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(s.uri))
                        .setMimeType(s.mime.ifEmpty { MimeTypes.APPLICATION_SUBRIP })
                        .setLanguage(s.language)
                        .setLabel(s.label)
                        .setSelectionFlags(if (s.forced) androidx.media3.common.C.SELECTION_FLAG_FORCED else 0)
                        .build()
                },
            )
            .build()
    }
}
