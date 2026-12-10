package fr.lillite.partage.i2p

/**
 * The i2pd router in libi2pd4j.so (native/i2pd/jni.cpp). Functions returning a String give
 * null on success and the reason otherwise. [init] works once per process: the app runs the
 * router in a process of its own and ends that process to stop it for good.
 */
object I2pdNative {
    init {
        val path = System.getProperty("i2pd4j.jni.path", "")
        if (path.isNotEmpty()) System.load(path) else System.loadLibrary("i2pd4j")
    }

    @JvmStatic external fun version(): String
    @JvmStatic external fun init(dataDir: String, args: Array<String>): String?
    @JvmStatic external fun start(): String?
    @JvmStatic external fun stop()
    @JvmStatic external fun setOnline(online: Boolean)
    /** Fills [out] (14 values, order of [I2pStatus.from]); false while the router is not running. */
    @JvmStatic external fun status(out: LongArray): Boolean
}
