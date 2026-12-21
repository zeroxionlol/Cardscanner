package com.zeroxion.cardscanner.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.zeroxion.cardscanner.data.Script
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Erkannter Text: die ganze Karte und zusätzlich die vergrößert gelesenen untersten Kartenzeilen,
 * je nach Lesbarkeit aus mehreren Durchgängen.
 *
 * @param art vergleicht das Motiv der fotografierten Karte mit Bildern aus der Datenbank
 */
data class CardText(val lines: List<OcrLine>, val bottomLines: List<OcrLine>, val art: ArtComparer? = null)

/** Texterkennung direkt auf dem Gerät (ML Kit). */
object TextReader {
    /** Wie ein Streifen vor dem Lesen aufbereitet wird. */
    private enum class Filter { NONE, HOLO, LOCAL_DARK, LOCAL_LIGHT }

    /** Rechnet abseits der Oberfläche; [photo] ist ein importiertes, aufrechtes Foto. */
    suspend fun read(photo: File, script: Script = Script.LATIN): CardText = withContext(Dispatchers.Default) {
        val bitmap = BitmapFactory.decodeFile(photo.path) ?: throw IOException("Foto nicht lesbar")
        // Die Modelle für Japanisch, Koreanisch und Chinesisch lesen lateinische Zeichen und Ziffern mit.
        val recognizer = when (script) {
            Script.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            Script.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
            Script.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            Script.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        try {
            val (card, firstPass) = upright(recognizer, CardView.of(bitmap))
            var lines = firstPass

            // Name auf Holo- oder Full-Art-Karten nicht lesbar: Kopfzeile vergrößert und gefiltert lesen.
            if (card.detected && CardTextParser.parse(lines).names.isEmpty()) {
                val head = Band(0, (card.height * 0.16f).toInt())
                for (filter in listOf(Filter.LOCAL_LIGHT, Filter.LOCAL_DARK)) {
                    lines = lines + readBand(recognizer, card, head, 1.8f, filter)
                    if (CardTextParser.parse(lines).names.isNotEmpty()) break
                }
            }

            // Die Kartennummer ist sehr klein gedruckt. Die untersten Kartenzeilen werden deshalb
            // vergrößert ein zweites Mal gelesen – das trifft sie deutlich zuverlässiger.
            // Ist die Karte im Foto nicht gefunden worden, ergibt sich ihre Lage aus dem Text des
            // ersten Durchgangs: sie füllt das Foto nicht immer.
            val band = if (card.detected) Band((card.height * 0.86f).toInt(), (card.height * 1.04f).toInt())
            else TextLayout.bottomBand(lines, card.width, card.height)
            val factor = TextLayout.zoom(lines, card.width, band.height)
            var bottom = readBand(recognizer, card, band, factor, Filter.NONE)

            // Auf Holo- und Glitzerkarten verschwindet die Nummer oft im Schimmer. Fehlt sie noch oder
            // widersprechen sich die Durchgänge, wird derselbe Streifen aufbereitet noch einmal gelesen:
            // ohne Farbreflexe, mit örtlichem Kontrast und zuletzt auf helle Schrift hin.
            for (filter in listOf(Filter.HOLO, Filter.LOCAL_DARK, Filter.LOCAL_LIGHT)) {
                val parsed = CardTextParser.parse(lines, bottom)
                if (parsed.hasSetNumber && parsed.otherNumbers.isEmpty()) break
                bottom = bottom + readBand(recognizer, card, band, factor, filter)
            }
            var art = card
            // Immer noch keine Nummer: vielleicht war das gefundene Viereck gar nicht die Karte. Dann
            // zählt das ganze Foto, sofern dort eine Nummer steht.
            if (card.detected && CardTextParser.parse(lines, bottom).localId == null) {
                val whole = CardView(bitmap, CardQuad.ofImage(bitmap.width, bitmap.height), detected = false)
                val wholeLines = readWhole(recognizer, whole)
                val wholeBand = TextLayout.bottomBand(wholeLines, whole.width, whole.height)
                val wholeBottom =
                    readBand(recognizer, whole, wholeBand, TextLayout.zoom(wholeLines, whole.width, wholeBand.height), Filter.NONE)
                if (CardTextParser.parse(wholeLines, wholeBottom).localId != null) {
                    lines = wholeLines
                    bottom = wholeBottom
                    art = whole
                }
            }
            CardText(lines, bottom, runCatching { art.artComparer() }.getOrNull())
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    /** Liest die ganze Karte und dreht sie vorher richtig herum, falls sie quer oder auf dem Kopf liegt. */
    private suspend fun upright(recognizer: TextRecognizer, card: CardView): Pair<CardView, List<OcrLine>> {
        val lines = readWhole(recognizer, card)
        val turns = TextLayout.quarterTurns(lines)
        if (turns != 0) {
            val turned = card.turned(turns)
            return turned to readWhole(recognizer, turned)
        }
        if (!card.detected || TextLayout.letters(lines) >= ENOUGH_LETTERS) return card to lines
        // Kaum Text: vielleicht steht die Karte auf dem Kopf.
        val flipped = card.turned(2)
        val flippedLines = readWhole(recognizer, flipped)
        return if (TextLayout.letters(flippedLines) > TextLayout.letters(lines) * 2) flipped to flippedLines
        else card to lines
    }

    /** So viele Buchstaben liefert auch eine schlecht lesbare Karte, wenn sie richtig herum liegt. */
    private const val ENOUGH_LETTERS = 25

    private suspend fun readWhole(recognizer: TextRecognizer, card: CardView): List<OcrLine> {
        // Etwas Luft um die Karte: die gefundenen Kanten können der gedruckte Innenrahmen sein.
        val dx = if (card.detected) card.width * MARGIN else 0f
        val dy = if (card.detected) card.height * MARGIN else 0f
        val view = card.render(-dx, -dy, card.width + dx, card.height + dy, 1f)
        return try {
            recognize(recognizer, view, -dx, -dy, 1f)
        } finally {
            view.recycle()
        }
    }

    private const val MARGIN = 0.04f

    /** Liest einen Streifen der Karte vergrößert; die Zeilen kommen in Koordinaten der ganzen Karte zurück. */
    private suspend fun readBand(
        recognizer: TextRecognizer,
        card: CardView,
        band: Band,
        factor: Float,
        filter: Filter,
    ): List<OcrLine> {
        if (band.height < 24 || card.width < 24) return emptyList()
        val dx = if (card.detected) card.width * MARGIN else 0f
        var strip: Bitmap? = null
        return try {
            strip = card.render(-dx, band.top.toFloat(), card.width + dx, band.bottom.toFloat(), factor)
            if (filter != Filter.NONE) {
                val pixels = IntArray(strip.width * strip.height)
                strip.getPixels(pixels, 0, strip.width, 0, 0, strip.width, strip.height)
                // Umgebung für den örtlichen Kontrast: gut eine Textzeile in jede Richtung.
                val radius = (card.width * factor * 0.02f).toInt()
                when (filter) {
                    Filter.HOLO -> HoloFilter.apply(pixels)
                    Filter.LOCAL_DARK -> HoloFilter.applyLocal(pixels, strip.width, radius, lightText = false)
                    else -> HoloFilter.applyLocal(pixels, strip.width, radius, lightText = true)
                }
                strip.setPixels(pixels, 0, strip.width, 0, 0, strip.width, strip.height)
            }
            recognize(recognizer, strip, -dx, band.top.toFloat(), factor)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        } catch (e: OutOfMemoryError) {
            emptyList()
        } finally {
            strip?.recycle()
        }
    }

    private suspend fun recognize(
        recognizer: TextRecognizer,
        bitmap: Bitmap,
        offsetX: Float,
        offsetY: Float,
        factor: Float,
    ): List<OcrLine> = suspendCancellableCoroutine { cont ->
        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    val lines = ArrayList<OcrLine>()
                    for (block in result.textBlocks) {
                        for (line in block.lines) {
                            val box = line.boundingBox ?: continue
                            lines += OcrLine(
                                text = line.text,
                                top = (offsetY + box.top / factor).toInt(),
                                bottom = (offsetY + box.bottom / factor).toInt(),
                                left = (offsetX + box.left / factor).toInt(),
                                right = (offsetX + box.right / factor).toInt(),
                                angle = line.angle,
                            )
                        }
                    }
                    if (cont.isActive) cont.resume(lines)
                }
                .addOnFailureListener { error ->
                    if (cont.isActive) cont.resumeWithException(error)
                }
        } catch (e: Exception) {
            if (cont.isActive) cont.resumeWithException(e)
        }
    }
}
