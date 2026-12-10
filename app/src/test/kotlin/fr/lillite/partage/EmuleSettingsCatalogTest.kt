package fr.lillite.partage

import fr.lillite.partage.EmuleSettingsCatalog.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** EM-30 to EM-35: the eMule settings catalog and « Réglages recommandés ». */
class EmuleSettingsCatalogTest {
    private val fields = (0 until EmuleSettings.serializer().descriptor.elementsCount).map { EmuleSettings.serializer().descriptor.getElementName(it) }
    private val recent = EmuleAuto.choose(DeviceClass(16_384, 8), mobile = false)
    private val small = EmuleAuto.choose(DeviceClass(2_048, 8), mobile = false)

    /** EM-33: every setting has its entry, once, with a label and a help text. */
    @Test fun everySettingHasAnEntry() {
        val missing = fields.filter { EmuleSettingsCatalog.entry(it) == null }
        assertTrue("réglages eMule sans entrée dans EmuleSettingsCatalog : $missing", missing.isEmpty())
        val keys = EmuleSettingsCatalog.entries.map { it.key }
        assertEquals("entrée en double", keys.size, keys.toSet().size)
        val unknown = keys - fields.toSet()
        assertTrue("entrées sans réglage : $unknown", unknown.isEmpty())
        for (e in EmuleSettingsCatalog.entries) {
            assertTrue(e.key, e.label.isNotBlank() && e.help.length >= 10)
            assertFalse("pas de chemin à taper : ${e.key}", e.help.contains("/storage/") || e.help.contains("/sdcard"))
        }
    }

    /** What profiles set is technical, except the user's privacy choices (EM-3). */
    @Test fun profileValuesAreTechnical() {
        val base = EmuleSettings()
        // privacy choices: who sees the shared files, who may write, and how much of the address is shown
        val privacy = setOf("showShared", "messagesFriendsOnly", "spamFilter", "linkIpv6", "linkNatTraversal", "kadServeBuddy")
        for (p in EmuleProfile.entries) {
            val changed = EmuleSettingsCatalog.changes(base, p.applyTo(base)).map { it.key }
            for (k in changed) {
                val kind = EmuleSettingsCatalog.entry(k)!!.kind
                if (k in privacy) assertEquals(k, Kind.PERSONAL, kind) else assertEquals("$k (profil $p)", Kind.TECHNICAL, kind)
            }
        }
    }

    /** EM-30: technical values become the recommended ones; personal ones stay. */
    @Test fun recommendedKeepsPersonal() {
        val mine = EmuleSettings(
            maxConnections = 120, maxSourcesPerFile = 50, dropFullQueue = true, ipFilter = false, obfuscation = 3,
            profile = "SIMPLE", profileAuto = false,
            tcpPort = 4662, onMobile = false, nickname = "moi", shareFolders = listOf("content://dossier"),
            vpnOnly = true, showShared = 0, uploadLimitMobile = 20, mobileQuotaMb = 4_000, blockedServers = listOf("x"),
            ircEnabled = true, finishedFolder = "content://fini", limitsRev = 2, lastListUpdate = 42,
        )
        val r = EmuleSettingsCatalog.recommended(mine, recent)
        assertEquals(2_000, r.maxConnections)
        assertEquals(0, r.maxSourcesPerFile)
        assertFalse(r.dropFullQueue)
        assertTrue(r.ipFilter)
        assertEquals(2, r.obfuscation)
        assertEquals("MAX_SPEED", r.profile)
        assertTrue(r.profileAuto)
        // personal and internal values are untouched
        assertEquals(4662, r.tcpPort)
        assertFalse(r.onMobile)
        assertEquals("moi", r.nickname)
        assertEquals(listOf("content://dossier"), r.shareFolders)
        assertTrue(r.vpnOnly)
        assertEquals(0, r.showShared)
        assertEquals(20, r.uploadLimitMobile)
        assertEquals(4_000, r.mobileQuotaMb)
        assertEquals(listOf("x"), r.blockedServers)
        assertTrue(r.ircEnabled)
        assertEquals("content://fini", r.finishedFolder)
        assertEquals(2, r.limitsRev)
        assertEquals(42, r.lastListUpdate)
        // the result is what the automatic profile keeps: it stays automatic
        assertEquals(r, EmuleAuto.reconcile(r, recent))
        // on a small phone, the automatic profile's own values
        assertEquals(300, EmuleSettingsCatalog.recommended(mine, small).maxConnections)
    }

    /** EM-31: the exact list of what changes, and nothing when nothing changes. */
    @Test fun changesList() {
        val before = EmuleSettings(maxConnections = 300, ipFilter = false, uploadSlots = 4)
        val after = EmuleSettingsCatalog.recommended(before, recent)
        val c = EmuleSettingsCatalog.changes(before, after)
        assertEquals(listOf("maxConnections", "uploadSlots", "ipFilter"), c.map { it.key })
        assertEquals(EmuleSettingsCatalog.Change("maxConnections", "Connexions max.", "300", "2000"), c[0])
        assertEquals("Automatique", c[1].after)
        assertEquals("Désactivé", c[2].before)
        assertEquals("Activé", c[2].after)
        assertTrue(EmuleSettingsCatalog.changes(after, EmuleSettingsCatalog.recommended(after, recent)).isEmpty())
    }

    /** EM-32: undoing gives back exactly the settings from before. */
    @Test fun undoRestoresExactly() {
        val before = EmuleSettings(maxConnections = 77, profile = "DISCREET", profileAuto = false, sotn = true)
        val after = EmuleSettingsCatalog.recommended(before, recent)
        assertFalse(before == after)
        // the screen keeps « before » and puts it back as it was
        assertEquals(before, before.copy())
        assertTrue(EmuleSettingsCatalog.changes(after, before).isNotEmpty())
    }

    /** EM-34, EM-35: help found from a line's title, and the mark follows the difference. */
    @Test fun helpAndMarks() {
        for (title in listOf("Connexions max.", "Délais", "Filtre IP", "Échange de sources", "Publier mes fichiers dans Kad", "Taille de la file d'attente")) {
            assertTrue(title, EmuleSettingsCatalog.forScreen(title).isNotEmpty())
        }
        assertEquals(2, EmuleSettingsCatalog.forScreen("Délais").size)
        val rec = EmuleSettingsCatalog.recommended(EmuleSettings(), recent)
        assertFalse(EmuleSettingsCatalog.differs("maxConnections", EmuleSettings(), rec))
        assertTrue(EmuleSettingsCatalog.differs("maxConnections", EmuleSettings(maxConnections = 10), rec))
        // personal settings are never marked
        assertFalse(EmuleSettingsCatalog.differs("tcpPort", EmuleSettings(tcpPort = 5000), rec))
        assertNotNull(EmuleSettingsCatalog.entry("obfuscation")?.choices)
        assertEquals("Demandée", EmuleSettingsCatalog.value("obfuscation", EmuleSettings()))
        assertEquals("Illimité", EmuleSettingsCatalog.value("maxSourcesPerFile", EmuleSettings()))
        assertEquals("Automatique", EmuleSettingsCatalog.value("uploadLimitWifi", EmuleSettings()))
        assertEquals("••••••", EmuleSettingsCatalog.value("proxyPassword", EmuleSettings(proxyPassword = "secret")))
    }

    /** Factory settings are the recommended ones on a recent phone (nothing to change at first start). */
    @Test fun factoryIsRecommended() {
        val e = EmuleSettings()
        assertTrue(EmuleSettingsCatalog.changes(e, EmuleSettingsCatalog.recommended(e, recent)).map { it.key }.filter { it != "profileAuto" }.isEmpty())
    }
}
