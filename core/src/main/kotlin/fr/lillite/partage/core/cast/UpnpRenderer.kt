package fr.lillite.partage.core.cast

/**
 * LG-12: a DLNA/UPnP TV (MediaRenderer): its description read once, then AVTransport (the
 * address, play, pause, seek, stop, position) and RenderingControl (the volume) by SOAP.
 * Subtitles are announced the ways TVs read them: a second <res> of type text/srt and the
 * Samsung <sec:CaptionInfoEx>; a TV that knows neither plays the film without them.
 */
class UpnpRenderer(
    val name: String,
    val location: String,
    private val avTransport: String,
    private val rendering: String?,
    private val http: Http = Http.DEFAULT,
) {
    fun interface Http {
        fun post(url: String, soapAction: String, body: String): Pair<Int, String>

        companion object {
            val DEFAULT = over { it.openConnection() }

            /**
             * SOAP through [open] (the TV's network), to an address of the local network only, no
             * redirection followed, the answer bounded.
             */
            fun over(allow: (java.net.InetAddress) -> Boolean = CastNet::isTv, open: (java.net.URL) -> java.net.URLConnection) = Http { url, action, body ->
                val u = java.net.URI(url)
                require(allow(java.net.InetAddress.getByName(u.host))) { "adresse hors du réseau local refusée" }
                val c = open(u.toURL()) as java.net.HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.requestMethod = "POST"
                    c.connectTimeout = TIMEOUT_MS
                    c.readTimeout = TIMEOUT_MS
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                    c.setRequestProperty("SOAPACTION", "\"$action\"")
                    c.outputStream.use { it.write(body.toByteArray()) }
                    val code = c.responseCode
                    code to ((if (code < 400) c.inputStream else c.errorStream)?.use { bounded(it) }.orEmpty())
                } finally {
                    c.disconnect()
                }
            }

            private const val MAX_ANSWER = 256 * 1024

            private fun bounded(input: java.io.InputStream): String {
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    if (out.size() > MAX_ANSWER) throw java.io.IOException("réponse de la télé trop longue")
                }
                return out.toByteArray().decodeToString()
            }
        }
    }

    data class Position(val positionMs: Long, val durationMs: Long)

    /** Sends [url] (with [subtitle], an SRT address) and starts it. */
    fun load(url: String, mime: String, title: String, subtitle: String?) {
        act(avTransport, AVT, "SetAVTransportURI", "<CurrentURI>${UpnpXml.escape(url)}</CurrentURI><CurrentURIMetaData>${UpnpXml.escape(didl(url, mime, title, subtitle))}</CurrentURIMetaData>")
        play()
    }

    fun play() {
        act(avTransport, AVT, "Play", "<Speed>1</Speed>")
    }

    fun pause() {
        act(avTransport, AVT, "Pause", "")
    }

    fun stop() {
        act(avTransport, AVT, "Stop", "")
    }

    fun seek(ms: Long) {
        act(avTransport, AVT, "Seek", "<Unit>REL_TIME</Unit><Target>${clock(ms)}</Target>")
    }

    /** Where the TV is in the file (read once a second by the remote). */
    fun position(): Position {
        val r = act(avTransport, AVT, "GetPositionInfo", "")
        return Position(parseClock(UpnpXml.find(r, "RelTime")?.textContent), parseClock(UpnpXml.find(r, "TrackDuration")?.textContent))
    }

    /** PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING or NO_MEDIA_PRESENT. */
    fun transportState(): String = UpnpXml.find(act(avTransport, AVT, "GetTransportInfo", ""), "CurrentTransportState")?.textContent?.trim().orEmpty()

    fun volume(percent: Int) {
        val r = rendering ?: return
        act(r, RC, "SetVolume", "<Channel>Master</Channel><DesiredVolume>${percent.coerceIn(0, 100)}</DesiredVolume>")
    }

    fun volume(): Int? {
        val r = rendering ?: return null
        return UpnpXml.find(act(r, RC, "GetVolume", "<Channel>Master</Channel>"), "CurrentVolume")?.textContent?.trim()?.toIntOrNull()
    }

    private fun act(control: String, service: String, action: String, args: String): org.w3c.dom.Element {
        val body = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><u:$action xmlns:u="$service"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"""
        val (code, text) = http.post(control, "$service#$action", body)
        if (code !in 200..299) {
            val err = runCatching { UpnpXml.find(UpnpXml.parse(text), "errorDescription")?.textContent }.getOrNull()
            throw java.io.IOException("la télé refuse $action ($code${err?.let { " : $it" } ?: ""})")
        }
        return UpnpXml.parse(text)
    }

    companion object {
        const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val TIMEOUT_MS = 8_000

        /** Reads a device description (fetched from [location]) into a renderer, or null if it has no AVTransport. */
        fun fromDescription(location: String, xml: String, http: Http = Http.DEFAULT): UpnpRenderer? {
            val root = UpnpXml.parse(xml)
            // URLBase is the device's word: kept only when it names the description's own host and port
            val base = UpnpXml.text(root, "URLBase")?.trim()?.takeIf { it.isNotBlank() && sameOrigin(it, location) } ?: location
            val device = UpnpXml.find(root, "device") ?: return null
            val name = UpnpXml.text(device, "friendlyName").orEmpty().ifBlank { UpnpXml.text(device, "modelName").orEmpty() }
            val services = services(root)
            val avt = services[AVT] ?: return null
            return UpnpRenderer(name, location, resolve(base, avt), services[RC]?.let { resolve(base, it) }, http)
        }

        /** serviceType (version ignored: :1, :2, :3 all answer the :1 actions) → controlURL, of the device and its sub-devices. */
        private fun services(root: org.w3c.dom.Element): Map<String, String> {
            val out = HashMap<String, String>()
            fun walk(e: org.w3c.dom.Element) {
                UpnpXml.child(e, "serviceList")?.let { l ->
                    UpnpXml.children(l, "service").forEach { s ->
                        val type = UpnpXml.text(s, "serviceType").orEmpty().replace(Regex(""":\d+$"""), ":1")
                        UpnpXml.text(s, "controlURL")?.let { out.putIfAbsent(type, it) }
                    }
                }
                UpnpXml.child(e, "deviceList")?.let { l -> UpnpXml.children(l, "device").forEach(::walk) }
            }
            UpnpXml.find(root, "device")?.let(::walk)
            return out
        }

        private fun sameOrigin(a: String, b: String): Boolean = runCatching {
            val x = java.net.URI(a)
            val y = java.net.URI(b)
            x.scheme == y.scheme && x.host == y.host && x.port == y.port
        }.getOrDefault(false)

        /** A control address on the same host as the description only (never sent elsewhere). */
        fun resolve(base: String, path: String): String {
            val b = java.net.URI(base)
            val r = b.resolve(path.trim())
            require(r.host == b.host && r.port == b.port) { "adresse de contrôle sur un autre appareil refusée" }
            return r.toString()
        }

        fun didl(url: String, mime: String, title: String, subtitle: String?): String {
            val kind = if (mime.startsWith("audio/")) "object.item.audioItem.musicTrack" else "object.item.videoItem.movie"
            val e = UpnpXml::escape
            return """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" """ +
                """xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:sec="http://www.sec.co.kr/">""" +
                """<item id="0" parentID="-1" restricted="1"><dc:title>${e(title)}</dc:title><upnp:class>$kind</upnp:class>""" +
                """<res protocolInfo="http-get:*:${e(mime)}:*">${e(url)}</res>""" +
                (subtitle?.let { s -> """<res protocolInfo="http-get:*:text/srt:*">${e(s)}</res><sec:CaptionInfoEx sec:type="srt">${e(s)}</sec:CaptionInfoEx>""" } ?: "") +
                "</item></DIDL-Lite>"
        }

        fun clock(ms: Long): String = "%d:%02d:%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60)

        fun parseClock(v: String?): Long {
            val p = v?.trim()?.substringBefore('.')?.split(':') ?: return 0
            if (p.size != 3) return 0
            val (h, m, s) = p.map { it.toLongOrNull() ?: return 0 }
            return ((h * 60 + m) * 60 + s) * 1000
        }
    }
}
