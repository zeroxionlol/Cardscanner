package com.zeroxion.cardscanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.zeroxion.cardscanner.data.TcgDexApi
import com.zeroxion.cardscanner.scan.ArtComparer
import com.zeroxion.cardscanner.scan.CardArt
import com.zeroxion.cardscanner.scan.CardMatcher
import com.zeroxion.cardscanner.scan.CardTextParser
import com.zeroxion.cardscanner.scan.CardView
import com.zeroxion.cardscanner.scan.OcrLine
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

    /**
     * Scan der Mew VMAX vom Handy: Name verlesen, Nummer unlesbar. Name, KP und Motiv müssen trotzdem
     * zu Original oder Nachdruck führen; beide zeigen dasselbe Bild. [mewScan] ist das echte Foto als grobes Farbraster.
     * Läuft nur mit LIVE_API=1.
     */
    @Test
    fun matcherFindsMewFromPhoneScan() = runBlocking {
        assumeTrue(System.getenv("LIVE_API") == "1")
        val parsed = CardTextParser.parse(
            listOf(
                OcrLine("VAX MewVAaY", 100, 170, 60, 650),
                OcrLine("KP310", 90, 170, 980, 1220),
                OcrLine("FUSIONS-", 220, 280, 900, 1260),
                OcrLine("ANGRIFF", 270, 300, 1080, 1260),
                OcrLine("Schwäche x2", 1650, 1680, 100, 400),
            ),
        )
        val pixels = mewScan.joinToString("").chunked(6).map { it.toInt(16) or (0xFF shl 24) }.toIntArray()
        val own = CardArt.of(pixels, 16, 22)!!
        val reader = ArtComparer { file ->
            val image = BitmapFactory.decodeByteArray(file, 0, file.size) ?: return@ArtComparer null
            val other = IntArray(image.width * image.height)
            image.getPixels(other, 0, image.width, 0, 0, image.width, image.height)
            CardArt.of(other, image.width, image.height)?.let { own.similarity(it) }
        }
        for (brief in TcgDexApi.searchByNameAndHp("de", "Mew", 310)) {
            val similarity = brief.imageUrl?.let { TcgDexApi.smallImage(it) }?.let { reader.similarity(it) }
            println("LIVE mew ${brief.id} ${brief.name}: aehnlich=$similarity")
        }
        val textOnly = CardMatcher.find(parsed, "de")
        println("LIVE mew nur Text: ${textOnly.map { it.id + " " + it.name }}")
        val found = CardMatcher.find(parsed, "de", reader)
        println("LIVE mew mit Bild: ${found.map { it.id + " " + it.name + " " + it.lang }}")
        assertTrue(textOnly.take(3).all { it.name.contains("Mew") && it.name.contains("VMAX") })
        assertEquals(setOf("swsh8-114", "30th-c-026"), found.take(2).map { it.id }.toSet())
    }

    private val mewScan = listOf(
        "382d284a403b4b38355e5755696761575b5d5f6365776b638876759b87869e78759365608a687796687ca27688b18d96",
        "483b3a5d515055514e47433f5f5852594a4474564e645d59757371726b6e8a564d8a6a648575718a797a816872a57b91",
        "403534604d4d6a5f59685b556e5c557361567c66537b655279746879767586665b8e776a997c77ad8786b18e8cc3959f",
        "5347446c5a516e523d6f4533774c346d50367d522e824e127b542784645390665b8b696bac918ec0aaa2ceaea5dab2b2",
        "4e41404f4647604c486b4f437a5c467e614885634a835f3c825d3b9c6d5fa5796caa7e71b88e7ebda08fd6aaa1dcaab3",
        "4d494e62504f6c514c775c507b5839815a3a8562477e60508f675c846f71aa8076ad8072bc8b7aca9783d3a598d2a3b5",
        "5b505466494a7750478355408b57298a552e7d583c6b473d8a6760826f74a57f76aa857b9b8887ca9b8ab4a0accea8bf",
        "645355684d4e82594fa88473b68e6fb48e729c7e5e76584179605f9e7f7ba487828c848d92919bcba291afaebfd0b2c1",
        "624f5363494c816759a07863a37b65a5704f8362498d6552836459826264a2817fa98983b8968ebfa1a0b7bacbcabbd1",
        "5c4b50533a4155342d6b422d835f53784f4184615888655e917f80906565a37473ad7972a97d76b093a5c2bdcbd2d6e1",
        "544b52462f3a4532375635227e5947765a568369658860588d73728c6766a07875ab8479a3837dbd9bafc2b8d4d5d8d8",
        "5c54593c2e3f322836412a245b3e293e4953736262867878897372927a7aa68983a88780ac8e72c7a382d8c0a8dad7d0",
        "6a605d3f3a46272333332429453529363540444e5e8677728d8483968d8d9f8683978290b6a2aacfac72dcbf93e4e2de",
        "5e5450554b4b4e3936644a416350496a575479605b7e6764796262796f77887779998ea3cdbecddccdcae6e2ddf1ebe1",
        "504949483d3a4e433f3e3c413a34385d4d4b5e5453625b5e716764827a748a807d9ea0aaddd9deece3ddf2e7e2f5e9dd",
        "433d3f37313251443f5a4a446058535b585757595c545f6d5e656e867f7c9f9087cfb9abebe1d8eae0dbf2e0d2f9e8d2",
        "3728203223282a202431262231312e5151545c56575a5c60636771757a88a99993caaea0eac6b3dfd2c5d3cbc2f8dfa6",
        "33251c2f28293229273f2f2d403f403f3f3f43434446484a4f5051635f6188706da79c92c3afa2d4bcabc5bcaef6d98b",
        "31241c2824252725233127264b39353932303c39363938364a4442715658876666937e7aa7a093d1c1abe9d6b6f1dcc4",
        "2e27222322261c1b1e262320342e21312e243d342a443a334e494a534b525d56605e5a616f71779fa5a6dad9d0eedbd8",
        "32261f31292e272226272124291d2033292a484039534b435d535053484e6d68717d787b827f808c8486c0b0a3e9d8cc",
        "3a29143a28193a2618482b18512f1b5e3f1f67502c7660336f5d3b7361427262437a6946827b757e747c9d8e8fd8c6b9",
    )
}
