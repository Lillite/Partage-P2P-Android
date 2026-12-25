package fr.lillite.partage.bittorrent.mutable

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** LF-10, LF-11: the official test vectors of BEP 44 and BEP 46, and the link and value formats. */
class Bep44Test {
    private val bep44Key = Bep44.unhex("77ff84905a91936367c01360803104f92432fcd904a43511876df5cdf3e7e548")!!
    private val bep46Key = Bep44.unhex("8543d3e6115f0f98c944077a4493dcd543e49c739fd998550a1f614ab36ed63e")!!

    @Test fun bep44TargetsAndSignedBuffers() {
        assertEquals("4a533d47ec9c7d95b1ad75f576cffc641853b750", Bep44.hex(Bep44.target(bep44Key)))
        assertEquals("411eba73b6f087ca51a3795d9c8c938d365e32c1", Bep44.hex(Bep44.target(bep44Key, "foobar".toByteArray())))
        val value = "12:Hello World!".toByteArray()
        assertEquals("3:seqi1e1:v12:Hello World!", String(Bep44.signedBuffer(value, 1)))
        assertEquals("4:salt6:foobar3:seqi1e1:v12:Hello World!", String(Bep44.signedBuffer(value, 1, "foobar".toByteArray())))
    }

    @Test fun bep46LinksToTargets() {
        val plain = MutableLink.parse("magnet:?xs=urn:btpk:8543d3e6115f0f98c944077a4493dcd543e49c739fd998550a1f614ab36ed63e")!!
        assertEquals("cc3f9d90b572172053626f9980ce261a850d050b", plain.targetHex)
        val salted = MutableLink.parse("magnet:?xs=urn:btpk:8543D3E6115F0F98C944077A4493DCD543E49C739FD998550A1F614AB36ED63E&s=6e&dn=Mon%20flux")!!
        assertEquals("59ee7c2cb9b4f7eb1986ee2d18fd2fdb8a56554f", salted.targetHex)
        assertEquals("Mon flux", salted.name)
        assertEquals(salted, MutableLink.parse(salted.toMagnet()))
        // only ASCII hexadecimal: full-width digits are no key
        assertEquals(null, Bep44.unhex("\uFF10\uFF11"))
        assertEquals("magnet:?xs=urn:btpk:${Bep44.hex(bep46Key)}&s=6e&dn=Mon%20flux", salted.toMagnet())
        // a usual magnet, a short key, a salt that is not hex: not BEP 46
        assertNull(MutableLink.parse("magnet:?xt=urn:btih:" + "a".repeat(40)))
        assertNull(MutableLink.parse("magnet:?xs=urn:btpk:abcd"))
        assertNull(MutableLink.parse("magnet:?xs=urn:btpk:${Bep44.hex(bep46Key)}&s=zz"))
    }

    @Test fun valuesHoldTheInfoHash() {
        val ih = ByteArray(20) { it.toByte() }
        val v = MutableValue.encode(ih)
        assertArrayEquals(ih, MutableValue.infoHash(v))
        // other keys around « ih » are read past, a short « ih » is refused
        val more = "d1:ai5e1:ll1:xe2:ih20:".toByteArray() + ih + "1:z3:abce".toByteArray()
        assertArrayEquals(ih, MutableValue.infoHash(more))
        assertNull(MutableValue.infoHash("d2:ih3:abce".toByteArray()))
        assertNull(MutableValue.infoHash("12:Hello World!".toByteArray()))
        assertNull(MutableValue.infoHash("d2:ih99999999999:e".toByteArray()))
    }
}
