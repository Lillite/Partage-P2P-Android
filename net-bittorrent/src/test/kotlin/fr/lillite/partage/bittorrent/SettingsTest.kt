package fr.lillite.partage.bittorrent

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.string_types

class SettingsTest {
    private fun int(s: BtSettings, k: int_types) = s.toSettingsPack().swig().get_int(k.swigValue())
    private fun bool(s: BtSettings, k: bool_types) = s.toSettingsPack().swig().get_bool(k.swigValue())
    private fun str(s: BtSettings, k: string_types) = s.toSettingsPack().swig().get_str(k.swigValue())

    @Test fun screenshotSettingsReachTheEngine() {
        val off = BtSettings(dht = false, lsd = false, utpIncoming = false, utpOutgoing = false, upnp = false, natpmp = false,
            seedingOutgoingConnections = false, validateHttpsTrackers = false)
        assertFalse(bool(off, bool_types.enable_dht))
        assertFalse(bool(off, bool_types.enable_lsd))
        assertFalse(bool(off, bool_types.enable_incoming_utp))
        assertFalse(bool(off, bool_types.enable_outgoing_utp))
        assertFalse(bool(off, bool_types.enable_upnp))
        assertFalse(bool(off, bool_types.enable_natpmp))
        assertFalse(bool(off, bool_types.seeding_outgoing_connections))
        assertFalse(bool(off, bool_types.validate_https_trackers))
        val on = BtSettings()
        assertTrue(bool(on, bool_types.enable_dht))
        assertTrue(bool(on, bool_types.validate_https_trackers))
    }

    @Test fun limitsAndQueue() {
        val s = BtSettings(downloadLimit = 500_000, uploadLimit = 100_000, connectionsLimit = 321, activeDownloads = 7)
        assertEquals(500_000, int(s, int_types.download_rate_limit))
        assertEquals(100_000, int(s, int_types.upload_rate_limit))
        assertEquals(321, int(s, int_types.connections_limit))
        assertEquals(7, int(s, int_types.active_downloads))
        assertEquals(-1, int(s.copy(queueing = false), int_types.active_downloads))
    }

    @Test fun portInterfaceAndIpVersion() {
        assertEquals("0.0.0.0:6881,[::]:6881", str(BtSettings(listenPort = 6881), string_types.listen_interfaces))
        assertEquals("0.0.0.0:6881", str(BtSettings(listenPort = 6881, ipVersion = IpVersion.IPV4), string_types.listen_interfaces))
        assertEquals("tun0:6881", str(BtSettings(listenPort = 6881, networkInterface = "tun0"), string_types.listen_interfaces))
    }

    @Test fun encryptionAndProxy() {
        assertEquals(2, int(BtSettings(encryption = Encryption.DISABLED), int_types.out_enc_policy))
        assertEquals(0, int(BtSettings(encryption = Encryption.REQUIRED), int_types.out_enc_policy))
        val p = BtSettings(proxyType = ProxyType.SOCKS5, proxyHost = "10.0.0.1", proxyPort = 1080, proxyUser = "a", proxyPassword = "b")
        assertEquals(3, int(p, int_types.proxy_type))
        assertEquals("10.0.0.1", str(p, string_types.proxy_hostname))
        assertEquals(1080, int(p, int_types.proxy_port))
    }

    @Test fun maxSpeedProfileIsSizedForHighEndPhones() {
        val max = BtSettings.preset(BtProfile.MAX_SPEED)
        val balanced = BtSettings.preset(BtProfile.BALANCED)
        assertTrue(max.connectionsLimit > balanced.connectionsLimit)
        assertTrue(max.maxQueuedDiskMiB > balanced.maxQueuedDiskMiB)
        assertEquals(BtProfile.MAX_SPEED, BtProfile.recommended(16L shl 30))
        assertEquals(BtProfile.BALANCED, BtProfile.recommended(4L shl 30))
        // Switching profile keeps the user's own choices.
        val mine = BtSettings(encryption = Encryption.REQUIRED, dht = false).withProfile(BtProfile.MAX_SPEED)
        assertEquals(Encryption.REQUIRED, mine.encryption)
        assertFalse(mine.dht)
        assertEquals(2000, mine.connectionsLimit)
        assertTrue(mine.multipleConnectionsPerIp)
    }

    @Test fun rawOverridesReachAnySetting() {
        assertTrue(RawSettings.all.size > 150)
        val s = BtSettings(rawOverrides = mapOf("unchoke_interval" to "7", "enable_dht" to "false", "user_agent" to "test", "inconnu" to "1"))
        assertEquals(7, int(s, int_types.unchoke_interval))
        assertFalse(bool(s, bool_types.enable_dht))
        assertEquals("test", str(s, string_types.user_agent))
    }

    @Test fun settingsSurviveJson() {
        val s = BtSettings.preset(BtProfile.MAX_SPEED).copy(rawOverrides = mapOf("a" to "b"), proxyType = ProxyType.HTTP)
        val json = Json { encodeDefaults = true }
        assertEquals(s, json.decodeFromString(BtSettings.serializer(), json.encodeToString(BtSettings.serializer(), s)))
    }
}

class MetaStoreTest {
    @org.junit.Test fun categoriesAndTagsPersist() {
        val f = java.nio.file.Files.createTempFile("meta", ".json").toFile()
        val a = MetaStore(f)
        a.update("x") { it.copy(category = "Films", tags = setOf("4K", "VF")) }
        a.update("y") { it.copy(category = "Musique") }
        val b = MetaStore(f)
        org.junit.Assert.assertEquals("Films", b["x"].category)
        org.junit.Assert.assertEquals(setOf("4K", "VF"), b.tags)
        org.junit.Assert.assertEquals(setOf("Films", "Musique"), b.categories)
        b.remove("x")
        org.junit.Assert.assertEquals(setOf("Musique"), MetaStore(f).categories)
        f.delete()
    }
}

class CatalogTest {
    /** Every setting stored in BtSettings has a line in the settings screens (except internal ones). */
    @org.junit.Test fun everyFieldIsInTheScreens() {
        val fields = BtSettings.serializer().descriptor.let { d -> (0 until d.elementsCount).map { d.getElementName(it) } }.toSet()
        // activeRev: RS-92 migration counter (withMeasuredActive); connectRev: OPT-13 (withFasterConnects); startResolved: never saved; not settings the user changes
        val internal = setOf("profile", "rawOverrides", "shareRatioLimit", "seedingOutgoingConnections", "activeRev", "connectRev", "startResolved")
        // groups that have their own pages (Réglages › Outils), tested there
        val ownPages = setOf("organize", "automation")
        val covered = BtSettingsCatalog.items.map { it.key }.toSet() + setOf("seedingOutgoingConnections") + ownPages
        val missing = fields - internal - covered - setOf("shareRatioPercent")
        org.junit.Assert.assertEquals("Réglages sans écran : $missing", emptySet<String>(), missing)
        org.junit.Assert.assertEquals(BtSettingsCatalog.items.size, BtSettingsCatalog.items.map { it.key }.toSet().size)
    }

    /** Changing each setting through its screen line really changes the stored value, and Rétablir undoes it. */
    @org.junit.Test fun everyItemChangesAndResets() {
        val base = BtSettings()
        for (item in BtSettingsCatalog.items) {
            val changed = when (item) {
                is SettingItem.Bool -> item.set(base, !item.get(base))
                is SettingItem.Number -> item.set(base, if (item.get(base) == item.max) item.min else item.max)
                is SettingItem.Choice -> item.set(base, (item.get(base) + 1) % item.options.size)
                is SettingItem.Text -> item.set(base, "x:1")
            }
            org.junit.Assert.assertNotEquals(item.key, base, changed)
            org.junit.Assert.assertFalse(item.key, item.isDefault(changed, base))
            org.junit.Assert.assertTrue(item.key, item.isDefault(item.reset(changed, base), base))
            changed.toSettingsPack() // every value must reach the engine without error
        }
    }

    @org.junit.Test fun searchFindsScreenshotSettings() {
        org.junit.Assert.assertTrue(BtSettingsCatalog.search("upnp").any { it.key == "upnp" })
        org.junit.Assert.assertTrue(BtSettingsCatalog.search("certificat").any { it.key == "validateHttpsTrackers" })
    }
}
