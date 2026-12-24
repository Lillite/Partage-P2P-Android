package fr.lillite.partage.core.cast

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** LG-12: a DLNA TV driven by SOAP, against a fake MediaRenderer served over HTTP. */
class UpnpRendererTest {
    private class FakeTv : AutoCloseable {
        val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val calls = CopyOnWriteArrayList<Pair<String, String>>()
        val base get() = "http://127.0.0.1:${server.address.port}"

        init {
            server.createContext("/desc.xml") { x ->
                val b = DESCRIPTION.toByteArray()
                x.sendResponseHeaders(200, b.size.toLong())
                x.responseBody.use { it.write(b) }
            }
            server.createContext("/ctl/") { x ->
                val action = x.requestHeaders.getFirst("SOAPACTION").trim('"')
                val body = x.requestBody.readBytes().decodeToString()
                calls += action to body
                val name = action.substringAfter('#')
                val reply = when (name) {
                    "GetPositionInfo" -> "<RelTime>0:01:05</RelTime><TrackDuration>1:30:00.000</TrackDuration>"
                    "GetTransportInfo" -> "<CurrentTransportState>PLAYING</CurrentTransportState>"
                    "GetVolume" -> "<CurrentVolume>33</CurrentVolume>"
                    else -> ""
                }
                val ok = name != "Seek"
                val text = if (ok) envelope("<u:${name}Response xmlns:u=\"${action.substringBefore('#')}\">$reply</u:${name}Response>") else FAULT
                val b = text.toByteArray()
                x.sendResponseHeaders(if (ok) 200 else 500, b.size.toLong())
                x.responseBody.use { it.write(b) }
            }
            server.start()
        }

        override fun close() = server.stop(0)
    }

    private fun renderer(tv: FakeTv): UpnpRenderer {
        val xml = java.net.URI(tv.base + "/desc.xml").toURL().readText()
        // the fake TV is on this machine: the test lets loopback through, the app never does
        return UpnpRenderer.fromDescription(tv.base + "/desc.xml", xml, LOOPBACK)!!
    }

    @Test
    fun aUrlBaseOnAnotherHostIsIgnored() {
        val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><URLBase>http://203.0.113.9:80/</URLBase>
<device><friendlyName>T</friendlyName><serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
<controlURL>/avt</controlURL></service></serviceList></device></root>"""
        val r = UpnpRenderer.fromDescription("http://192.168.1.20:9197/desc.xml", xml)!!
        val f = UpnpRenderer::class.java.getDeclaredField("avTransport").apply { isAccessible = true }
        assertEquals("http://192.168.1.20:9197/avt", f.get(r))
    }

    @Test
    fun soapGoesOnlyToTheLocalNetwork() {
        val e = runCatching { UpnpRenderer.Http.DEFAULT.post("http://203.0.113.9/avt", "a#b", "") }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        val l = runCatching { UpnpRenderer.Http.DEFAULT.post("http://127.0.0.1:1/avt", "a#b", "") }.exceptionOrNull()
        assertTrue(l is IllegalArgumentException)
    }

    @Test
    fun theDescriptionGivesTheNameAndControlAddresses() {
        FakeTv().use { tv ->
            val r = renderer(tv)
            assertEquals("Télé du salon", r.name)
        }
    }

    @Test
    fun loadPlayPauseStopVolumeAndPosition() {
        FakeTv().use { tv ->
            val r = renderer(tv)
            r.load("http://192.168.1.10:8080/t/abc/film.mkv", "video/x-matroska", "Film & co", "http://192.168.1.10:8080/t/abc/film.srt")
            val (action, body) = tv.calls[0]
            assertEquals(UpnpRenderer.AVT + "#SetAVTransportURI", action)
            // the DIDL-Lite is escaped once inside the SOAP body; read back, it carries the SRT both ways TVs read it
            val didl = UpnpXml.find(UpnpXml.parse(body), "CurrentURIMetaData")!!.textContent
            assertTrue(didl, didl.contains("http-get:*:text/srt:*") && didl.contains("sec:CaptionInfoEx"))
            assertTrue(didl.contains("Film &amp; co"))
            assertEquals(UpnpRenderer.AVT + "#Play", tv.calls[1].first)
            r.pause()
            r.stop()
            r.volume(150)
            assertTrue(tv.calls.last().second.contains("<DesiredVolume>100</DesiredVolume>"))
            assertEquals(UpnpRenderer.RC + "#SetVolume", tv.calls.last().first)
            assertEquals(UpnpRenderer.Position(65_000, 5_400_000), r.position())
            assertEquals("PLAYING", r.transportState())
            assertEquals(33, r.volume())
        }
    }

    @Test
    fun aRefusedActionIsSaidWithTheTvsWords() {
        FakeTv().use { tv ->
            val e = runCatching { renderer(tv).seek(61_000) }.exceptionOrNull()
            assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("Seek mode not supported"))
            assertTrue(tv.calls.last().second.contains("<Target>0:01:01</Target>"))
        }
    }

    @Test
    fun xmlWithADoctypeIsRefused() {
        val evil = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><root>&x;</root>"""
        assertTrue(runCatching { UpnpXml.parse(evil) }.isFailure)
    }

    @Test
    fun aControlAddressOnAnotherHostIsRefused() {
        assertTrue(runCatching { UpnpRenderer.resolve("http://192.168.1.20:8000/desc.xml", "http://10.0.0.1/ctl") }.isFailure)
        assertEquals("http://192.168.1.20:8000/ctl/avt", UpnpRenderer.resolve("http://192.168.1.20:8000/desc.xml", "/ctl/avt"))
    }

    @Test
    fun aDeviceWithoutAvTransportIsNoTv() {
        val xml = DESCRIPTION.replace("AVTransport", "ContentDirectory")
        assertNull(UpnpRenderer.fromDescription("http://127.0.0.1:1/desc.xml", xml))
    }

    @Test
    fun clocks() {
        assertEquals("1:02:03", UpnpRenderer.clock(3_723_000))
        assertEquals(3_723_000, UpnpRenderer.parseClock("01:02:03.500"))
        assertEquals(0, UpnpRenderer.parseClock("NOT_IMPLEMENTED"))
    }

    private companion object {
        fun envelope(inner: String) = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>$inner</s:Body></s:Envelope>"""

        val FAULT = envelope(
            """<s:Fault><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>710</errorCode>""" +
                """<errorDescription>Seek mode not supported</errorDescription></UPnPError></detail></s:Fault>""",
        )

        const val DESCRIPTION = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0"><device>
<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Télé du salon</friendlyName>
<serviceList>
<service><serviceType>urn:schemas-upnp-org:service:AVTransport:3</serviceType><controlURL>/ctl/avt</controlURL></service>
<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>ctl/rc</controlURL></service>
</serviceList></device></root>"""

        val LOOPBACK = UpnpRenderer.Http.over({ it.isLoopbackAddress }) { it.openConnection() }
    }
}
