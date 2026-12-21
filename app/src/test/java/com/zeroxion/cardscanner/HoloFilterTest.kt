package com.zeroxion.cardscanner

import com.zeroxion.cardscanner.scan.HoloFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoloFilterTest {
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun gray(pixel: Int) = pixel and 0xFF

    /** Bunter Holo-Schimmer wird gleichmäßig hell, dunkler Text bleibt dunkel. */
    @Test
    fun rainbowBackgroundBecomesEvenAndTextStaysDark() {
        val rainbow = listOf(argb(230, 40, 40), argb(40, 230, 40), argb(40, 40, 230), argb(230, 230, 40), argb(230, 40, 230))
        val text = argb(35, 30, 40)
        val pixels = IntArray(1000) { i -> if (i % 5 == 0) text else rainbow[i % rainbow.size] }
        val background = pixels.indices.filter { it % 5 != 0 }
        HoloFilter.apply(pixels)

        val light = background.map { gray(pixels[it]) }
        assertEquals("Schimmer nicht gleichmäßig", light.min(), light.max())
        assertTrue(light.min() >= 250)
        assertTrue(gray(pixels[0]) <= 5)
        // Graubild: alle Kanäle gleich, deckend.
        assertEquals(argb(gray(pixels[0]), gray(pixels[0]), gray(pixels[0])), pixels[0])
    }

    /** Blasse Schrift auf dunklem Grund (Kartennummer auf Full-Art-Karten) bekommt vollen Kontrast. */
    @Test
    fun lowContrastIsStretched() {
        val pixels = IntArray(1000) { i -> if (i % 4 == 0) argb(95, 90, 110) else argb(50, 40, 60) }
        HoloFilter.apply(pixels)
        assertTrue(gray(pixels[0]) >= 250)
        assertTrue(gray(pixels[1]) <= 5)
    }

    /** Einzelne Glanzpunkte dürfen die Spreizung nicht aufbrauchen. */
    @Test
    fun sparklesDoNotEatTheContrast() {
        val pixels = IntArray(1000) { i ->
            when {
                i % 100 == 0 -> argb(255, 255, 255)
                i % 4 == 1 -> argb(95, 90, 110)
                else -> argb(50, 40, 60)
            }
        }
        HoloFilter.apply(pixels)
        assertTrue(gray(pixels[1]) >= 250)
        assertTrue(gray(pixels[2]) <= 5)
    }

    @Test
    fun flatAndEmptyImagesAreSafe() {
        HoloFilter.apply(IntArray(0))
        val flat = IntArray(50) { argb(120, 120, 120) }
        HoloFilter.apply(flat)
        assertEquals(argb(120, 120, 120), flat[0])
    }

    /** Weiße Schrift auf kräftigem Rot und Gelb: im hellsten Kanal unsichtbar, im dunkelsten deutlich. */
    @Test
    fun lightTextOnVividColours() {
        val width = 120
        val image = IntArray(width * 40) { i ->
            val x = i % width
            when {
                x % 12 < 2 -> 0xFFFFFFFF.toInt()
                x < 60 -> 0xFFFF2010.toInt()
                else -> 0xFFFFE010.toInt()
            }
        }
        HoloFilter.applyLocal(image, width, 10, lightText = true)
        for (x in listOf(24, 36, 84, 96)) {
            val text = image[20 * width + x] and 0xFF
            val ground = image[20 * width + x + 6] and 0xFF
            assertTrue("bei $x: Schrift $text, Grund $ground", ground - text > 90)
        }
    }

    /** Ein Glanzfleck über der halben Zeile darf die Schrift auf keiner Seite verschlucken. */
    @Test
    fun glareIsLevelledOut() {
        val width = 200
        val image = IntArray(width * 40) { i ->
            val x = i % width
            val glare = x * 200 / width
            val v = (if (x % 12 < 2) 20 else 60) + glare * 3 / 4
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        HoloFilter.applyLocal(image, width, 10, lightText = false)
        for (x in listOf(24, 96, 180)) {
            val text = image[20 * width + x] and 0xFF
            val ground = image[20 * width + x + 6] and 0xFF
            assertTrue("bei $x: Schrift $text, Grund $ground", ground - text > 60)
        }
    }
}
