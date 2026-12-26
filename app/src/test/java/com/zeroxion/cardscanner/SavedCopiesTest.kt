package com.zeroxion.cardscanner

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.zeroxion.cardscanner.data.CardGroup
import com.zeroxion.cardscanner.data.CardInfo
import com.zeroxion.cardscanner.data.CollectionItem
import com.zeroxion.cardscanner.data.CollectionStore
import com.zeroxion.cardscanner.data.SavedCopies
import com.zeroxion.cardscanner.data.VARIANT_HOLO
import com.zeroxion.cardscanner.data.VARIANT_NORMAL
import com.zeroxion.cardscanner.scan.ParsedCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Hinweis beim Scannen, wenn die Karte schon in der gewählten Kategorie liegt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SavedCopiesTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val niklas = CardGroup("g1", "Niklas Karten")
    private val lena = CardGroup("g2", "Lenas Karten")
    private val groups = listOf(niklas, lena)

    private fun card(id: String = "sv03-125", lang: String = "de") = CardInfo(
        id = id, lang = lang, name = "Glurak-ex", localId = "125", setId = "sv03",
        setName = "Obsidian Flammen", officialCount = 197, rarity = null, imageBase = null,
        normal = null, holo = null, priceUpdated = null, idProduct = null,
    )

    private fun item(
        groupId: String?,
        card: CardInfo = card(),
        variant: String = VARIANT_NORMAL,
        quantity: Int = 1,
    ) = CollectionItem("$groupId-${card.lang}-$variant", card, null, variant, quantity, 1L, 1L, groupId)

    @Test
    fun onlyTheChosenCategoryCounts() {
        val items = listOf(item(niklas.id))
        assertEquals("Schon in „Niklas Karten“ gespeichert", SavedCopies.of(card(), items, groups, niklas.id)?.title)
        assertNull(SavedCopies.of(card(), items, groups, lena.id))
        assertNull(SavedCopies.of(card(), items, groups, null))
        assertNull(SavedCopies.of(card("sv03-126"), items, groups, niklas.id))
    }

    @Test
    fun withoutCategoryOnlyUnsortedCardsCount() {
        val items = listOf(item(null))
        assertEquals("Schon ohne Kategorie gespeichert", SavedCopies.of(card(), items, groups, null)?.title)
        // Gelöschte Kategorie: Dort würde die Karte ohne Kategorie gespeichert.
        assertNotNull(SavedCopies.of(card(), items, groups, "gelöscht"))
        assertNull(SavedCopies.of(card(), items, groups, niklas.id))
    }

    @Test
    fun detailsListVariantsAndOtherLanguages() {
        val items = listOf(
            item(niklas.id, quantity = 2),
            item(niklas.id, variant = VARIANT_HOLO),
            item(niklas.id, card = card(lang = "en")),
            item(niklas.id, card = card(lang = "ja")),
        )
        assertEquals(
            "2× Normal · 1× Holo / Reverse · 1× Normal (EN)",
            SavedCopies.of(card(), items, groups, niklas.id)?.details,
        )
    }

    /** Vom Scan-Ergebnis bis zur Meldung nach dem Speichern, die den Auslöser frei lassen muss. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun noticeFollowsTheCategoryAndMessageLeavesTheShutterFree() {
        val app: Application = RuntimeEnvironment.getApplication()
        val (first, second) = runBlocking {
            val store = CollectionStore(app)
            val first = store.addGroup(niklas.name)
            store.add(item(first.id))
            first to store.addGroup(lena.name)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val factory = viewModelFactory { initializer { MainViewModel(app) } }
        val vm = ViewModelProvider(controller.get(), factory)[MainViewModel::class.java]
        vm.setScanGroup(first.id)
        controller.setup()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.items.value.isNotEmpty()
        }
        compose.onNodeWithText("Binder").performClick()
        compose.onNodeWithText("Scannen").performClick()

        showResult(vm, File(app.filesDir, "foto.jpg"))
        val notice = "Schon in „Niklas Karten“ gespeichert"
        compose.onNodeWithText(notice).assertIsDisplayed()
        preview(controller.get(), "scan-schon-gespeichert")
        vm.setScanGroup(second.id)
        compose.waitForIdle()
        compose.onNodeWithText(notice).assertDoesNotExist()

        compose.onNodeWithText("Zur Sammlung").performClick()
        val message = "Glurak-ex wurde zu „Lenas Karten“ hinzugefügt."
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(message).assertIsDisplayed()
        preview(controller.get(), "scan-meldung")
        val text = compose.onNodeWithText(message).fetchSemanticsNode().boundsInRoot
        val shutter = compose.onNodeWithContentDescription("Foto aufnehmen").fetchSemanticsNode().boundsInRoot
        assertTrue("Meldung ($text) verdeckt den Auslöser ($shutter)", text.bottom < shutter.top)
        controller.pause().stop().destroy()
    }

    /** Setzt ein fertiges Scan-Ergebnis ein: Texterkennung und Kartendatenbank gibt es im Test nicht. */
    @Suppress("UNCHECKED_CAST")
    private fun showResult(vm: MainViewModel, photo: File) {
        val field = MainViewModel::class.java.getDeclaredField("_scan").apply { isAccessible = true }
        (field.get(vm) as MutableStateFlow<ScanState>).value =
            ScanState.Result(photo, ParsedCard(listOf("Glurak-ex"), "125", 197), listOf(card()), card())
        compose.waitForIdle()
    }

    private fun preview(activity: MainActivity, name: String) {
        if (System.getenv("PREVIEW") != "1") return
        val view = activity.window.decorView
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val out = File("build/previews").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
