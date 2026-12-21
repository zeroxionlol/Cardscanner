package com.zeroxion.cardscanner

import com.zeroxion.cardscanner.scan.CardDetector
import com.zeroxion.cardscanner.scan.CardQuad
import com.zeroxion.cardscanner.scan.Corner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class CardDetectorTest {
    private val width = 260
    private val height = 360

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Zeichnet eine Karte (gelber Rand, bunter Innenteil) der Höhe [cardHeight], um [degrees] gedreht. */
    private fun photo(cardHeight: Float, degrees: Double, landscape: Boolean = false, background: (Int, Int) -> Int): IntArray {
        val a = Math.toRadians(degrees)
        val long = cardHeight / 2
        val short = long * 63f / 88f
        val halfWidth = if (landscape) long else short
        val halfHeight = if (landscape) short else long
        return IntArray(width * height) { i ->
            val dx = i % width - width / 2.0
            val dy = i / width - height / 2.0
            val x = dx * cos(a) + dy * sin(a)
            val y = -dx * sin(a) + dy * cos(a)
            when {
                Math.abs(x) > halfWidth || Math.abs(y) > halfHeight -> background(i % width, i / width)
                Math.abs(x) > halfWidth - 9 || Math.abs(y) > halfHeight - 9 -> rgb(240, 210, 70)
                else -> rgb(120 + (x / 2).toInt(), 90, 140 + (y / 4).toInt())
            }
        }
    }

    private fun assertNear(expected: Corner, actual: Corner) {
        assertTrue("$actual statt $expected", CardQuad.distance(expected, actual) < 6f)
    }

    /** Ecke der gedrehten Karte im Foto. */
    private fun corner(x: Float, y: Float, degrees: Double): Corner {
        val a = Math.toRadians(degrees)
        return Corner(
            (width / 2.0 + x * cos(a) - y * sin(a)).toFloat(),
            (height / 2.0 + x * sin(a) + y * cos(a)).toFloat(),
        )
    }

    @Test
    fun findsTiltedCardsNotTheirInnerFrame() {
        for (degrees in listOf(-9.0, -3.0, 0.0, 5.0, 12.0)) {
            val quad = CardDetector.find(photo(290f, degrees) { _, _ -> rgb(60, 60, 65) }, width, height)
            assertNotNull("Karte bei $degrees° nicht gefunden", quad)
            val w = 145f * 63f / 88f
            assertNear(corner(-w, -145f, degrees), quad!!.topLeft)
            assertNear(corner(w, -145f, degrees), quad.topRight)
            assertNear(corner(w, 145f, degrees), quad.bottomRight)
            assertNear(corner(-w, 145f, degrees), quad.bottomLeft)
        }
    }

    @Test
    fun findsSmallCardOnNoisyTable() {
        val random = Random(4)
        val quad = CardDetector.find(
            photo(200f, 4.0) { _, _ -> random.nextInt(90, 120).let { rgb(it, it - 20, it - 40) } },
            width,
            height,
        )
        assertNotNull(quad)
        assertNear(corner(-100f * 63f / 88f, -100f, 4.0), quad!!.topLeft)
    }

    @Test
    fun cardLyingSideways() {
        val quad = CardDetector.find(photo(230f, 2.0, landscape = true) { _, _ -> rgb(30, 60, 40) }, width, height)!!
        assertTrue(!quad.isPortrait)
        assertTrue(quad.turned(1).isPortrait)
        assertEquals(quad.topRight, quad.turned(1).topLeft)
        assertEquals(quad, quad.turned(1).turned(3))
    }

    @Test
    fun nothingWithoutACard() {
        assertNull(CardDetector.find(IntArray(width * height) { rgb(90, 90, 90) }, width, height))
        val random = Random(7)
        assertNull(CardDetector.find(IntArray(width * height) { random.nextInt() }, width, height))
        assertNull(CardDetector.find(IntArray(4), 2, 2))
    }
}
