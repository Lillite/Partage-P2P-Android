package fr.lillite.partage

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import fr.lillite.partage.i2p.I2pConfig
import fr.lillite.partage.i2p.I2pRouter
import java.io.File
import kotlin.concurrent.thread

/**
 * The built-in I2P router (i2pd), in a process of its own (":i2p"): i2pd can start only once per
 * process, so turning it off ends that process. The transfer service binds to it while I2P is on,
 * which gives this process the same priority as the transfers.
 */
class I2pService : Service() {
    /** Why i2pd did not start, for Réglages › Tous les réseaux (RX); null while all is well. */
    @Volatile private var startError: String? = null

    /**
     * RX-14: the router runs in its own process, so its state is asked through the binder the
     * transfer service already holds: [CODE_STATUS] answers [fr.lillite.partage.networks.I2pStatusCodec.encode] of [I2pRouter.status].
     */
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == CODE_NETWORK) {
                // the app's view of the network (the router's process has no callback of its own)
                when (data.readInt()) {
                    NETWORK_LOST -> I2pRouter.setOnline(false)
                    NETWORK_CHANGED -> I2pRouter.networkChanged()
                    else -> I2pRouter.setOnline(true)
                }
                return true
            }
            if (code != CODE_STATUS || reply == null) return super.onTransact(code, data, reply, flags)
            reply.writeString(startError)
            reply.writeLongArray(fr.lillite.partage.networks.I2pStatusCodec.encode(runCatching { I2pRouter.status() }.getOrNull()))
            return true
        }
    }

    override fun onBind(intent: Intent): IBinder {
        val config = I2pConfig(
            bandwidthKBps = intent.getIntExtra(EXTRA_BANDWIDTH, 512),
            sharePercent = intent.getIntExtra(EXTRA_SHARE, 50),
            transit = intent.getBooleanExtra(EXTRA_TRANSIT, true),
            port = intent.getIntExtra(EXTRA_PORT, 0),
        )
        if (!I2pRouter.running) thread(name = "i2pd-start") {
            val dir = File(filesDir, "i2pd")
            copyCertificates(dir)
            // A slow reseed no longer holds this thread nor the stop: the start ends alone.
            // RX-14: its late result (null = started) is the error shown in Tous les réseaux
            val error = runCatching {
                I2pRouter.start(dir, config) { late ->
                    startError = late
                    if (late != null) android.util.Log.e("I2P", "Routeur I2P : $late")
                }
            }.getOrElse { it.message ?: it.toString() }
            if (error == I2pRouter.STARTING) {
                android.util.Log.i("I2P", "Routeur I2P : démarrage en cours (reseed)")
            } else {
                startError = error
                if (error != null) android.util.Log.e("I2P", "Routeur I2P : $error")
            }
        }
        return binder
    }

    /** i2pd checks reseed downloads and router families against the certificates it ships with. */
    private fun copyCertificates(dir: File) {
        val target = File(dir, "certificates")
        fun copy(path: String, to: File) {
            val children = assets.list(path).orEmpty()
            if (children.isEmpty()) {
                to.parentFile?.mkdirs()
                assets.open(path).use { input -> to.outputStream().use { input.copyTo(it) } }
            } else children.forEach { copy("$path/$it", File(to, it)) }
        }
        runCatching { copy("i2pd/certificates", target) }
    }

    override fun onUnbind(intent: Intent): Boolean {
        // No stop in place (i2pd cannot start again in this process): the process ends, and
        // the router with it, after giving i2pd a moment to save its router list.
        thread(name = "i2pd-stop") {
            runCatching { I2pRouter.stop() }
            Process.killProcess(Process.myPid())
        }
        return false
    }

    companion object {
        const val EXTRA_BANDWIDTH = "bandwidth"
        const val EXTRA_SHARE = "share"
        const val EXTRA_TRANSIT = "transit"
        const val EXTRA_PORT = "port"

        /** Binder transaction that reads the router's state (first user code). */
        const val CODE_STATUS = IBinder.FIRST_CALL_TRANSACTION

        /** Binder transaction that says the phone's network: [NETWORK_UP], [NETWORK_LOST] or [NETWORK_CHANGED]. */
        const val CODE_NETWORK = IBinder.FIRST_CALL_TRANSACTION + 1
        const val NETWORK_UP = 0
        const val NETWORK_LOST = 1
        const val NETWORK_CHANGED = 2
    }
}
