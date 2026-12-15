package fr.lillite.partage.core.net

import fr.lillite.partage.core.net.PortMapper.MappingException
import fr.lillite.partage.core.readUpTo
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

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
                throw MappingException(UPNP_ERRORS[err] ?: "réponse HTTP $code" + (err?.let { " (erreur UPnP $it)" } ?: ""), err)
            }
            return bytes
        } finally {
            c.disconnect()
        }
    }

    fun secureXml(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(ByteArrayInputStream(bytes))

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val UPNP_ERRORS = mapOf(
        606 to "action non autorisée", 714 to "aucune redirection de ce port", 715 to "adresse distante non prise en charge",
        716 to "port externe non pris en charge", 718 to "port déjà redirigé vers un autre appareil",
        724 to "port interne et externe doivent être égaux", 725 to "baux permanents seulement",
        // WANIPv6FirewallControl
        701 to "plus de place pour d'autres ouvertures", 702 to "pare-feu IPv6 coupé (rien à faire)",
        703 to "la box interdit l'ouverture du pare-feu IPv6 (réglage de la box)", 704 to "ouverture inconnue",
        705 to "protocole non pris en charge", 706 to "port interne obligatoire", 709 to "aucun trafic reçu",
    )
}
