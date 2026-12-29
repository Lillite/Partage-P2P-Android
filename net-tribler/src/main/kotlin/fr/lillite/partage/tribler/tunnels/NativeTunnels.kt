package fr.lillite.partage.tribler.tunnels

/**
 * LH-13: the tunnel engine (ipv8-rust-tunnels, compiled into « libpartagetunnels »), seen from
 * Kotlin. A handle is one engine: its UDP socket, its circuits, its SOCKS5 servers. Every call
 * takes the handle; [close] frees it, after which it must never be used again ([TunnelTransport]
 * makes sure of that). A call that fails in the engine or in JNI throws IllegalStateException.
 */
internal object NativeTunnels {
    /** Packets of the socket that are not tunnel cells (the communities' own). */
    interface Receiver {
        fun onPacket(ip: String, port: Int, data: ByteArray)

        /** LH-15: a hidden seeder of [infohash] reached by an end-to-end circuit, at a virtual [ip]:[port] to dial by SOCKS5. */
        fun onSeeder(infohash: ByteArray, ip: String, port: Int)
    }

    @Volatile private var loaded: Throwable? = null

    @Volatile private var tried = false

    /** Loads the library once; the cause when it cannot be loaded (the app then runs without tunnels). */
    @Synchronized fun load(): Throwable? {
        if (!tried) {
            tried = true
            loaded = runCatching { System.loadLibrary(LIBRARY) }.exceptionOrNull()
        }
        return loaded
    }

    /** Opens an engine on a socket of its own, at [ip]:[port] (tests, the computer version). */
    @JvmStatic external fun open(ip: String, port: Int, receiver: Receiver): Long

    /** Opens an engine on a socket the app opened (bound to the chosen network); [fd] is the engine's from now on. */
    @JvmStatic external fun openFd(fd: Int, receiver: Receiver): Long

    @JvmStatic external fun localPort(handle: Long): Int

    @JvmStatic external fun send(handle: Long, ip: String, port: Int, data: ByteArray): Boolean

    /** Starts the tunnel community: our key (« LibNaCLSK: »), its 22-byte prefix, how many circuits, our flags. */
    @JvmStatic external fun start(handle: Long, key: ByteArray, prefix: ByteArray, minCircuits: Int, maxCircuits: Int, flags: Int): Boolean

    /** The peers circuits may go through (replaces the previous list); returns how many were taken. */
    @JvmStatic external fun setPeers(handle: Long, ips: Array<String>, ports: IntArray, keys: Array<ByteArray>, flags: IntArray): Int

    @JvmStatic external fun setWan(handle: Long, ip: String, port: Int)

    /** LH-16: what we do for others now (relay, exits); 0: the engine ignores every circuit others ask of us. */
    @JvmStatic external fun setFlags(handle: Long, flags: Int)

    /** A SOCKS5 server on 127.0.0.1:[port] (0: any) whose traffic goes through [hops] relays; returns its port. */
    @JvmStatic external fun socks5(handle: Long, port: Int, hops: Int): Int

    /** An anonymous download or seed of [infohash] (20 bytes) through hidden services. */
    @JvmStatic external fun joinSwarm(handle: Long, infohash: ByteArray, hops: Int, seeding: Boolean): Boolean

    @JvmStatic external fun leaveSwarm(handle: Long, infohash: ByteArray)

    /** What runs, as JSON: running, ready, building, hidden, relays, exits, peers. */
    @JvmStatic external fun counts(handle: Long): String

    /**
     * Stops the engine and frees [handle]. Always called (TunnelTransport.close): the engine's threads
     * stay attached to the JVM until then, and on a computer an engine never closed keeps the JVM
     * from exiting at the end of main.
     */
    @JvmStatic external fun close(handle: Long, timeoutSecs: Int)

    const val LIBRARY = "partagetunnels"
}
