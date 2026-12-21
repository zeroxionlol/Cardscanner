package com.zeroxion.cardscanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.zeroxion.cardscanner.data.TcgDexApi
import com.zeroxion.cardscanner.scan.CardMatcher
import com.zeroxion.cardscanner.scan.CardView
import com.zeroxion.cardscanner.scan.ParsedCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** Prüft das Finden und Geraderichten der Karte mit echter Android-Grafik. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardViewTest {

    /** Legt [card] schräg und perspektivisch verzerrt auf einen Tisch. */
    private fun photoOf(card: Bitmap, glare: Boolean = false): Bitmap {
        val photo = Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(photo)
        canvas.drawColor(Color.rgb(70, 62, 58))
        val w = card.width.toFloat()
        val h = card.height.toFloat()
        val matrix = Matrix()
        matrix.setPolyToPoly(
            floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0,
            floatArrayOf(190f, 130f, 1370f, 200f, 1290f, 1870f, 110f, 1800f), 0, 4,
        )
        canvas.drawBitmap(card, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        if (glare) {
            canvas.drawColor(Color.argb(45, 255, 190, 90))
            canvas.drawCircle(1000f, 600f, 170f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) })
        }
        return photo
    }

    @Test
    fun straightensTheCard() {
        // Vier verschiedenfarbige Ecken auf einer weißen Karte.
        val card = Bitmap.createBitmap(630, 880, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        canvas.drawColor(Color.WHITE)
        val paint = Paint()
        val marks = listOf(
            Triple(60f, 60f, Color.RED), Triple(470f, 60f, Color.GREEN),
            Triple(470f, 720f, Color.BLUE), Triple(60f, 720f, Color.BLACK),
        )
        for ((x, y, color) in marks) canvas.drawRect(x, y, x + 100, y + 100, paint.apply { this.color = color })

        val view = CardView.of(photoOf(card))
        assertTrue(view.detected)
        val straight = view.render(0f, 0f, view.width.toFloat(), view.height.toFloat(), 1f)
        assertEquals(CardView.CARD_WIDTH, straight.width)
        for ((x, y, color) in marks) {
            val seen = straight.getPixel(((x + 50) / 630 * straight.width).toInt(), ((y + 50) / 880 * straight.height).toInt())
            assertEquals("Marke bei $x/$y", Integer.toHexString(color), Integer.toHexString(seen))
        }

        // Um 180° gedreht gelesen liegt die rote Marke unten rechts.
        val flipped = view.turned(2).render(0f, 0f, view.width.toFloat(), view.height.toFloat(), 1f)
        assertEquals(Color.RED, flipped.getPixel(flipped.width - 1 - straight.width * 110 / 630, flipped.height - 1 - straight.height * 110 / 880))
    }

    @Test
    fun photoWithoutCardIsUsedAsAWhole() {
        val plain = Bitmap.createBitmap(3000, 4000, Bitmap.Config.ARGB_8888)
        plain.eraseColor(Color.GRAY)
        val view = CardView.of(plain)
        assertTrue(!view.detected)
        assertEquals(1500 to 2000, view.width to view.height)
    }

    /**
     * Echte Kartenbilder, nachgestellt fotografiert: ist nur der Name lesbar, muss das Motiv unter
     * allen gleichnamigen Karten die richtige finden. Läuft nur mit LIVE_API=1.
     */
    @Test
    fun pictureDecidesBetweenCardsWithTheSameName() = runBlocking {
        assumeTrue(System.getenv("LIVE_API") == "1")
        val ids = listOf(
            "swsh3-136", "sv03-125", "sv03.5-025", "swsh8-114", "sv02-061", "sv04-073", "swsh1-065",
            "sv03.5-006", "sv03.5-150", "sv01-081", "sv08-057", "sm9-33",
        )
        var found = 0
        var tried = 0
        var detected = 0
        for (id in ids) {
            val card = TcgDexApi.card("de", id) ?: continue
            val file = card.imageUrl(high = true)?.let { TcgDexApi.smallImage(it) } ?: continue
            val image = BitmapFactory.decodeByteArray(file, 0, file.size) ?: continue
            tried++
            // Wie in der App: das Foto geht einmal durch JPEG.
            val jpeg = ByteArrayOutputStream().also { photoOf(image, glare = true).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
            val view = CardView.of(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
            if (view.detected) detected++
            val comparer = view.artComparer()
            val own = card.imageUrl()?.let { TcgDexApi.smallImage(it) }?.let { comparer.similarity(it) }
            val without = CardMatcher.find(ParsedCard(listOf(card.name), null, null), "de")
            val with = CardMatcher.find(ParsedCard(listOf(card.name), null, null), "de", comparer)
            if (with.firstOrNull()?.id == id) found++
            println("LIVE art $id ${card.name}: karte=${view.detected} aehnlich=$own ohneBild=${without.map { it.id }.indexOf(id)} mitBild=${with.map { it.id }.indexOf(id)} vorn=${with.firstOrNull()?.id}")
        }
        println("LIVE art: $found von $tried erkannt, $detected Karten gefunden")
        assertTrue("keine Bilder geladen", tried >= 6)
        assertTrue("nur $found von $tried", found >= tried * 0.7)
    }
}
