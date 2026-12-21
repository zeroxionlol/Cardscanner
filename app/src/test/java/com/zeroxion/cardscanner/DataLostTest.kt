package com.zeroxion.cardscanner

import android.app.Application
import android.os.Looper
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/** Unlesbare Daten ohne Sicherung: Der Nutzer erfährt es, und zwar so lange, bis er es bestätigt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataLostTest {
    @get:Rule
    val pausedFrames = PausedFrames()

    private val app: Application = RuntimeEnvironment.getApplication()
    private val file = File(app.filesDir, "collection.json")

    /** Lässt Hauptthread und Hintergrundarbeit laufen, bis [condition] gilt. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("Nicht eingetreten: $what")
    }

    private fun setAsideFiles() =
        app.filesDir.listFiles().orEmpty().filter { it.name.startsWith("collection.json.defekt-") }

    @Test
    fun warningStaysUntilConfirmed() {
        file.writeText("kaputt")
        val first = MainViewModel(app)
        waitUntil("Warnung nach dem Laden") { first.dataLost.value }
        assertTrue(setAsideFiles().single().readText() == "kaputt")

        // Neustart ohne Bestätigung: Die defekte Datei liegt schon beiseite, die Warnung bleibt trotzdem.
        val second = MainViewModel(app)
        assertTrue(second.dataLost.value)
        second.confirmDataLost()
        assertFalse(second.dataLost.value)

        assertFalse(MainViewModel(app).dataLost.value)
        assertTrue("Bestätigen darf die defekte Datei nicht löschen", setAsideFiles().size == 1)
    }

    @Test
    fun dialogIsShownOnStart() {
        file.writeText("kaputt")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitUntil("Dialog sichtbar") { ShadowDialog.getLatestDialog()?.isShowing == true }
        controller.pause().stop().destroy()
    }

    @Test
    fun noDialogWithoutDamage() {
        file.writeText("[]")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(10)
        }
        assertTrue(ShadowDialog.getShownDialogs().isEmpty())
        controller.pause().stop().destroy()
    }
}
