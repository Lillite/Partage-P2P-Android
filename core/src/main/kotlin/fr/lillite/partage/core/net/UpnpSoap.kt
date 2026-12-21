package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.PortMapper.MappingException
import fr.lillite.partage.core.readUpTo
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI

/** A UPnP control point found on the box: where to send the SOAP actions, and our address towards it. */
internal class Igd(val controlUrl: String, val serviceType: String, val localAddress: InetAddress)

/** The UPnP IGD transport of [PortMapper]: SOAP actions over HTTP to a device of the local network only. */
internal object UpnpSoap {
    fun portArgs(port: Int, p: MapProtocol) =
        listOf("NewRemoteHost" to "", "NewExternalPort" to port.toString(), "NewProtocol" to p.name)

    /** Base URL and (serviceType, controlURL) of every service a device description lists. */
    fun services(location: String): Pair<String, List<Pair<String, String>>> {
        val doc = secureXml(http(location, null, null))
        val base = doc.getElementsByTagName("URLBase").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: location
        val services = doc.getElementsByTagName("service")
        return base to (0 until services.length).mapNotNull { i ->
            val e = services.item(i) as Element
            val type = e.getElementsByTagName("serviceType").item(0)?.textContent?.trim() ?: return@mapNotNull null
            val ctl = e.getElementsByTagName("controlURL").item(0)?.textContent?.trim() ?: return@mapNotNull null
            type to ctl
        }
    }

    fun soap(dev: Igd, action: String, args: List<Pair<String, String>>): Map<String, String> {
        val body = buildString {
            append("""<?xml version="1.0"?>""").append("\r\n")
            append("""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""")
            append("""<u:$action xmlns:u="${dev.serviceType}">""")
            args.forEach { (k, v) -> append("<$k>").append(escape(v)).append("</$k>") }
            append("</u:$action></s:Body></s:Envelope>")
        }
        val reply = http(dev.controlUrl, body, "\"${dev.serviceType}#$action\"")
        val doc = secureXml(reply)
        val all = doc.getElementsByTagName("*")
        return (0 until all.length).associate { i -> all.item(i).let { (it.localName ?: it.nodeName).substringAfter(':') to it.textContent.trim() } }
    }

    fun http(url: String, body: String?, soapAction: String?): ByteArray {
        fr.lillite.partage.core.LocalHosts.requireSecure(URI(url))
        val c = URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        c.connectTimeout = 3_000
        c.readTimeout = 5_000
        c.instanceFollowRedirects = false
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                c.setRequestProperty("SOAPAction", soapAction)
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = stream?.use { it.readUpTo(256 * 1024) } ?: ByteArray(0)
            if (code !in 200..299) {
                val err = runCatching { secureXml(bytes).getElementsByTagName("errorCode").item(0)?.textContent?.trim()?.toInt() }.getOrNull()
                throw MappingException(UPNP_ERRORS[err]?.let { Texts.get(it) } ?: (Texts.get("net.upnp.http", code) + (err?.let { Texts.get("net.upnp.code", it) } ?: "")), err)
            }
            return bytes
        } finally {
            c.disconnect()
        }
    }

    /** A box's XML, parsed with no DOCTYPE and no entity (XXE): see [SafeXml]. */
    fun secureXml(bytes: ByteArray): org.w3c.dom.Document = SafeXml.parse(bytes)

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** UPnP error codes and the key of their words in [Texts]. */
    private val UPNP_ERRORS = mapOf(
        606 to "net.upnp.error.606", 714 to "net.upnp.error.714", 715 to "net.upnp.error.715",
        716 to "net.upnp.error.716", 718 to "net.upnp.error.718",
        724 to "net.upnp.error.724", 725 to "net.upnp.error.725",
        // WANIPv6FirewallControl
        701 to "net.upnp.error.701", 702 to "net.upnp.error.702",
        703 to "net.upnp.error.703", 704 to "net.upnp.error.704",
        705 to "net.upnp.error.705", 706 to "net.upnp.error.706", 709 to "net.upnp.error.709",
    )
}
