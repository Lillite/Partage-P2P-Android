package fr.lillite.partage

import fr.lillite.partage.core.CrashStreak
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.core.security.PrivateStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** CF-80: private data sealed with a key of the Android Keystore, before any store reads its file. */
internal fun openVault() {
    runCatching {
        val k = KeystoreSealer("partage-donnees-privees")
        PrivateStore.sealer = object : PrivateStore.Sealer {
            override fun seal(plain: ByteArray) = k.seal(plain)
            override fun open(sealed: ByteArray) = k.open(sealed)
        }
    }.onFailure { Journal.w("Appli", "Coffre Android indisponible : données privées écrites en clair (${it.message})") }
}

/** PN-20: one isolated crash changes nothing; the torrents come back paused after a second close one. */
internal fun followCrashes(app: PartageApp) {
    app.engines.torrent.startPaused = app.crashes.startMode == StartMode.CAREFUL
    app.io.launch {
        delay(CrashStreak.STABLE_MS)
        app.crashes.stable()
    }
}
