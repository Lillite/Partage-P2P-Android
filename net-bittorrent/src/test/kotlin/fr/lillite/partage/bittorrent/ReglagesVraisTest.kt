package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.settings_pack.int_types

/** OPT-15 : ce que l'écran des réglages accepte est ce que le moteur applique, sans plafond caché. */
class ReglagesVraisTest {
    private fun number(key: String) = BtSettingsCatalog.items.single { it.key == key } as SettingItem.Number
    private fun engine(s: BtSettings, type: int_types): Int = s.toSettingsPack().getInteger(type.swigValue())
    private fun SettingsPack.getInteger(k: Int): Int = swig().get_int(k)

    @Test fun rateLimitsGoFarPastTenMebibytes() {
        val acts = mapOf("downloadLimit" to int_types.download_rate_limit, "uploadLimit" to int_types.upload_rate_limit)
        for (key in listOf("downloadLimit", "uploadLimit", "altDownloadLimit", "altUploadLimit")) {
            val item = number(key)
            // 100 MiB/s : refusé avant, le champ s'arrêtait à 9 765 Kio/s
            val s = item.set(BtSettings(), item.stored(102_400)!!)
            assertEquals(key, 104_857_600, item.get(s))
            acts[key]?.let { assertEquals("$key, moteur", 104_857_600, engine(s, it)) }
            // le plus haut : 2 Gio/s moins 1 Kio/s, jamais négatif dans le moteur
            val top = item.set(BtSettings(), item.stored(2_097_151)!!)
            acts[key]?.let { assertEquals("$key, maximum", 2_147_482_624, engine(top, it)) }
            assertNull("$key au-delà", item.stored(2_097_152))
            // 4 194 305 Kio/s redevenait 1 Kio/s en 32 bits, et passait le contrôle
            assertNull("$key, débordement", item.stored(4_194_305))
        }
        for (key in listOf("slowDownRate", "slowUpRate")) assertEquals(key, 102_400_000, number(key).stored(100_000))
        // déjà en Kio/s : son plafond ne change pas
        assertEquals(100_000, number("triblerRelayCeilingKiB").max)
        // limites tapées pour un tracker ou un groupe
        assertEquals(listOf(0, 0, 1024, 2_147_482_624, 2_147_482_624), listOf(-5L, 0L, 1L, 2_097_152L, 4_194_305L).map { BtSettings.rateBytes(it) })
    }

    @Test fun peersContactedAtStartShowWhatTheEngineTakes() {
        val item = number("torrentConnectBoost")
        assertEquals(255, item.max)
        assertEquals(255, engine(item.set(BtSettings(), item.max), int_types.torrent_connect_boost))
        // une valeur enregistrée plus haut est gardée, et montrée comme elle s'applique
        val saved = BtSettings(torrentConnectBoost = 1000)
        assertEquals(255, item.get(saved))
        assertEquals(255, engine(saved, int_types.torrent_connect_boost))
        assertEquals(1000, number("connectionsLimit").set(saved, 700).torrentConnectBoost)
    }

    @Test fun theLongestWriteQueueDoesNotOverflow() {
        val item = number("maxQueuedDiskMiB")
        assertEquals(2047, item.max)
        assertEquals(2_146_435_072, engine(item.set(BtSettings(), item.max), int_types.max_queued_disk_bytes))
        // 2 048 enregistré avant donnait une taille négative au moteur
        val saved = BtSettings(maxQueuedDiskMiB = 2048)
        assertEquals(2047, item.get(saved))
        assertEquals(2_146_435_072, engine(saved, int_types.max_queued_disk_bytes))
        assertEquals(2048, number("connectionsLimit").set(saved, 700).maxQueuedDiskMiB)
    }
}
