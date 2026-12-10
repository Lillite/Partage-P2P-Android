package fr.lillite.partage.search

import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** What the maintainer's diagnostic of 9 Dec. showed (Nyaa 400, filters asked as keys, TLS failures, AnimeTosho moved). */
class DiagnosticFixesTest {
    private val nyaaLike = """
        id: nyaalike
        name: NyaaLike
        type: public
        links:
          - https://nyaa.example/
        caps:
          categories:
            1_0: TV/Anime
          modes:
            search: [q]
        settings:
          - name: cat-id
            type: select
            default: 0_0
            options:
              0_0: All
              1_2: English
          - name: answer
            type: checkbox
            default: yes
          - name: uploader
            type: text
            label: Filter by Uploader
          - name: apikey
            type: text
            label: API Key (Optional)
        search:
          paths:
            - path: /
              inputs:
                q: "{{ .Keywords }}"
          inputs:
            c: "{{ .Config.cat-id }}"
            u: "{{ .Config.uploader }}"
            k: "{{ .Config.apikey }}"
          rows:
            selector: tr
          fields:
            title:
              selector: a
    """.trimIndent()

    @Test fun yamlReadsLikeProwlarr() {
        val d = CardigannDefinition.parse(nyaaLike)
        // YAML 1.1 read 0_0 as the number 0, and Nyaa answered 400
        val url = CardigannSource(d).requests(SearchQuery("multi"), 0).single().url
        assertTrue(url, url.contains("c=0_0"))
        assertEquals("0_0", d.settings.first()["default"])
        assertEquals("yes", d.settings[1]["default"]) // a word, not a boolean, as in YAML 1.2
    }

    @Test fun filtersAndOptionalKeysAreNeverAsked() {
        assertEquals(emptyList<String>(), CardigannDefinition.parse(nyaaLike).requiredFields)
        val priv = CardigannDefinition.parse(nyaaLike.replace("type: public", "type: private")
            .replace("    k: \"{{ .Config.apikey }}\"", "    k: \"{{ .Config.apikey }}\"\n    p: \"{{ .Config.passkey }}\"")
            .replace("  - name: apikey\n    type: text\n    label: API Key (Optional)", "  - name: apikey\n    type: text\n    label: API Key (Optional)\n  - name: passkey\n    type: text\n    label: Passkey"))
        assertEquals(listOf("passkey"), priv.requiredFields)
    }

    @Test fun httpOnlySiteIsNotOnByDefault() {
        assertFalse("mixtapetorrent" in CardigannCatalog.DEFAULT_ON)
    }

    @Test fun animeToshoUsesItsNewAddress() {
        val src = RssSources.animeTosho()
        assertTrue(src is TorznabSource)
        assertEquals("AnimeTosho (anime)", src.name) // same name: a user's « off » still applies
    }

    @Test fun operatorRedirectIsTriedAgainThroughEncryptedDns() {
        MockWebServer().use { doh ->
            fun answer(ip: String) = """{"Status":0,"Answer":[{"name":"ebb.la","type":1,"TTL":120,"data":"$ip"}]}"""
            doh.enqueue(MockResponse.Builder().body(answer("198.51.100.4")).build())
            doh.enqueue(MockResponse.Builder().body("""{"Status":0}""").build())
            doh.start()
            // the operator answers with its own server, not a sinkhole
            val operator = Dns { listOf(InetAddress.getByName("203.0.113.9")) }
            val dns = FallbackDns(listOf(doh.url("/dns-query").toString()), operator)
            assertEquals("203.0.113.9", dns.lookup("ebb.la")[0].hostAddress)
            assertTrue(dns.distrust("ebb.la"))
            assertEquals("198.51.100.4", dns.lookup("ebb.la")[0].hostAddress)
            assertFalse(dns.distrust("ebb.la")) // once: no loop
        }
    }

    @Test fun sameAnswerMeansTheSiteItselfIsAtFault() {
        MockWebServer().use { doh ->
            doh.enqueue(MockResponse.Builder().body("""{"Status":0,"Answer":[{"name":"x","type":1,"TTL":120,"data":"192.0.2.5"}]}""").build())
            doh.enqueue(MockResponse.Builder().body("""{"Status":0}""").build())
            doh.start()
            val dns = FallbackDns(listOf(doh.url("/dns-query").toString()), Dns { listOf(InetAddress.getByName("192.0.2.5")) })
            assertFalse(dns.distrust("www.mixtapetorrent.com"))
        }
    }

    @Test fun tlsFailuresAreSaidPlainly() {
        val old = Http.tlsError("www.mixtapetorrent.com", javax.net.ssl.SSLHandshakeException(
            "Read error: ssl=0xb4: Failure in SSL library\nerror:100000f0:SSL routines:OPENSSL_internal:UNSUPPORTED_PROTOCOL"))
        assertTrue(old.message!!, old.message!!.contains("TLS 1.0 ou 1.1"))
        val other = Http.tlsError("ebb.la", javax.net.ssl.SSLPeerUnverifiedException("Hostname ebb.la not verified:"))
        assertTrue(other.message!!, other.message!!.contains("autre adresse"))
    }
}
