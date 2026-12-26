package fr.lillite.partage.core.net

import java.net.InetAddress

/**
 * This device's own address, in IPv4 (DG-34). `InetAddress.getLoopbackAddress()` answers « ::1 » on
 * Android and 127.0.0.1 on a PC: a server opened on it was unreachable there at the 127.0.0.1 written
 * in its links, and a client could not reach the IPv4 services of the app (I2P's SAM bridge, eMule's
 * port, Tribler's SOCKS5 port). Every internal connection of the app uses this address instead.
 */
object Loopback {
    val IPV4: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
}
