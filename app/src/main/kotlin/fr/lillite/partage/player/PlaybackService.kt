package fr.lillite.partage.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import fr.lillite.partage.PartageApp

/**
 * LG-1: the player lives here, so audio goes on screen off or app left, with its notification and
 * the controls of the headset, the Bluetooth device and the lock screen (Media3 session). The
 * player screen uses [current] directly: same process, nothing to serialise.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as PartageApp
        val s = app.prefs.settings.value.player.clamped()
        val player = PlayerFactory.create(this, s, resources.configuration.locales[0].language)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).setId("partage-lecteur").build()
        current = player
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
        session?.run {
            player.release()
            release()
        }
        session = null
        current = null
        super.onDestroy()
    }

    companion object {
        @Volatile var current: ExoPlayer? = null
            private set
    }
}
