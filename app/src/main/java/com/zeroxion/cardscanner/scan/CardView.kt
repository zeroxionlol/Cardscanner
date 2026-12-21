package com.zeroxion.cardscanner.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint

/**
 * Gerader Blick auf die Karte in einem Foto. Zeichnet beliebige Ausschnitte der Karte entzerrt und
 * in der gewünschten Größe – immer direkt aus dem Foto, damit keine Schärfe verloren geht.
 *
 * @param detected ob die Karte im Foto gefunden wurde; sonst steht [quad] für das ganze Foto
 */
class CardView(private val photo: Bitmap, val quad: CardQuad, val detected: Boolean) {
    /** Größe der Karte in den Koordinaten, in denen die Textzeilen angegeben werden. */
    val width: Int
    val height: Int

    init {
        val across = maxOf(
            CardQuad.distance(quad.topLeft, quad.topRight),
            CardQuad.distance(quad.bottomLeft, quad.bottomRight),
        )
        val down = maxOf(
            CardQuad.distance(quad.topLeft, quad.bottomLeft),
            CardQuad.distance(quad.topRight, quad.bottomRight),
        )
        if (detected) {
            width = CARD_WIDTH
            height = Math.round(CARD_WIDTH / ScanFrame.CARD_RATIO)
        } else {
            val scale = minOf(1f, MAX_PHOTO_SIDE / maxOf(across, down))
            width = Math.round(across * scale).coerceAtLeast(1)
            height = Math.round(down * scale).coerceAtLeast(1)
        }
    }

    fun turned(quarters: Int) = CardView(photo, quad.turned(quarters), detected)

    /** Zeichnet den Ausschnitt ([left], [top]) bis ([right], [bottom]) der Karte, um [factor] vergrößert. */
    fun render(left: Float, top: Float, right: Float, bottom: Float, factor: Float): Bitmap {
        val outWidth = Math.round((right - left) * factor).coerceAtLeast(1)
        val outHeight = Math.round((bottom - top) * factor).coerceAtLeast(1)
        val from = FloatArray(8)
        quad.corners.forEachIndexed { i, corner ->
            from[2 * i] = corner.x
            from[2 * i + 1] = corner.y
        }
        val w = width.toFloat()
        val h = height.toFloat()
        val matrix = Matrix()
        matrix.setPolyToPoly(from, 0, floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, 4)
        matrix.postTranslate(-left, -top)
        matrix.postScale(factor, factor)
        val out = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(photo, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    /** Vergleicht das Motiv dieser Karte mit Bildern aus der Datenbank. */
    fun artComparer(): ArtComparer {
        // Die gefundenen Kanten können der gedruckte Innenrahmen oder eine Hülle sein; ohne gefundene
        // Karte hat das Foto rundherum etwas Luft. Deshalb mehrere Zuschnitte, der beste zählt.
        val insets = if (detected) floatArrayOf(-0.04f, 0f, 0.04f) else floatArrayOf(0f, 0.055f)
        val own = insets.toList().mapNotNull { inset ->
            val dx = width * inset
            val dy = height * inset
            val view = render(dx, dy, width - dx, height - dy, ART_WIDTH / (width - 2 * dx))
            artOf(view).also { view.recycle() }
        }
        return ArtComparer { file ->
            val image = BitmapFactory.decodeByteArray(file, 0, file.size)
            val other = image?.let { bitmap -> artOf(bitmap).also { bitmap.recycle() } }
            if (other == null) null else own.maxOfOrNull { it.similarity(other) }
        }
    }

    companion object {
        /** Breite der geradegerichteten Karte im ersten Lesedurchgang. */
        const val CARD_WIDTH = 1400
        private const val MAX_PHOTO_SIDE = 2000f
        private const val ART_WIDTH = 480f

        /** Sucht die Karte im Foto; ohne sicheren Fund gilt das ganze Foto als Karte. */
        fun of(photo: Bitmap): CardView {
            val small = thumbnail(photo, CardDetector.WORK_SIZE)
            val found = CardDetector.find(pixelsOf(small), small.width, small.height)
                ?.scaled(photo.width.toFloat() / small.width)
            if (small !== photo) small.recycle()
            if (found == null) return CardView(photo, CardQuad.ofImage(photo.width, photo.height), detected = false)
            // Quer liegende Karte aufstellen; ob sie dabei auf dem Kopf steht, zeigt der Text.
            return CardView(photo, if (found.isPortrait) found else found.turned(1), detected = true)
        }

        /** Verkleinert schrittweise auf die Hälfte: ein einziger großer Schritt würde Bildpunkte überspringen. */
        private fun thumbnail(source: Bitmap, longest: Int): Bitmap {
            var current = source
            while (true) {
                val side = maxOf(current.width, current.height)
                if (side <= longest) return current
                val scale = maxOf(0.5f, longest.toFloat() / side)
                val next = Bitmap.createScaledBitmap(
                    current,
                    Math.round(current.width * scale).coerceAtLeast(1),
                    Math.round(current.height * scale).coerceAtLeast(1),
                    true,
                )
                if (current !== source) current.recycle()
                current = next
            }
        }

        private fun pixelsOf(bitmap: Bitmap): IntArray {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return pixels
        }

        private fun artOf(bitmap: Bitmap): CardArt? = CardArt.of(pixelsOf(bitmap), bitmap.width, bitmap.height)
    }
}
