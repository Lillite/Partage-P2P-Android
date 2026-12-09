package fr.lillite.partage.ed2k

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/**
 * eMule's chat captcha (0.49+, also in aMule): before a stranger's first message is shown, he
 * gets a small picture of 4 characters to type back. The picture is a 1-bit BMP, as eMule's;
 * aMule only accepts one of 128 to 4096 bytes, 11 to 149 pixels wide and 11 to 49 high.
 * Drawn here with a 5x7 font, scaled, shifted and sprinkled with noise, without any graphics
 * library (the engine also runs off Android).
 */
object Captcha {
    /** Letters and digits that cannot be mistaken for one another (no 0/O, 1/I, 8/B…). */
    const val ALPHABET = "ACDEFGHJKLMNPRTUVWXY2345679"
    const val WIDTH = 110
    const val HEIGHT = 40
    private const val SCALE = 3

    private val random = SecureRandom()

    fun newText(length: Int = 4): String = buildString { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** True when [answer] ends with [challenge], ignoring case and spaces (eMule's rule). */
    fun solves(answer: String, challenge: String): Boolean =
        challenge.isNotEmpty() && answer.trim().replace(" ", "").uppercase().endsWith(challenge.uppercase())

    /** [text] drawn as a 1-bit BMP of [WIDTH] x [HEIGHT]. */
    fun image(text: String): ByteArray {
        val px = Array(HEIGHT) { BooleanArray(WIDTH) }
        val step = (WIDTH - 8) / text.length.coerceAtLeast(1)
        text.forEachIndexed { i, ch ->
            val glyph = FONT[ch.uppercaseChar()] ?: return@forEachIndexed
            val x0 = 4 + i * step + random.nextInt(4)
            val y0 = 4 + random.nextInt(HEIGHT - 7 * SCALE - 7)
            val slant = random.nextInt(3) - 1
            for (gy in 0 until 7) for (gx in 0 until 5) {
                if (glyph[gy][gx] != '#') continue
                for (dy in 0 until SCALE) for (dx in 0 until SCALE) {
                    val y = y0 + gy * SCALE + dy
                    val x = x0 + gx * SCALE + dx + slant * (6 - gy) / 2
                    if (y in 0 until HEIGHT && x in 0 until WIDTH) px[y][x] = true
                }
            }
        }
        // noise: scattered dots and one thin line across, enough to stop simple bots
        repeat(WIDTH * HEIGHT / 25) { val yy = random.nextInt(HEIGHT); val xx = random.nextInt(WIDTH); px[yy][xx] = !px[yy][xx] }
        var y = random.nextInt(HEIGHT)
        for (x in 0 until WIDTH) { px[y][x] = true; y = (y + random.nextInt(3) - 1).coerceIn(0, HEIGHT - 1) }
        return bmp1(px)
    }

    /** A bottom-up 1-bit BMP: palette white (0) and black (1). */
    fun bmp1(px: Array<BooleanArray>): ByteArray {
        val h = px.size
        val w = px[0].size
        val row = ((w + 31) / 32) * 4
        val data = row * h
        val b = ByteBuffer.allocate(62 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put('B'.code.toByte()).put('M'.code.toByte()).putInt(62 + data).putInt(0).putInt(62)
        b.putInt(40).putInt(w).putInt(h).putShort(1).putShort(1).putInt(0).putInt(data).putInt(2835).putInt(2835).putInt(2).putInt(2)
        b.putInt(0x00FFFFFF).putInt(0x00000000)
        for (yy in h - 1 downTo 0) {
            val line = ByteArray(row)
            for (x in 0 until w) if (px[yy][x]) line[x / 8] = (line[x / 8].toInt() or (0x80 ushr (x % 8))).toByte()
            b.put(line)
        }
        return b.array()
    }

    /** Checks of a captcha picture received from another client (aMule's limits). */
    fun acceptable(img: ByteArray): Boolean {
        if (img.size !in 129..4095 || img[0] != 'B'.code.toByte() || img[1] != 'M'.code.toByte()) return false
        val b = ByteBuffer.wrap(img).order(ByteOrder.LITTLE_ENDIAN)
        val w = b.getInt(18)
        val h = Math.abs(b.getInt(22))
        return w in 11..149 && h in 11..49
    }

    private val FONT: Map<Char, List<String>> = mapOf(
        'A' to listOf(".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
        'C' to listOf(".###.", "#...#", "#....", "#....", "#....", "#...#", ".###."),
        'D' to listOf("####.", "#...#", "#...#", "#...#", "#...#", "#...#", "####."),
        'E' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#####"),
        'F' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#...."),
        'G' to listOf(".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####"),
        'H' to listOf("#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
        'J' to listOf("..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##.."),
        'K' to listOf("#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"),
        'L' to listOf("#....", "#....", "#....", "#....", "#....", "#....", "#####"),
        'M' to listOf("#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#"),
        'N' to listOf("#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#", "#...#"),
        'P' to listOf("####.", "#...#", "#...#", "####.", "#....", "#....", "#...."),
        'R' to listOf("####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"),
        'T' to listOf("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."),
        'U' to listOf("#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."),
        'V' to listOf("#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."),
        'W' to listOf("#...#", "#...#", "#...#", "#.#.#", "#.#.#", "##.##", "#...#"),
        'X' to listOf("#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"),
        'Y' to listOf("#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."),
        '2' to listOf(".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"),
        '3' to listOf("####.", "....#", "....#", ".###.", "....#", "....#", "####."),
        '4' to listOf("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."),
        '5' to listOf("#####", "#....", "####.", "....#", "....#", "#...#", ".###."),
        '6' to listOf(".###.", "#....", "#....", "####.", "#...#", "#...#", ".###."),
        '7' to listOf("#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."),
        '9' to listOf(".###.", "#...#", "#...#", ".####", "....#", "....#", ".###."),
    )
}
