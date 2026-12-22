package com.zeroxion.cardscanner.scan

import kotlin.math.sqrt

/** Vergleicht das fotografierte Kartenbild mit einem Bild aus der Datenbank (0 = fremd, 1 = gleich, null = nicht vergleichbar). */
fun interface ArtComparer {
    fun similarity(imageFile: ByteArray): Float?
}

/**
 * Grober Farbabdruck eines Kartenbilds: das Bild auf [COLUMNS] × [ROWS] Felder verkleinert.
 * Das reicht, um Motive zu unterscheiden, und verzeiht Unschärfe, Glanz und eine andere Kartensprache.
 * Reines Kotlin, damit es testbar ist.
 */
class CardArt private constructor(private val cells: FloatArray) {
    private val tint = arrayOf(localTint(1), localTint(2))

    /**
     * Ähnlichkeit zweier Abdrücke. Verglichen wird der Verlauf, nicht die absolute Helligkeit oder
     * Farbe: das Raumlicht verschiebt jeden Farbkanal für sich. Das Bildfenster zählt neben der
     * ganzen Karte noch einmal extra, weil der Rahmen bei Karten desselben Typs gleich aussieht.
     *
     * Holofolie und Hüllen legen helle, farblose Schleier über das Foto; darunter bleibt nur der
     * Farbton erkennbar. Er wird deshalb getrennt verglichen, und das bessere Ergebnis zählt.
     */
    fun similarity(other: CardArt): Float {
        val whole = correlation(other, 0, ROWS, 0, COLUMNS)
        val picture = correlation(other, PICTURE_TOP, PICTURE_BOTTOM, 1, COLUMNS - 1)
        val tinted = (tintCorrelation(other, 0, ROWS) + tintCorrelation(other, PICTURE_TOP, PICTURE_BOTTOM)) / 2f
        return maxOf((whole + picture) / 2f, tinted).coerceIn(0f, 1f)
    }

    /**
     * Farbton je Feld (Rot minus Kanal [channel]) im Vergleich zu den Nachbarfeldern. Weißer Glanz hebt
     * sich in der Differenz auf, und großflächige Farbstiche verschwinden im Vergleich mit der Umgebung.
     */
    private fun localTint(channel: Int): FloatArray {
        val difference = FloatArray(COLUMNS * ROWS) { cells[it * 3] - cells[it * 3 + channel] }
        val mean = blurred(difference)
        val deviation = FloatArray(difference.size) { difference[it] - mean[it] }
        val variance = blurred(FloatArray(difference.size) { deviation[it] * deviation[it] })
        // Der feste Anteil verhindert, dass auf fast farblosen Flächen das Rauschen verstärkt wird.
        return FloatArray(difference.size) { deviation[it] / (sqrt(variance[it]) + 4f) }
    }

    private fun blurred(values: FloatArray) = FloatArray(values.size) { i ->
        var sum = 0f
        var count = 0
        for (y in maxOf(0, i / COLUMNS - TINT_REACH)..minOf(ROWS - 1, i / COLUMNS + TINT_REACH)) {
            for (x in maxOf(0, i % COLUMNS - TINT_REACH)..minOf(COLUMNS - 1, i % COLUMNS + TINT_REACH)) {
                sum += values[y * COLUMNS + x]
                count++
            }
        }
        sum / count
    }

    private fun tintCorrelation(other: CardArt, top: Int, bottom: Int): Float {
        var total = 0f
        for (k in tint.indices) {
            var product = 0f
            var squareA = 0f
            var squareB = 0f
            for (i in top * COLUMNS until bottom * COLUMNS) {
                val a = tint[k][i]
                val b = other.tint[k][i]
                product += a * b
                squareA += a * a
                squareB += b * b
            }
            val scale = sqrt(squareA * squareB)
            if (scale > 1f) total += product / scale
        }
        return total / tint.size
    }

    private fun correlation(other: CardArt, top: Int, bottom: Int, left: Int, right: Int): Float {
        var total = 0f
        val count = (bottom - top) * (right - left)
        for (channel in 0 until 3) {
            var sumA = 0f
            var sumB = 0f
            for (y in top until bottom) for (x in left until right) {
                sumA += cells[index(x, y, channel)]
                sumB += other.cells[index(x, y, channel)]
            }
            val meanA = sumA / count
            val meanB = sumB / count
            var product = 0f
            var squareA = 0f
            var squareB = 0f
            for (y in top until bottom) for (x in left until right) {
                val a = cells[index(x, y, channel)] - meanA
                val b = other.cells[index(x, y, channel)] - meanB
                product += a * b
                squareA += a * a
                squareB += b * b
            }
            val scale = sqrt(squareA * squareB)
            if (scale > 1f) total += product / scale
        }
        return total / 3f
    }

    companion object {
        const val COLUMNS = 16
        const val ROWS = 22
        private const val PICTURE_TOP = 2
        private const val PICTURE_BOTTOM = 11
        private const val TINT_REACH = 3

        private fun index(x: Int, y: Int, channel: Int) = (y * COLUMNS + x) * 3 + channel

        /** @param pixels Bildpunkte (ARGB) der aufrechten Karte, mindestens [COLUMNS] × [ROWS] */
        fun of(pixels: IntArray, width: Int, height: Int): CardArt? {
            if (width < COLUMNS || height < ROWS || pixels.size < width * height) return null
            val cells = FloatArray(COLUMNS * ROWS * 3)
            for (row in 0 until ROWS) for (column in 0 until COLUMNS) {
                val x0 = column * width / COLUMNS
                val x1 = (column + 1) * width / COLUMNS
                val y0 = row * height / ROWS
                val y1 = (row + 1) * height / ROWS
                var r = 0L
                var g = 0L
                var b = 0L
                for (y in y0 until y1) for (x in x0 until x1) {
                    val p = pixels[y * width + x]
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                }
                val count = ((x1 - x0) * (y1 - y0)).toFloat()
                cells[index(column, row, 0)] = r / count
                cells[index(column, row, 1)] = g / count
                cells[index(column, row, 2)] = b / count
            }
            return CardArt(cells)
        }
    }
}
