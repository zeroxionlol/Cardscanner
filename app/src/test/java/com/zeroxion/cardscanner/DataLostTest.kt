package com.zeroxion.cardscanner

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import com.zeroxion.cardscanner.data.CardInfo
import com.zeroxion.cardscanner.data.CollectionItem
import com.zeroxion.cardscanner.data.CollectionStore
import com.zeroxion.cardscanner.data.VARIANT_NORMAL
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

    // Vorübergehend: Diagnose für den Build auf GitHub
    private fun dump(label: String, activity: MainActivity) {
        val vm = ViewModelProvider(activity)[MainViewModel::class.java]
        println("DIAG $label sameApp=${activity.application === app} same2=${RuntimeEnvironment.getApplication() === app}")
        println("DIAG dirs test=${app.filesDir} act=${activity.application.filesDir}")
        println("DIAG files=${app.filesDir.listFiles()?.map { it.name + ":" + it.length() }}")
        println("DIAG vm items=${vm.items.value.size} lost=${vm.dataLost.value} state=${activity.lifecycle.currentState}")
        println("DIAG looper idle=${shadowOf(Looper.getMainLooper()).isIdle} thread=${Thread.currentThread().name}")
        probe(vm)
    }

    private fun jobs(job: kotlinx.coroutines.Job, depth: Int = 0) {
        println("DIAG   " + "  ".repeat(depth) + job)
        job.children.forEach { jobs(it, depth + 1) }
    }

    private fun wait(what: String, condition: () -> Boolean) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) { println("DIAG   $what ok nach $it"); return }
            Thread.sleep(10)
        }
        println("DIAG   $what NICHT eingetreten")
    }

    private fun probe(vm: MainViewModel) {
        val scope = vm.viewModelScope
        println("DIAG vm=${System.identityHashCode(vm)} ctx=${scope.coroutineContext}")
        jobs(scope.coroutineContext[kotlinx.coroutines.Job]!!)
        runCatching {
            val c = Class.forName("kotlinx.coroutines.ThreadLocalEventLoop")
            val loop = c.getDeclaredMethod("currentOrNull\$kotlinx_coroutines_core").invoke(c.getField("INSTANCE").get(null))
            println("DIAG loop=$loop active=${loop?.javaClass?.getMethod("isUnconfinedLoopActive")?.invoke(loop)}")
        }.onFailure { println("DIAG loop? $it") }
        var a = false; var b = false; var c = false; var d = false
        val own = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        own.launch(Dispatchers.Main.immediate) { a = true }
        own.launch(Dispatchers.IO) { b = true }
        own.launch(Dispatchers.Main) { c = true }
        scope.launch { d = true }
        println("DIAG sofort immediate=$a scope=$d")
        wait("immediate") { a }; wait("io") { b }; wait("main") { c }; wait("scope") { d }
        val store = CollectionStore(app)
        runCatching { println("DIAG prefs=${app.getSharedPreferences("settings", 0).all}") }
        val fresh = scope.launch { println("DIAG store.items vorher ${store.items.value.size}") }
        jobs(fresh)
        jobs(scope.coroutineContext[kotlinx.coroutines.Job]!!)
    }

    private fun diagnosed(label: String, activity: MainActivity, block: () -> Unit) {
        dump("$label vorher", activity)
        try {
            block()
        } catch (e: Throwable) {
            dump("$label nachher", activity)
            println("DIAG frische VM"); val other = MainViewModel(app); probe(other)
            println("DIAG frisch items=${other.items.value.size} lost=${other.dataLost.value} files=${app.filesDir.list()?.toList()}")
            throw e
        }
    }

    @Test
    fun warningStaysUntilConfirmed() {
        file.writeText("kaputt")
        println("DIAG TEST warning")
        val first = MainViewModel(app)
        probe(first)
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
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        diagnosed("dialog", controller.get()) { compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() } }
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

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val vm = ViewModelProvider(controller.get())[MainViewModel::class.java]
        diagnosed("ohne", controller.get()) { compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.items.value.isNotEmpty()
        } }
        compose.onNodeWithText(title).assertDoesNotExist()
        controller.pause().stop().destroy()
    }
}
