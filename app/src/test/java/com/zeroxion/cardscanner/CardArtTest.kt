package com.zeroxion.cardscanner

import com.zeroxion.cardscanner.scan.CardArt
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class CardArtTest {
    /** Karte mit gleichem Rahmen und einem Motiv, das von [seed] abhängt. */
    private fun card(width: Int, height: Int, seed: Int, light: (Int) -> Int = { it }): IntArray =
        IntArray(width * height) { i ->
            val x = (i % width) / width.toFloat()
            val y = (i / width) / height.toFloat()
            val picture = y in 0.11f..0.48f && x in 0.08f..0.92f
            fun wave(k: Int) = (128 + 100 * sin(x * (3 + seed * 2 + k) + y * (9 - seed * 3 + k) + seed + k)).toInt()
            val r = light(if (picture) wave(0) else 230)
            val g = light(if (picture) wave(2) else 200)
            val b = light(if (picture) wave(4) else 90)
            (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
        }

    @Test
    fun samePictureWinsDespiteSizeAndLight() {
        val photo = CardArt.of(card(480, 670, 1) { it * 6 / 10 + 40 }, 480, 670)!!
        val same = photo.similarity(CardArt.of(card(245, 337, 1), 245, 337)!!)
        val others = listOf(0, 2, 3).map { photo.similarity(CardArt.of(card(245, 337, it), 245, 337)!!) }
        assertTrue("gleich: $same", same > 0.95f)
        assertTrue("fremd: $others", others.all { it < same - 0.2f })
    }

    @Test
    fun tooSmallImages() {
        assertNull(CardArt.of(IntArray(100), 10, 10))
    }
}
