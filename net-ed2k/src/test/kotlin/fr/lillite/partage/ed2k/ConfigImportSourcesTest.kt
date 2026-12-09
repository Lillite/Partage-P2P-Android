package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ConfigImportSourcesTest {
    @Test fun staticServersDat() {
        val l = ConfigImport.staticServers("# eMule\n176.123.5.89:4725,1,eMule Sunrise\nsrv.example.org:4242,2\nmauvais\n1.2.3.4:0,0,x\n")
        assertEquals(listOf("176.123.5.89:4725", "srv.example.org:4242"), l.map { it.id })
        assertEquals(ServerPriority.HIGH, l[0].priority); assertEquals("eMule Sunrise", l[0].name)
        assertEquals(ServerPriority.LOW, l[1].priority)
        assertTrue(l.all { it.static && it.origin == ServerOrigin.USER })
    }

    @Test fun addressesDat() {
        assertEquals(
            listOf("https://upd.emule-security.org/server.met", "http://www.gruk.org/server.met"),
            ConfigImport.addresses("https://upd.emule-security.org/server.met\n\nhttp://www.gruk.org/server.met\nftp://x\njavascript:alert(1)\n"),
        )
    }

    @Test fun emfriendsMet() {
        val name = "Ami".toByteArray()
        val b = ByteBuffer.allocate(5 + 34 + 4 + 3 + name.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0x0E).putInt(1)
        b.put(ByteArray(16) { 1 }).put(byteArrayOf(80, 1, 2, 3)).putShort(4662).putInt(0).putInt(0).putInt(1)
        b.put(0x82.toByte()).put(0x01).putShort(name.size.toShort()).put(name)
        val f = ConfigImport.friends(b.array()).single()
        assertEquals("Ami", f.name); assertEquals("80.1.2.3", f.host); assertEquals(4662, f.port)
        assertEquals("01".repeat(16), f.userHash)
    }
}
