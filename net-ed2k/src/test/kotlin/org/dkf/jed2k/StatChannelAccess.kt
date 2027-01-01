package org.dkf.jed2k

/** [StatChannel] as its session uses it, one second at a time. */
class StatChannelAccess {
    private val channel = StatChannel()

    fun rate(): Long = channel.rate()

    fun second(bytes: Long): Long {
        channel.add(bytes)
        channel.secondTick(1000)
        return channel.rate()
    }
}
