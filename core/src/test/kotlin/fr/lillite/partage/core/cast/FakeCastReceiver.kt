package fr.lillite.partage.core.cast

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.DataInputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A Chromecast as the tests see it: TLS on a port, CASTV2 frames, the default media receiver
 * launched on demand, media commands answered with MEDIA_STATUS like a real one.
 */
internal class FakeCastReceiver(ks: java.security.KeyStore = CastTestTls.keyStore()) : AutoCloseable {
    private val server = CastTestTls.server(ks)
    val port: Int get() = server.localPort
    val got = CopyOnWriteArrayList<CastMessage>()

    @Volatile var playerState = "IDLE"

    @Volatile var position = 0.0

    @Volatile var refuseLoad = false

    @Volatile private var out: java.io.OutputStream? = null

    init {
        Thread({
            runCatching {
                server.accept().use { s ->
                    out = s.getOutputStream()
                    val input = DataInputStream(s.getInputStream())
                    while (true) answer(CastMessage.read(input))
                }
            }
        }, "faux-chromecast").apply { isDaemon = true }.start()
    }

    fun ping() = send(CastChannel.RECEIVER, CastChannel.SENDER, CastChannel.HEARTBEAT, """{"type":"PING"}""")

    private fun answer(m: CastMessage) {
        got += m
        val o = Json.parseToJsonElement(m.payload) as JsonObject
        val type = o["type"]?.jsonPrimitive?.content
        val id = o["requestId"]?.jsonPrimitive?.content
        when (m.namespace) {
            CastChannel.RECEIVER_NS -> when (type) {
                "LAUNCH" -> send(
                    CastChannel.RECEIVER, m.source, m.namespace,
                    """{"type":"RECEIVER_STATUS","requestId":$id,"status":{"applications":[{"appId":"CC1AD845","sessionId":"app-1","transportId":"web-1"}],"volume":{"level":0.5,"muted":false}}}""",
                )

                "SET_VOLUME", "STOP", "GET_STATUS" -> send(CastChannel.RECEIVER, m.source, m.namespace, """{"type":"RECEIVER_STATUS","requestId":$id,"status":{"volume":{"level":0.3,"muted":false}}}""")
            }

            CastChannel.MEDIA -> {
                when (type) {
                    "LOAD" -> {
                        if (refuseLoad) {
                            send(m.destination, m.source, m.namespace, """{"type":"LOAD_FAILED","requestId":$id}""")
                            return
                        }
                        playerState = "PLAYING"
                        position = o["currentTime"]?.jsonPrimitive?.content?.toDouble() ?: 0.0
                    }

                    "PAUSE" -> playerState = "PAUSED"

                    "PLAY" -> playerState = "PLAYING"

                    "STOP" -> playerState = "IDLE"

                    "SEEK" -> position = o["currentTime"]!!.jsonPrimitive.content.toDouble()
                }
                send(
                    m.destination, m.source, m.namespace,
                    """{"type":"MEDIA_STATUS","requestId":$id,"status":[{"mediaSessionId":7,"playerState":"$playerState","currentTime":$position,"media":{"duration":120.5}}]}""",
                )
            }
        }
    }

    private fun send(source: String, destination: String, namespace: String, payload: String) {
        val o = out ?: return
        synchronized(this) { CastMessage.write(o, CastMessage(source, destination, namespace, payload)) }
    }

    override fun close() = server.close()
}
