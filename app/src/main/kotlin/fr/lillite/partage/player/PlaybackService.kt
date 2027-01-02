package fr.lillite.partage.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.media.PlayerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/**
 * LG-1: the player lives here, so audio goes on screen off or app left, with its notification and
 * the controls of the headset, the Bluetooth device and the lock screen (Media3 session). The
 * player screen uses [current] directly: same process, nothing to serialise.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope: CoroutineScope = MainScope() + BackgroundErrors.handler("Lecteur")

    /** The settings the player was built with: the buffer and the decoders are fixed at build time. */
    private var built: PlayerSettings? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as PartageApp
        val s = app.prefs.settings.value.player.clamped()
        val player = build(s)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).setId("partage-lecteur").setCallback(Gate()).build()
        current = player
        instance = this
        // LG-10: Réglages › Lecteur changed while the player lives: languages, subtitles on or off and
        // speed apply at once; the buffer and the decoders at the next file opened (see [fresh])
        scope.launch {
            app.prefs.settings.map { it.player.clamped() }.distinctUntilChanged().drop(1).collect { n ->
                val p = current ?: return@collect
                val old = built
                p.trackSelectionParameters = PlayerFactory.tracks(p, n, language())
                if (old != null && old.speedPercent != n.speedPercent) p.setPlaybackSpeed(n.speedPercent / 100f)
                PlayerFactory.sound(p, n)
            }
        }
    }

    init {
        // LG-5: the position is kept every 15 s while playing, so a killed app loses little
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(SAVE_EVERY_MS)
                val p = current
                if (p != null && p.isPlaying) PlayerSaver.saveNow(this@PlaybackService)
            }
        }
        // LG-31 to LG-34: the next file made ready while this one plays
        scope.launch {
            val ahead = NextAhead(application as PartageApp)
            while (true) {
                kotlinx.coroutines.delay(LOOK_AHEAD_MS)
                current?.let { ahead.look(it, (application as PartageApp).prefs.settings.value.player.clamped()) }
            }
        }
    }

    private fun language(): String = resources.configuration.locales[0].language

    private fun build(s: PlayerSettings): ExoPlayer {
        built = s
        return PlayerFactory.create(this, s, language()).also { it.addListener(idle) }
    }

    /**
     * The player for a new queue: the same one, or a new one when the buffer or the decoders of
     * the settings changed since it was built. Main thread.
     */
    fun fresh(s: PlayerSettings): ExoPlayer {
        val old = current ?: return build(s).also { current = it }
        val b = built
        if (b != null && b.bufferSeconds == s.bufferSeconds && b.decoding == s.decoding) return old
        PlayerSaver.saveNow(this)
        val p = build(s)
        session?.player = p
        old.removeListener(idle)
        PlayerFactory.release(old)
        current = p
        return p
    }

    /** LG-1: a player stopped, emptied or finished with no screen left lets the service end. */
    private val idle = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val p = current ?: return
            val done = state == Player.STATE_IDLE || (state == Player.STATE_ENDED && !p.playWhenReady)
            if (done && session?.connectedControllers.orEmpty().none { it.packageName == packageName }) stopSelf()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** The app swiped away: a paused or empty player ends with it, a playing one goes on (its notification stops it). */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            p?.stop()
            stopSelf()
        }
    }

    override fun onDestroy() {
        PlayerSaver.saveNow(this)
        scope.cancel()
        session?.run {
            PlayerFactory.release(player)
            release()
        }
        session = null
        current = null
        instance = null
        super.onDestroy()
    }

    /**
     * The exported session answers everyone Android lets bind to it, so who sees what is chosen
     * here: the app itself, its notification, Android Auto and the controllers Android trusts
     * (the system's media controls, the lock screen, Bluetooth) see and drive everything; any
     * other app may only play, pause, seek and skip, without the titles of the files.
     */
    private inner class Gate : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val trusted = controller.packageName == packageName || controller.isTrusted ||
                session.isMediaNotificationController(controller) ||
                session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)
            if (trusted) return MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            val limited = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .removeAll(
                    Player.COMMAND_GET_METADATA, Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_TRACKS, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
                    Player.COMMAND_SET_PLAYLIST_METADATA, Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
                )
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(limited)
                .setAvailableSessionCommands(androidx.media3.session.SessionCommands.EMPTY)
                .build()
        }
    }

    companion object {
        @Volatile var current: ExoPlayer? = null
            private set

        private const val SAVE_EVERY_MS = 15_000L
        private const val LOOK_AHEAD_MS = 3_000L

        /** The running service, for [fresh]. Main thread. */
        var instance: PlaybackService? = null
            private set
    }
}
