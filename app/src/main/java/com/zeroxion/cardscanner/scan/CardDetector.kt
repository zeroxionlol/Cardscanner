package com.zeroxion.cardscanner.scan

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tan

/** Punkt in Bildpunkten. */
data class Corner(val x: Float, val y: Float)

/** Viereck einer Karte im Foto; die Ecken folgen der Leserichtung der Karte im Uhrzeigersinn. */
data class CardQuad(
    val topLeft: Corner,
    val topRight: Corner,
    val bottomRight: Corner,
    val bottomLeft: Corner,
) {
    val corners: List<Corner> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun scaled(factor: Float): CardQuad = map { Corner(it.x * factor, it.y * factor) }

    /** Dasselbe Viereck, wenn die Karte um [quarters] Vierteldrehungen im Uhrzeigersinn gedreht im Foto liegt. */
    fun turned(quarters: Int): CardQuad {
        val c = corners
        val q = ((quarters % 4) + 4) % 4
        return CardQuad(c[q], c[(q + 1) % 4], c[(q + 2) % 4], c[(q + 3) % 4])
    }

    /** Hochkant: die Oberkante ist kürzer als die Seiten. */
    val isPortrait: Boolean
        get() = distance(topLeft, topRight) + distance(bottomLeft, bottomRight) <=
            distance(topLeft, bottomLeft) + distance(topRight, bottomRight)

    private fun map(f: (Corner) -> Corner) = CardQuad(f(topLeft), f(topRight), f(bottomRight), f(bottomLeft))

    companion object {
        fun distance(a: Corner, b: Corner): Float = hypot(a.x - b.x, a.y - b.y)

        fun ofImage(width: Int, height: Int): CardQuad {
            val w = width.toFloat()
            val h = height.toFloat()
            return CardQuad(Corner(0f, 0f), Corner(w, 0f), Corner(w, h), Corner(0f, h))
        }
    }
}

/**
 * Findet die Karte im Foto: vier lange gerade Kanten, die zusammen ein Viereck im Kartenformat bilden.
 * Damit lässt sich eine schräg gehaltene Karte geraderichten und alles daneben ausblenden.
 *
 * Arbeitet auf einem kleinen Vorschaubild (rund [WORK_SIZE] Bildpunkte) und ist reines Kotlin,
 * damit es testbar ist. Ist sich die Suche nicht sicher, liefert sie null – dann wird wie bisher
 * das ganze Foto gelesen.
 */
object CardDetector {
    /** Längste Seite des Vorschaubilds, auf dem gesucht wird. */
    const val WORK_SIZE = 360

    private const val MAX_TILT = 20
    private const val LINES_PER_DIRECTION = 14
    private const val SAMPLES = 48

    /** Kante: Lage [offset] in der Bildmitte und Steigung [slope] gegenüber der Senkrechten bzw. Waagerechten. */
    private class Edge(val offset: Float, val slope: Float, val votes: Float)

    private class Gradients(val width: Int, val height: Int, val x: IntArray, val y: IntArray)

    /** @param pixels Bildpunkte (ARGB) des Vorschaubilds */
    fun find(pixels: IntArray, width: Int, height: Int): CardQuad? {
        if (width < 40 || height < 40 || pixels.size < width * height) return null
        val g = gradients(pixels, width, height)
        val limitX = edgeLimit(g.x)
        val limitY = edgeLimit(g.y)

        val verticals = strongestLines(g.x, width, height, limitX, transposed = false)
        val horizontals = strongestLines(g.y, width, height, limitY, transposed = true)
        // In unruhigen Bildern liegt fast überall zufällig eine Kante; dort muss ein Viereck klar darüber liegen.
        val chance = maxOf(chanceSupport(g.x, limitX), chanceSupport(g.y, limitY))
        if (chance > 0.84f) return null
        val minMean = maxOf(0.65f, minOf(chance + 0.2f, 0.92f))
        val imageArea = width.toFloat() * height

        var best: CardQuad? = null
        var bestScore = 0f
        for (i in verticals.indices) for (j in i + 1 until verticals.size) {
            val (left, right) = ordered(verticals[i], verticals[j])
            if (right.offset - left.offset < width * 0.2f) continue
            for (k in horizontals.indices) for (l in k + 1 until horizontals.size) {
                val (top, bottom) = ordered(horizontals[k], horizontals[l])
                if (bottom.offset - top.offset < height * 0.2f) continue
                val quad = CardQuad(
                    cross(left, top, width, height),
                    cross(right, top, width, height),
                    cross(right, bottom, width, height),
                    cross(left, bottom, width, height),
                )
                if (!looksLikeCard(quad, width, height)) continue

                val sides = floatArrayOf(
                    support(g.y, quad.topLeft, quad.topRight, width, height, limitY, sideways = false),
                    support(g.x, quad.topRight, quad.bottomRight, width, height, limitX, sideways = true),
                    support(g.y, quad.bottomLeft, quad.bottomRight, width, height, limitY, sideways = false),
                    support(g.x, quad.topLeft, quad.bottomLeft, width, height, limitX, sideways = true),
                )
                val weakest = sides.min()
                val mean = sides.average().toFloat()
                if (weakest < 0.45f || mean < minMean) continue
                // Der gedruckte Innenrahmen hat dieselbe Form wie die Karte: im Zweifel zählt das größere Viereck.
                val score = weakest * 0.4f + mean * 0.6f + 0.6f * sqrt(area(quad) / imageArea)
                if (score > bestScore) {
                    bestScore = score
                    best = quad
                }
            }
        }
        return best
    }

    private fun ordered(a: Edge, b: Edge): Pair<Edge, Edge> = if (a.offset <= b.offset) a to b else b to a

    /** Stärkster Helligkeitssprung über die drei Farbkanäle, waagerecht ([Gradients.x]) und senkrecht. */
    private fun gradients(pixels: IntArray, width: Int, height: Int): Gradients {
        val gx = IntArray(width * height)
        val gy = IntArray(width * height)
        for (shift in intArrayOf(16, 8, 0)) {
            for (y in 1 until height - 1) {
                val row = y * width
                for (x in 1 until width - 1) {
                    val i = row + x
                    val nw = (pixels[i - width - 1] shr shift) and 0xFF
                    val n = (pixels[i - width] shr shift) and 0xFF
                    val ne = (pixels[i - width + 1] shr shift) and 0xFF
                    val w = (pixels[i - 1] shr shift) and 0xFF
                    val e = (pixels[i + 1] shr shift) and 0xFF
                    val sw = (pixels[i + width - 1] shr shift) and 0xFF
                    val s = (pixels[i + width] shr shift) and 0xFF
                    val se = (pixels[i + width + 1] shr shift) and 0xFF
                    val dx = abs(ne + 2 * e + se - nw - 2 * w - sw) / 4
                    val dy = abs(sw + 2 * s + se - nw - 2 * n - ne) / 4
                    // Nur die überwiegende Richtung zählt; Text und Muster streuen sonst in beide.
                    if (dx >= dy) { if (dx > gx[i]) gx[i] = dx } else if (dy > gy[i]) gy[i] = dy
                }
            }
        }
        return Gradients(width, height, gx, gy)
    }

    /** Ab welcher Stärke ein Bildpunkt als Kante gilt: deutlich über dem Bildrauschen. */
    private fun edgeLimit(gradient: IntArray): Int {
        val histogram = IntArray(256)
        for (v in gradient) histogram[v.coerceAtMost(255)]++
        val target = gradient.size * 0.8f
        var seen = 0
        var value = 0
        while (value < 255) {
            seen += histogram[value]
            if (seen >= target) break
            value++
        }
        return (value * 2).coerceIn(10, 28)
    }

    /** Welchen Anteil eine beliebige Linie bei [support] allein durch Zufall erreichen würde. */
    private fun chanceSupport(gradient: IntArray, limit: Int): Float {
        val empty = 1.0 - gradient.count { it >= limit }.toDouble() / gradient.size
        return (1.0 - Math.pow(empty, 3.0)).toFloat()
    }

    /**
     * Hough-Abstimmung: jede Kante stimmt für alle Geraden ab, auf denen sie liegen kann.
     * [transposed] sucht waagerechte statt senkrechte Geraden.
     */
    private fun strongestLines(
        gradient: IntArray,
        width: Int,
        height: Int,
        limit: Int,
        transposed: Boolean,
    ): List<Edge> {
        val across = if (transposed) height else width
        val along = if (transposed) width else height
        val angles = 2 * MAX_TILT + 1
        val slopes = FloatArray(angles) { tan(Math.toRadians((it - MAX_TILT).toDouble())).toFloat() }
        val votes = IntArray(angles * across)
        val middle = along / 2f
        for (y in 0 until height) for (x in 0 until width) {
            if (gradient[y * width + x] < limit) continue
            val a = if (transposed) y else x
            val b = (if (transposed) x else y) - middle
            for (t in 0 until angles) {
                val offset = Math.round(a - b * slopes[t])
                if (offset in 0 until across) votes[t * across + offset]++
            }
        }

        val found = ArrayList<Edge>()
        val minVotes = along * 0.15f
        while (found.size < LINES_PER_DIRECTION) {
            var bestIndex = -1
            var bestVotes = minVotes.toInt()
            for (i in votes.indices) if (votes[i] > bestVotes) {
                bestVotes = votes[i]
                bestIndex = i
            }
            if (bestIndex < 0) break
            val t = bestIndex / across
            val offset = bestIndex % across
            found += Edge(offset.toFloat(), slopes[t], bestVotes.toFloat())
            // Nachbarn derselben Geraden streichen.
            for (dt in -4..4) {
                val nt = t + dt
                if (nt !in 0 until angles) continue
                for (d in -3..3) {
                    val no = offset + d
                    if (no in 0 until across) votes[nt * across + no] = 0
                }
            }
        }
        return found
    }

    /** Schnittpunkt einer senkrechten mit einer waagerechten Kante. */
    private fun cross(vertical: Edge, horizontal: Edge, width: Int, height: Int): Corner {
        val cx = width / 2f
        val cy = height / 2f
        // x = v.offset + (y - cy) * v.slope;  y = h.offset + (x - cx) * h.slope
        val x = (vertical.offset + (horizontal.offset - cx * horizontal.slope - cy) * vertical.slope) /
            (1f - vertical.slope * horizontal.slope)
        return Corner(x, horizontal.offset + (x - cx) * horizontal.slope)
    }

    private fun looksLikeCard(q: CardQuad, width: Int, height: Int): Boolean {
        val slackX = width * 0.03f
        val slackY = height * 0.03f
        if (q.corners.any { it.x < -slackX || it.y < -slackY || it.x > width + slackX || it.y > height + slackY }) {
            return false
        }
        val top = CardQuad.distance(q.topLeft, q.topRight)
        val bottom = CardQuad.distance(q.bottomLeft, q.bottomRight)
        val left = CardQuad.distance(q.topLeft, q.bottomLeft)
        val right = CardQuad.distance(q.topRight, q.bottomRight)
        if (minOf(top, bottom) < maxOf(top, bottom) * 0.8f) return false
        if (minOf(left, right) < maxOf(left, right) * 0.8f) return false
        val ratio = minOf(top + bottom, left + right) / maxOf(top + bottom, left + right)
        if (ratio !in ScanFrame.CARD_RATIO * 0.88f..ScanFrame.CARD_RATIO * 1.12f) return false
        return area(q) >= width * height * 0.1f
    }

    private fun area(q: CardQuad): Float {
        val c = q.corners
        var sum = 0f
        for (i in 0 until 4) {
            val a = c[i]
            val b = c[(i + 1) % 4]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }

    /** Anteil einer Seite, an dem im Foto wirklich eine Kante liegt (die runden Ecken bleiben außen vor). */
    private fun support(
        gradient: IntArray,
        from: Corner,
        to: Corner,
        width: Int,
        height: Int,
        limit: Int,
        sideways: Boolean,
    ): Float {
        var hits = 0
        for (s in 0 until SAMPLES) {
            val t = 0.07f + 0.86f * s / (SAMPLES - 1)
            val x = Math.round(from.x + (to.x - from.x) * t)
            val y = Math.round(from.y + (to.y - from.y) * t)
            for (d in -1..1) {
                val px = if (sideways) x + d else x
                val py = if (sideways) y else y + d
                if (px in 0 until width && py in 0 until height && gradient[py * width + px] >= limit) {
                    hits++
                    break
                }
            }
        }
        return hits.toFloat() / SAMPLES
    }
}
