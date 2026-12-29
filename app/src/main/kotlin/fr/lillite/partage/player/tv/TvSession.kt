package fr.lillite.partage.player.tv

import android.content.Context
import androidx.core.content.edit
import androidx.core.net.toUri
import fr.lillite.partage.core.BackgroundErrors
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
import kotlinx.coroutines.sync.withLock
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
        /** The TV showed another certificate than the one kept (a Chromecast renews its own): its fingerprint. */
        val newCertificate: String? = null,
        /** #287: the Google Cast device name the TV proved on this connection. */
        val verified: String? = null,
        /** #287: the proven device plays sound only (Chromecast Audio, speakers). */
        val audioOnly: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Télévision"))
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    @Volatile private var stream: CastStream? = null

    @Volatile private var cast: CastClient? = null

    @Volatile private var dlna: UpnpRenderer? = null

    @Volatile private var poll: Job? = null

    /** One number per start: a read of the TV that ends after a stop or a new start is dropped. */
    private val session = java.util.concurrent.atomic.AtomicInteger()

    /** Start and stop one at a time (both run on IO threads). */
    private val lock = kotlinx.coroutines.sync.Mutex()

    private class Asked(val device: TvDevice, val item: PlayItem, val positionMs: Long, val subtitle: SubFile?)

    @Volatile private var asked: Asked? = null

    /** Starts [item] on [device] at [positionMs], with [subtitle] when one is shown on the phone. */
    fun start(context: Context, device: TvDevice, item: PlayItem, positionMs: Long, subtitle: SubFile?) {
        val app = context.applicationContext
        val a = Asked(device, item, positionMs, subtitle)
        asked = a
        scope.launch {
            lock.withLock {
                // stopped before this start got its turn: nothing opens
                if (asked !== a) return@withLock
                close()
                val n = session.incrementAndGet()
                _state.value = State(device, item.title, hasSubtitles = subtitle != null)
                runCatching { open(app, a, n) }.onFailure { e ->
                    close()
                    if (session.get() != n) return@onFailure
                    _state.value = State(
                        device, item.title, error = said(app, e), starting = false,
                        newCertificate = (e as? CastTrust.Changed)?.fingerprint,
                    )
                }
            }
        }
    }

    /** #287: a TV that proves nothing, or another device, said in the person's language. */
    private fun said(app: Context, e: Throwable): String = when (e) {
        is CastTrust.NotAuthentic -> app.getString(fr.lillite.partage.R.string.tele_pas_authentique, e.why)
        is CastTrust.OtherDevice -> app.getString(fr.lillite.partage.R.string.tele_autre_appareil, e.name)
        else -> e.message ?: e.javaClass.simpleName
    }

    /** LG-13: the person keeps the TV's new certificate; the file starts again where it was asked. */
    fun trustNewCertificate(context: Context) {
        val s = _state.value ?: return
        val f = s.newCertificate ?: return
        val a = asked ?: return
        TvPins(context.applicationContext)[s.device.id] = f
        start(context, a.device, a.item, a.positionMs, a.subtitle)
    }

    private suspend fun open(app: Context, a: Asked, n: Int) {
        val device = a.device
        val item = a.item
        val net = CastNet.ifaceFor(device.host, TvFinder.interfaces(app)) ?: error(app.getString(fr.lillite.partage.R.string.tele_pas_meme_reseau))
        // LG-14, LG-20: a VPN that keeps the local network for itself would carry the film: said, nothing sent
        if (!TvFinder.reaches(app, net, device.host)) error(app.getString(fr.lillite.partage.R.string.tele_vpn_bloque))
        val s = CastStream(net.address, device.host).also { stream = it }
        val mime = item.mime ?: fr.lillite.partage.bittorrent.StreamServer.mimeOf(item.title)
        val url = s.add("media", item.title, media(app, item, mime))
        val sub = a.subtitle?.let { f -> runCatching { SubtitleShift.decode(SubtitleSwap.read(app, f.uri)) }.getOrNull()?.let { f to it } }
        val start = Start(device, url, mime, item.title, a.positionMs, net)
        when (device.kind) {
            TvDevice.Kind.CHROMECAST -> openCast(app, s, start, sub, n)
            TvDevice.Kind.DLNA -> openDlna(s, start, sub, n)
        }
        if (session.get() != n) return
        _state.value = _state.value?.copy(starting = false, subtitles = sub != null)
        poll = scope.launch { follow(n) }
    }

    private class Start(val device: TvDevice, val url: String, val mime: String, val title: String, val positionMs: Long, val net: CastNet.Iface)

    private fun openCast(app: Context, s: CastStream, st: Start, sub: Pair<SubFile, String>?, n: Int) {
        val vtt = sub?.let { (f, text) -> f to s.add("st", "sous-titres.vtt", CastStream.Item.Text(SubtitleVtt.convert(text, f.ext), "text/vtt; charset=utf-8")) }
        val pins = TvPins(app)
        // #287: once the TV proved its Google Cast name, it must prove it again at every connection
        val trust = CastTrust(pins[st.device.id], pins.device(st.device.id))
        val c = CastClient(requireNotNull(st.device.host.hostAddress), st.device.port, trust, st.net.sockets).also { cast = it }
        c.onClosed = { e -> if (cast === c) fail(e?.message ?: app.getString(fr.lillite.partage.R.string.tele_coupee)) }
        c.connect()
        trust.seen?.let { pins[st.device.id] = it }
        trust.authenticated?.let { d ->
            pins.device(st.device.id, d.name)
            // a slow old connection must not mark a newer one
            if (session.get() == n) _state.value = _state.value?.copy(verified = d.name, audioOnly = d.audioOnly)
        }
        val tracks = listOfNotNull(vtt?.let { (f, u) -> CastClient.Track(1, u, f.language, f.label) })
        c.load(st.url, st.mime, st.title, st.positionMs / 1000.0, tracks, showFirst = tracks.isNotEmpty())
    }

    private suspend fun openDlna(s: CastStream, st: Start, sub: Pair<SubFile, String>?, n: Int) {
        // DLNA TVs read SRT only: another format stays on the phone rather than shown wrong on the TV
        val srt = sub?.takeIf { it.first.ext.equals("srt", true) }?.let { s.add("st", "sous-titres.srt", CastStream.Item.Text(it.second, "text/srt; charset=utf-8")) }
        val r = TvFinder.renderer(st.device, st.net).also { dlna = it }
        r.load(st.url, st.mime, st.title, srt)
        if (st.positionMs > 0 && session.get() == n) seekWhenPlaying(r, st.positionMs, n)
    }

    private fun media(app: Context, item: PlayItem, mime: String): CastStream.Item {
        val u = item.uri.toUri()
        return when {
            u.scheme == "http" -> CastStream.Item.Relayed(item.uri, mime)

            item.path != null && java.io.File(item.path).isFile -> CastStream.Item.OnDisk(java.io.File(item.path), mime)

            else -> {
                val size = app.contentResolver.openFileDescriptor(u, "r")?.use { it.statSize } ?: -1
                // a file whose size the phone cannot tell would reach the TV empty: said instead
                require(size > 0) { app.getString(fr.lillite.partage.R.string.tele_taille_inconnue) }
                CastStream.Item.Seekable(size, mime) { off ->
                    val pfd = requireNotNull(app.contentResolver.openFileDescriptor(u, "r")) { "fichier illisible" }
                    val input = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)
                    input.channel.position(off)
                    input
                }
            }
        }
    }

    private suspend fun seekWhenPlaying(r: UpnpRenderer, ms: Long, n: Int) {
        repeat(SEEK_TRIES) {
            if (session.get() != n) return
            if (runCatching { r.transportState() }.getOrNull() == "PLAYING") {
                runCatching { r.seek(ms) }
                return
            }
            delay(POLL_MS)
        }
    }

    private suspend fun follow(n: Int) {
        while (scope.isActive && session.get() == n) {
            val st = _state.value ?: return
            // read can take seconds (SOAP, the TV's answer): only written if nothing changed meanwhile
            runCatching { read(st) }.onSuccess { r -> if (session.get() == n) _state.compareAndSet(st, r) }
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
        val ended = session.incrementAndGet()
        asked = null
        val at = _state.value?.positionMs ?: 0
        // the phone gets its hand back at once: a start still opening (up to a minute on a slow
        // TV) is cut by closing what it opened, and the rest ends behind the lock
        _state.value = null
        cast?.let { c -> runCatching { c.close() } }
        stream?.close()
        scope.launch {
            lock.withLock {
                // a start asked since then has already closed this one and owns the fields now
                if (session.get() != ended) return@withLock
                runCatching { dlna?.stop() }
                close()
            }
        }
        at
    }

    /** LG-14: the player leaves while a TV plays or starts; nothing stays open for it. */
    fun stopInBackground() {
        if (_state.value == null && asked == null) return
        scope.launch { stop() }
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
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    operator fun get(id: String): String? = prefs.getString(id, null)

    operator fun set(id: String, pin: String) {
        prefs.edit { putString(id, pin) }
    }

    /** #287: the Google Cast device name the TV proved, kept beside its fingerprint (cleared with it). */
    fun device(id: String): String? = prefs.getString(DEVICE + id, null)

    fun device(id: String, name: String) {
        prefs.edit { putString(DEVICE + id, name) }
    }

    /** « Oublier les télés connues »: every kept certificate dropped. */
    fun clear() {
        prefs.edit { clear() }
    }

    companion object {
        const val PREFS = "tele-empreintes"
        private const val DEVICE = "appareil-cast:"
    }
}
