package com.zeroxion.cardscanner.scan

/**
 * Macht Text auf Holo- und Glitzerkarten lesbarer.
 *
 * Holofolie spiegelt in kräftigen Regenbogenfarben, gedruckter Text ist dagegen in allen
 * Farbkanälen dunkel (oder hell). Nimmt man pro Bildpunkt den hellsten Kanal, wird der bunte
 * Schimmer zu gleichmäßigem Hell und der Text bleibt stehen. Danach wird der Kontrast gespreizt,
 * damit auch blasse Schrift auf dunklem Grund (Kartennummer auf Full-Art-Karten) deutlich wird.
 * Reines Kotlin auf ARGB-Bildpunkten, damit es testbar ist.
 */
object HoloFilter {
    /** Wandelt [pixels] (ARGB) an Ort und Stelle in ein kontrastreiches Graubild um. */
    fun apply(pixels: IntArray) {
        if (pixels.isEmpty()) return
        val histogram = IntArray(256)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val v = maxOf(r, g, b)
            pixels[i] = v
            histogram[v]++
        }

        // Die dunkelsten und hellsten 2 % (Glanzpunkte, Schatten) bestimmen nicht die Spreizung.
        val cut = pixels.size / 50
        var low = 0
        var seen = histogram[0]
        while (low < 255 && seen <= cut) seen += histogram[++low]
        var high = 255
        seen = histogram[255]
        while (high > 0 && seen <= cut) seen += histogram[--high]
        if (high <= low) {
            low = 0
            high = 255
        }

        val range = high - low
        val table = IntArray(256) { v ->
            val stretched = ((v - low) * 255 / range).coerceIn(0, 255)
            (0xFF shl 24) or (stretched shl 16) or (stretched shl 8) or stretched
        }
        for (i in pixels.indices) pixels[i] = table[pixels[i]]
    }

    /**
     * Zweiter Anlauf für Stellen, an denen [apply] nicht reicht: gleicht Glanzflecken und Verläufe aus,
     * indem jeder Bildpunkt nur mit seiner Umgebung ([radius] Bildpunkte) verglichen wird.
     *
     * Mit [lightText] wird helle Schrift auf buntem Grund gesucht (Full-Art-Karten). Dort hilft der
     * hellste Kanal nicht, denn auch kräftiges Rot oder Gelb ist darin ganz hell; im dunkelsten Kanal
     * bleibt nur Weiß hell. Das Ergebnis ist immer dunkle Schrift auf hellem Grund.
     */
    fun applyLocal(pixels: IntArray, width: Int, radius: Int, lightText: Boolean) {
        if (width <= 0 || pixels.size < width) return
        val height = pixels.size / width
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            pixels[i] = if (lightText) 255 - minOf(r, g, b) else maxOf(r, g, b)
        }

        // Gleitende Summen: je Spalte über 2 * radius + 1 Zeilen, daraus je Zeile über ebenso viele Spalten.
        val reach = radius.coerceAtLeast(1)
        val source = pixels.copyOf()
        val sums = IntArray(width)
        val squares = IntArray(width)
        fun addRow(y: Int, sign: Int) {
            val row = y * width
            for (x in 0 until width) {
                val v = source[row + x]
                sums[x] += sign * v
                squares[x] += sign * v * v
            }
        }
        for (y in 0 until minOf(reach, height)) addRow(y, 1)
        for (y in 0 until height) {
            if (y + reach < height) addRow(y + reach, 1)
            if (y - reach - 1 >= 0) addRow(y - reach - 1, -1)
            val rows = minOf(height - 1, y + reach) - maxOf(0, y - reach) + 1
            var sum = 0L
            var square = 0L
            for (x in 0 until minOf(reach, width)) {
                sum += sums[x]
                square += squares[x]
            }
            for (x in 0 until width) {
                if (x + reach < width) {
                    sum += sums[x + reach]
                    square += squares[x + reach]
                }
                if (x - reach - 1 >= 0) {
                    sum -= sums[x - reach - 1]
                    square -= squares[x - reach - 1]
                }
                val count = rows * (minOf(width - 1, x + reach) - maxOf(0, x - reach) + 1)
                val mean = sum.toFloat() / count
                val deviation = Math.sqrt((square.toDouble() / count - mean.toDouble() * mean).coerceAtLeast(0.0))
                // Der feste Anteil verhindert, dass auf glatten Flächen das Rauschen verstärkt wird.
                val gain = 70f / (deviation.toFloat() + 12f)
                val v = (170f + (source[y * width + x] - mean) * gain).toInt().coerceIn(0, 255)
                pixels[y * width + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
    }
}
