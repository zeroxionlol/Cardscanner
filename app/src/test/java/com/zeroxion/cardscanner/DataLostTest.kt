package com.zeroxion.cardscanner

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.zeroxion.cardscanner.data.CardInfo
import com.zeroxion.cardscanner.data.CollectionItem
import com.zeroxion.cardscanner.data.CollectionStore
import com.zeroxion.cardscanner.data.VARIANT_NORMAL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File

/** Unlesbare Daten ohne Sicherung: Der Nutzer erfährt es, und zwar so lange, bis er es bestätigt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataLostTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app: Application = RuntimeEnvironment.getApplication()
    private val file = File(app.filesDir, "collection.json")
    private val title = "Gespeicherte Daten nicht lesbar"

    private fun setAsideFiles() =
        app.filesDir.listFiles().orEmpty().filter { it.name.startsWith("collection.json.defekt-") }

    /**
     * Startet die App mit der Sammlung dieses Tests. Android merkt sich für ViewModels die erste
     * Application im Prozess; ohne eigenes ViewModel läse die App die Dateien eines früheren Tests.
     */
    private fun startApp(): ActivityController<MainActivity> {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val factory = viewModelFactory { initializer { MainViewModel(app) } }
        ViewModelProvider(controller.get(), factory)[MainViewModel::class.java]
        return controller.setup()
    }

    @Test
    fun warningStaysUntilConfirmed() {
        file.writeText("kaputt")
        val first = MainViewModel(app)
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            first.dataLost.value
        }
        assertEquals("kaputt", setAsideFiles().single().readText())

        // Neustart ohne Bestätigung: Die defekte Datei liegt schon beiseite, die Warnung bleibt trotzdem.
        val second = MainViewModel(app)
        assertTrue(second.dataLost.value)
        second.confirmDataLost()
        assertFalse(second.dataLost.value)

        assertFalse(MainViewModel(app).dataLost.value)
        assertEquals("Bestätigen darf die defekte Datei nicht löschen", 1, setAsideFiles().size)
    }

    @Test
    fun dialogIsShownOnStartUntilConfirmed() {
        file.writeText("kaputt")
        val controller = startApp()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()

        compose.onNodeWithText("Verstanden").performClick()
        compose.onNodeWithText(title).assertDoesNotExist()
        controller.pause().stop().destroy()
    }

    @Test
    fun noDialogWithoutDamage() {
        val card = CardInfo(
            id = "sv03-125", lang = "de", name = "Glurak-ex", localId = "125", setId = "sv03",
            setName = "Obsidian Flammen", officialCount = 197, rarity = null, imageBase = null,
            normal = null, holo = null, priceUpdated = null, idProduct = null,
        )
        runBlocking { CollectionStore(app).add(CollectionItem("a", card, null, VARIANT_NORMAL, 1, 1L, 1L)) }

        val controller = startApp()
        val vm = ViewModelProvider(controller.get())[MainViewModel::class.java]
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.items.value.isNotEmpty()
        }
        compose.onNodeWithText(title).assertDoesNotExist()
        controller.pause().stop().destroy()
    }
}
