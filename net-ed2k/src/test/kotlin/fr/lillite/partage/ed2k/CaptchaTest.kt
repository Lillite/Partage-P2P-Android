package fr.lillite.partage.ed2k

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chat captcha: a picture aMule and eMule accept, and their answer rule. */
class CaptchaTest {
    @Test fun picture_fits_amule_limits() {
        repeat(50) {
            val t = Captcha.newText()
            assertEquals(4, t.length)
            assertTrue(t.all { it in Captcha.ALPHABET })
            val img = Captcha.image(t)
            assertTrue("taille ${img.size}", Captcha.acceptable(img))
            val b = ByteBuffer.wrap(img).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(img.size, b.getInt(2))
            assertEquals(1, b.getShort(28).toInt()) // 1 bit per pixel
            assertEquals(Captcha.WIDTH, b.getInt(18))
            assertEquals(Captcha.HEIGHT, b.getInt(22))
        }
    }

    @Test fun the_picture_holds_ink() {
        val img = Captcha.image("ACDE")
        val ink = img.copyOfRange(62, img.size).sumOf { Integer.bitCount(it.toInt() and 0xFF) }
        assertTrue("pixels noirs : $ink", ink > 200)
    }

    @Test fun answers_like_emule() {
        assertTrue(Captcha.solves("ac2d", "AC2D"))
        assertTrue(Captcha.solves("  voilà : AC 2D ", "AC2D"))
        assertFalse(Captcha.solves("AC2E", "AC2D"))
        assertFalse(Captcha.solves("", "AC2D"))
    }

    @Test fun refuses_wallpapers_and_junk() {
        assertFalse(Captcha.acceptable(ByteArray(100)))
        assertFalse(Captcha.acceptable(ByteArray(5_000) { 'B'.code.toByte() }))
        val big = Captcha.bmp1(Array(60) { BooleanArray(60) })
        assertFalse(Captcha.acceptable(big))
    }
}
