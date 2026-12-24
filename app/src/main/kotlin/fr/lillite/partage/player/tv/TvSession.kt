package fr.lillite.partage.player.tv

import android.content.Context
import fr.lillite.partage.core.cast.CastClient
import fr.lillite.partage.core.cast.CastNet
import fr.lillite.partage.core.cast.CastStream
import fr.lillite.partage.core.cast.CastTrust
import fr.lillite.partage.core.cast.UpnpRenderer
import fr.lillite.partage.core.media.SubtitleShift
import fr.lillite.partage.core.media.SubtitleVtt
import fr.lillite.partage.player.PlayItem
import fr.lillite.partage.player.SubFile
import fr.lillite.partage.player.SubtitleSwap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LG-12 to LG-15: one file playing on a TV. The stream opens for that TV only (CastStream on the
 * TV's network, never a VPN), the TV is driven by its own protocol, its position is read every
 * second for the remote; [stop] closes everything and gives the position back to the phone.
 */
@Suppress("TooManyFunctions") // one function per remote button, as the TVs have them
object TvSession {
    data class State(
        val device: TvDevice,
        val title: String,
        val playing: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        /** 0..100, when the TV says it. */
        val volume: Int? = null,
        val subtitles: Boolean = false,
        val hasSubtitles: Boolean = false,
        val error: String? = null,
        val starting: Boolean = true,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    private var stream: CastStream? = null
    private var cast: CastClient? = null
    private var dlna: UpnpRenderer? = null
    private var poll: Job? = null

    /** Starts [item] on [device] at [positionMs], with [subtitle] when one is shown on the phone. */
    fun start(context: Context, device: TvDevice, item: PlayItem, positionMs: Long, subtitle: SubFile?) {
        val app = context.applicationContext
        scope.launch {
            close()
            _state.value = State(device, item.title, hasSubtitles = subtitle != null)
            runCatching { open(app, device, item, positionMs, subtitle) }.onFailure { e ->
                close()
                _state.value = State(device, item.title, error = e.message ?: e.javaClass.simpleName, starting = false)
            }
        }
    }

    private suspend fun open(app: Context, device: TvDevice, item: PlayItem, positionMs: Long, subtitle: SubFile?) {
        val local = CastNet.localFor(device.host, TvFinder.interfaces(app)) ?: error(app.getString(fr.lillite.partage.R.string.tele_pas_meme_reseau))
        val s = CastStream(local, device.host).also { stream = it }
        val mime = item.mime ?: fr.lillite.partage.bittorrent.StreamServer.mimeOf(item.title)
        val url = s.add("media", item.title, media(app, item, mime))
        val sub = subtitle?.let { f -> runCatching { SubtitleShift.decode(SubtitleSwap.read(app, f.uri)) }.getOrNull()?.let { f to it } }
        val start = Start(device, url, mime, item.title, positionMs)
        when (device.kind) {
            TvDevice.Kind.CHROMECAST -> openCast(app, s, start, sub)
            TvDevice.Kind.DLNA -> openDlna(s, start, sub)
        }
        _state.value = _state.value?.copy(starting = false, subtitles = sub != null)
        poll = scope.launch { follow() }
    }

    private class Start(val device: TvDevice, val url: String, val mime: String, val title: String, val positionMs: Long)

    private fun openCast(app: Context, s: CastStream, st: Start, sub: Pair<SubFile, String>?) {
        val vtt = sub?.let { (f, text) -> f to s.add("st", "sous-titres.vtt", CastStream.Item.Text(SubtitleVtt.convert(text, f.ext), "text/vtt; charset=utf-8")) }
        val pins = TvPins(app)
        val trust = CastTrust(pins[st.device.id])
        val c = CastClient(st.device.host.hostAddress!!, st.device.port, trust).also { cast = it }
        c.onClosed = { e -> if (cast === c) fail(e?.message ?: app.getString(fr.lillite.partage.R.string.tele_coupee)) }
        c.connect()
        trust.seen?.let { pins[st.device.id] = it }
        val tracks = listOfNotNull(vtt?.let { (f, u) -> CastClient.Track(1, u, f.language, f.label) })
        c.load(st.url, st.mime, st.title, st.positionMs / 1000.0, tracks, showFirst = tracks.isNotEmpty())
    }

    private suspend fun openDlna(s: CastStream, st: Start, sub: Pair<SubFile, String>?) {
        // DLNA TVs read SRT only: another format stays on the phone rather than shown wrong on the TV
        val srt = sub?.takeIf { it.first.ext.equals("srt", true) }?.let { s.add("st", "sous-titres.srt", CastStream.Item.Text(it.second, "text/srt; charset=utf-8")) }
        val r = TvFinder.renderer(st.device).also { dlna = it }
        r.load(st.url, st.mime, st.title, srt)
        if (st.positionMs > 0) seekWhenPlaying(r, st.positionMs)
    }

    private fun media(app: Context, item: PlayItem, mime: String): CastStream.Item {
        val u = android.net.Uri.parse(item.uri)
        return when {
            u.scheme == "http" -> CastStream.Item.Relayed(item.uri, mime)

            item.path != null && java.io.File(item.path).isFile -> CastStream.Item.OnDisk(java.io.File(item.path), mime)

            else -> {
                val size = app.contentResolver.openFileDescriptor(u, "r")?.use { it.statSize } ?: -1
                CastStream.Item.Seekable(size, mime) { off ->
                    val pfd = requireNotNull(app.contentResolver.openFileDescriptor(u, "r")) { "fichier illisible" }
                    val input = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)
                    input.channel.position(off)
                    input
                }
            }
        }
    }

    private suspend fun seekWhenPlaying(r: UpnpRenderer, ms: Long) {
        repeat(SEEK_TRIES) {
            if (runCatching { r.transportState() }.getOrNull() == "PLAYING") {
                runCatching { r.seek(ms) }
                return
            }
            delay(POLL_MS)
        }
    }

    private suspend fun follow() {
        while (scope.isActive) {
            val st = _state.value ?: return
            runCatching { _state.value = read(st) }
            delay(POLL_MS)
        }
    }

    private fun read(st: State): State {
        cast?.let { c ->
            c.refresh()
            val s = c.state
            return st.copy(
                playing = s.playerState == "PLAYING" || s.playerState == "BUFFERING", positionMs = (s.positionS * 1000).toLong(),
                durationMs = ((s.durationS ?: 0.0) * 1000).toLong(), volume = s.volume?.let { (it * 100).toInt() },
            )
        }
        val r = dlna ?: return st
        val p = r.position()
        return st.copy(playing = r.transportState() == "PLAYING", positionMs = p.positionMs, durationMs = p.durationMs, volume = runCatching { r.volume() }.getOrNull() ?: st.volume)
    }

    fun playPause() = act { if (_state.value?.playing == true) pause() else play() }

    fun seekTo(ms: Long) = act { seek(ms) }

    fun step(seconds: Int) = act { seek(((_state.value?.positionMs ?: 0) + seconds * 1000L).coerceAtLeast(0)) }

    fun volume(percent: Int) = act {
        cast?.volume(percent / 100.0) ?: dlna?.volume(percent)
        _state.value = _state.value?.copy(volume = percent)
    }

    /** Chromecast only: subtitles on or off on the TV (a DLNA TV keeps what it was given). */
    fun subtitles(on: Boolean) = act {
        cast?.subtitles(if (on) 1 else null)
        _state.value = _state.value?.copy(subtitles = on)
    }

    private fun play() {
        cast?.play() ?: dlna?.play()
    }

    private fun pause() {
        cast?.pause() ?: dlna?.pause()
    }

    private fun seek(ms: Long) {
        cast?.seek(ms / 1000.0) ?: dlna?.seek(ms)
        _state.value = _state.value?.copy(positionMs = ms)
    }

    private fun act(block: () -> Unit) {
        scope.launch { runCatching(block).onFailure { e -> _state.value = _state.value?.copy(error = e.message) } }
    }

    /** Stops the TV and closes the stream; the position the TV was at, for the phone to go on (LG-15). */
    suspend fun stop(): Long = withContext(Dispatchers.IO) {
        val at = _state.value?.positionMs ?: 0
        runCatching { dlna?.stop() }
        close()
        _state.value = null
        at
    }

    private fun fail(why: String) {
        _state.value = _state.value?.copy(error = why, playing = false)
    }

    private fun close() {
        poll?.cancel()
        poll = null
        cast?.let { c ->
            cast = null
            runCatching { c.close() }
        }
        dlna = null
        stream?.close()
        stream = null
    }

    private const val POLL_MS = 1_000L
    private const val SEEK_TRIES = 15
}

/** LG-13: the certificate fingerprint of each Chromecast, kept at the first connection. */
internal class TvPins(context: Context) {
    private val prefs = context.getSharedPreferences("tele-empreintes", Context.MODE_PRIVATE)

    operator fun get(id: String): String? = prefs.getString(id, null)

    operator fun set(id: String, pin: String) {
        prefs.edit().putString(id, pin).apply()
    }
}
