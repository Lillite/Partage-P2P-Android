package fr.lillite.partage.core.cast

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * LG-13: a Chromecast or Google TV driven by its own protocol, as VLC does without Google's SDK:
 * the default media receiver launched, the file loaded from the stream opened for this TV
 * (LG-14), then play, pause, seek, volume, subtitles and the state the TV says.
 */
@Suppress("TooManyFunctions") // one function per remote button, as the TV's protocol has them
class CastClient(
    private val host: String,
    private val port: Int = CastChannel.PORT,
    private val trust: CastTrust,
    /** The TV's network (LG-14: never the VPN). */
    private val sockets: javax.net.SocketFactory = javax.net.SocketFactory.getDefault(),
) : AutoCloseable {
    /** What the TV says it plays. */
    data class State(
        val playerState: String = "IDLE",
        val positionS: Double = 0.0,
        val durationS: Double? = null,
        val volume: Double? = null,
        val muted: Boolean = false,
        val idleReason: String? = null,
    )

    /** A subtitle file for the TV: WebVTT served by the stream ([fr.lillite.partage.core.media.SubtitleVtt]). */
    data class Track(val id: Int, val url: String, val language: String?, val name: String)

    @Volatile var state = State()
        private set

    @Volatile var onState: (State) -> Unit = {}

    @Volatile var onClosed: (Throwable?) -> Unit = {}

    private var channel: CastChannel? = null

    @Volatile private var transport: String? = null

    @Volatile private var mediaSession: Int? = null

    @Volatile private var appSession: String? = null

    fun connect() {
        val c = CastChannel.open(host, port, trust, sockets, ::message) { e -> onClosed(e) }
        channel = c
        c.send(CastChannel.SENDER, CastChannel.RECEIVER, CastChannel.CONNECTION, """{"type":"CONNECT"}""")
    }

    /** Starts [url] on the TV at [startS] seconds, with [tracks] and the first of them shown when [showFirst]. */
    fun load(url: String, contentType: String, title: String, startS: Double, tracks: List<Track>, showFirst: Boolean) {
        val app = launch()
        val body = buildJsonObject {
            put("type", "LOAD")
            put("sessionId", app)
            put("autoplay", true)
            put("currentTime", startS)
            put(
                "media",
                buildJsonObject {
                    put("contentId", url)
                    put("contentType", contentType)
                    put("streamType", "BUFFERED")
                    put("metadata", obj("metadataType" to JsonPrimitive(0), "title" to JsonPrimitive(title)))
                    if (tracks.isNotEmpty()) put("tracks", buildJsonArray { tracks.forEach { add(track(it)) } })
                },
            )
            if (showFirst && tracks.isNotEmpty()) put("activeTrackIds", buildJsonArray { add(JsonPrimitive(tracks.first().id)) })
        }
        val r = media(body)
        val type = r["type"]?.jsonPrimitive?.content
        if (type != "MEDIA_STATUS") throw java.io.IOException("la télé refuse ce fichier (${type ?: "?"})")
        // the answer is read here too: the same frame reaches [message] on the reading thread, maybe later
        readMedia(r)
    }

    fun play() = command("PLAY")

    fun pause() = command("PAUSE")

    fun stop() = command("STOP")

    fun seek(seconds: Double) = command("SEEK") { put("currentTime", seconds) }

    /** Shows the subtitle track [id], or none. */
    fun subtitles(id: Int?) = command("EDIT_TRACKS_INFO") { put("activeTrackIds", buildJsonArray { id?.let { add(JsonPrimitive(it)) } }) }

    fun volume(level: Double) {
        receiver(obj("type" to JsonPrimitive("SET_VOLUME"), "volume" to obj("level" to JsonPrimitive(level.coerceIn(0.0, 1.0)))))
    }

    fun mute(on: Boolean) {
        receiver(obj("type" to JsonPrimitive("SET_VOLUME"), "volume" to obj("muted" to JsonPrimitive(on))))
    }

    /** Asks for the media state now (the TV also sends it by itself on each change). */
    fun refresh() {
        val t = transport ?: return
        runCatching { channel?.request(t, CastChannel.MEDIA, buildJsonObject { put("type", "GET_STATUS") }) }
    }

    /** Ends the media app on the TV, then the connection. */
    override fun close() {
        val c = channel ?: return
        appSession?.let { s -> runCatching { c.request(CastChannel.RECEIVER, CastChannel.RECEIVER_NS, obj("type" to JsonPrimitive("STOP"), "sessionId" to JsonPrimitive(s)), SHORT_MS) } }
        runCatching { c.send(CastChannel.SENDER, CastChannel.RECEIVER, CastChannel.CONNECTION, """{"type":"CLOSE"}""") }
        c.close()
        channel = null
    }

    private fun launch(): String {
        appSession?.let { return it }
        receiver(obj("type" to JsonPrimitive("LAUNCH"), "appId" to JsonPrimitive(DEFAULT_MEDIA_RECEIVER)))
        val t = transport ?: throw java.io.IOException("la télé n'a pas ouvert le lecteur")
        channel!!.send(CastChannel.SENDER, t, CastChannel.CONNECTION, """{"type":"CONNECT"}""")
        return appSession!!
    }

    private fun receiver(body: JsonObject): JsonObject =
        requireNotNull(channel) { "télé non connectée" }.request(CastChannel.RECEIVER, CastChannel.RECEIVER_NS, body).also(::readReceiver)

    private fun media(body: JsonObject): JsonObject {
        val t = transport ?: throw java.io.IOException("aucun fichier lancé sur la télé")
        return requireNotNull(channel) { "télé non connectée" }.request(t, CastChannel.MEDIA, body)
    }

    private fun command(type: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) {
        val m = mediaSession ?: throw java.io.IOException("aucun fichier lancé sur la télé")
        // the answer is read at once, so that the state is the TV's when the button returns
        val r = media(
            buildJsonObject {
                put("type", type)
                put("mediaSessionId", m)
                extra()
            },
        )
        readMedia(r)
    }

    private fun message(m: CastMessage, o: JsonObject) {
        when (m.namespace) {
            CastChannel.RECEIVER_NS -> readReceiver(o)

            CastChannel.MEDIA -> readMedia(o)

            CastChannel.CONNECTION -> if (o["type"]?.jsonPrimitive?.content == "CLOSE" && m.source == transport) {
                transport = null
                mediaSession = null
                appSession = null
                publish(state.copy(playerState = "IDLE"))
            }
        }
    }

    private fun readReceiver(o: JsonObject) {
        val status = o["status"]?.jsonObject ?: return
        val app = (status["applications"] as? JsonArray)?.map { it.jsonObject }?.firstOrNull { it["appId"]?.jsonPrimitive?.content == DEFAULT_MEDIA_RECEIVER }
        if (app != null) {
            transport = app["transportId"]?.jsonPrimitive?.content
            appSession = app["sessionId"]?.jsonPrimitive?.content
        }
        status["volume"]?.jsonObject?.let { v ->
            publish(state.copy(volume = v["level"]?.jsonPrimitive?.doubleOrNull ?: state.volume, muted = v["muted"]?.jsonPrimitive?.content == "true"))
        }
    }

    private fun readMedia(o: JsonObject) {
        val s = (o["status"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return
        s["mediaSessionId"]?.jsonPrimitive?.intOrNull?.let { mediaSession = it }
        publish(
            state.copy(
                playerState = s["playerState"]?.jsonPrimitive?.content ?: state.playerState,
                positionS = s["currentTime"]?.jsonPrimitive?.doubleOrNull ?: state.positionS,
                durationS = s["media"]?.jsonObject?.get("duration")?.jsonPrimitive?.doubleOrNull ?: state.durationS,
                idleReason = s["idleReason"]?.jsonPrimitive?.content,
            ),
        )
    }

    private fun publish(s: State) {
        state = s
        onState(s)
    }

    companion object {
        /** Google's default media receiver: plays an address, shows WebVTT subtitles. */
        const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"
        private const val SHORT_MS = 3_000L

        private fun obj(vararg p: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf(*p))

        fun track(t: Track): JsonObject = buildJsonObject {
            put("trackId", t.id)
            put("type", "TEXT")
            put("subtype", "SUBTITLES")
            put("trackContentId", t.url)
            put("trackContentType", "text/vtt")
            put("name", t.name)
            t.language?.let { put("language", it) }
        }
    }
}
