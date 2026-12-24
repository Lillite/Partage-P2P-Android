package fr.lillite.partage.tribler

import java.net.InetSocketAddress

/**
 * LH-2: the walker's messages (py-ipv8 messaging/payload.py), old IPv4 form and « new style » with
 * IPv6. Each one carries the global time (Q) first. connection type: « unknown » (0, 0).
 */
object Discovery {
    const val INTRO_REQUEST = 246
    const val INTRO_RESPONSE = 245
    const val PUNCTURE_REQUEST = 250
    const val PUNCTURE = 249
    const val NEW_INTRO_REQUEST = 234
    const val NEW_INTRO_RESPONSE = 233
    const val NEW_PUNCTURE_REQUEST = 232
    const val NEW_PUNCTURE = 231

    data class IntroRequest(
        val destination: InetSocketAddress,
        val sourceLan: InetSocketAddress,
        val sourceWan: InetSocketAddress,
        val advice: Boolean,
        val identifier: Int,
        val supportsNewStyle: Boolean,
        val newStyle: Boolean,
        /** What a community piggybacks at the end (« raw » of py-ipv8): the tunnel flags, for one. */
        val extra: ByteArray = ByteArray(0),
    ) {
        // the bytes by value, so that two equal requests are equal
        private fun fields(): List<Any> = listOf(destination, sourceLan, sourceWan, advice, identifier, supportsNewStyle, newStyle)

        override fun equals(other: Any?): Boolean = other is IntroRequest && fields() == other.fields() && extra.contentEquals(other.extra)

        override fun hashCode(): Int = fields().hashCode() * 31 + extra.contentHashCode()
    }

    data class IntroResponse(
        val destination: InetSocketAddress,
        val sourceLan: InetSocketAddress,
        val sourceWan: InetSocketAddress,
        val introLan: InetSocketAddress,
        val introWan: InetSocketAddress,
        val identifier: Int,
        val supportsNewStyle: Boolean,
        val introSupportsNewStyle: Boolean,
        val peerLimitReached: Boolean,
        val newStyle: Boolean,
        val extra: ByteArray = ByteArray(0),
    ) {
        private fun fields(): List<Any> = listOf(destination, sourceLan, sourceWan, introLan, introWan, identifier, supportsNewStyle, introSupportsNewStyle, peerLimitReached, newStyle)

        override fun equals(other: Any?): Boolean = other is IntroResponse && fields() == other.fields() && extra.contentEquals(other.extra)

        override fun hashCode(): Int = fields().hashCode() * 31 + extra.contentHashCode()
    }

    data class PunctureRequest(val lanWalker: InetSocketAddress, val wanWalker: InetSocketAddress, val identifier: Int)

    fun introRequest(globalTime: Long, p: IntroRequest): ByteArray {
        val w = WireWriter().u64(globalTime)
        if (p.newStyle) {
            w.address(p.destination).address(p.sourceLan).address(p.sourceWan).u16(p.identifier)
                .bits(false, false, true, false, false, false, false, p.advice)
        } else {
            w.ipv4(p.destination).ipv4(p.sourceLan).ipv4(p.sourceWan)
                .bits(false, false, p.supportsNewStyle, false, false, false, false, p.advice).u16(p.identifier)
        }
        return w.bytes(p.extra).toByteArray()
    }

    fun readIntroRequest(r: WireReader, newStyle: Boolean): IntroRequest {
        r.u64()
        return if (newStyle) {
            val d = r.address()
            val lan = r.address()
            val wan = r.address()
            val id = r.u16()
            val b = r.bits()
            IntroRequest(d, lan, wan, b[7], id, b[2], true, r.rest())
        } else {
            val d = r.ipv4()
            val lan = r.ipv4()
            val wan = r.ipv4()
            val b = r.bits()
            IntroRequest(d, lan, wan, b[7], r.u16(), b[2], false, r.rest())
        }
    }

    fun introResponse(globalTime: Long, p: IntroResponse): ByteArray {
        val w = WireWriter().u64(globalTime)
        if (p.newStyle) {
            w.address(p.destination).address(p.sourceLan).address(p.sourceWan).address(p.introLan).address(p.introWan)
                .u16(p.identifier).bits(p.introSupportsNewStyle, false, false, false, false, false, false, false)
        } else {
            w.ipv4(p.destination).ipv4(p.sourceLan).ipv4(p.sourceWan).ipv4(p.introLan).ipv4(p.introWan)
                .bits(false, false, false, p.supportsNewStyle, p.introSupportsNewStyle, p.peerLimitReached, false, false)
                .u16(p.identifier)
        }
        return w.bytes(p.extra).toByteArray()
    }

    fun readIntroResponse(r: WireReader, newStyle: Boolean): IntroResponse {
        r.u64()
        return if (newStyle) {
            val a = List(5) { r.address() }
            val id = r.u16()
            val b = r.bits()
            IntroResponse(a[0], a[1], a[2], a[3], a[4], id, true, b[0], false, true, r.rest())
        } else {
            val a = List(5) { r.ipv4() }
            val b = r.bits()
            val id = r.u16()
            IntroResponse(a[0], a[1], a[2], a[3], a[4], id, b[3], b[4], b[5], false, r.rest())
        }
    }

    fun punctureRequest(globalTime: Long, p: PunctureRequest, newStyle: Boolean): ByteArray {
        val w = WireWriter().u64(globalTime)
        if (newStyle) w.address(p.lanWalker).address(p.wanWalker) else w.ipv4(p.lanWalker).ipv4(p.wanWalker)
        return w.u16(p.identifier).toByteArray()
    }

    fun readPunctureRequest(r: WireReader, newStyle: Boolean): PunctureRequest {
        r.u64()
        val lan = if (newStyle) r.address() else r.ipv4()
        val wan = if (newStyle) r.address() else r.ipv4()
        return PunctureRequest(lan, wan, r.u16())
    }

    /** The puncture has the same fields (source lan, source wan, identifier). */
    fun puncture(globalTime: Long, lan: InetSocketAddress, wan: InetSocketAddress, identifier: Int, newStyle: Boolean) =
        punctureRequest(globalTime, PunctureRequest(lan, wan, identifier), newStyle)
}
