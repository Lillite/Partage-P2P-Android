package fr.lillite.partage.ed2k

import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.dkf.jed2k.protocol.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Test

/** jed2k kept ports in a short: every port above 32767 turned negative and could not be dialled. */
class EndpointTest {
    @Test fun highPortsSurvive() {
        for (port in listOf(1, 4662, 32767, 32768, 40691, 65535)) {
            val e = Endpoint(InetSocketAddress("127.0.0.1", port))
            assertEquals(port, e.port)
            assertEquals(port, e.toInetSocketAddress().port)
            val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            e.put(buf); buf.flip()
            assertEquals(port, Endpoint().apply { get(buf) }.port)
            assertEquals(port, Endpoint().apply { setPort(port) }.port)
        }
    }
}
