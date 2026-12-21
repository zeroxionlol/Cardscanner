package com.zeroxion.cardscanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.zeroxion.cardscanner.ui.TypeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Startet die App wie auf dem Handy – fängt Abstürze beim Öffnen ab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppStartTest {
    /** Hält die endlosen Animationen an; sie liefen im Test sonst, bis der Speicher voll ist. */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun typeThemesLoad() {
        assertEquals(TypeTheme.FIRE, TypeTheme.of("fire"))
        assertEquals(TypeTheme.CLASSIC, TypeTheme.of(null))
        TypeTheme.entries.forEach { it.heroBrush; it.accentBrush }
    }

    @Test
    fun onlyNeutralStandsStill() {
        assertEquals(TypeTheme.NEUTRAL, TypeTheme.of("neutral"))
        assertEquals(listOf(TypeTheme.NEUTRAL), TypeTheme.entries.filterNot { it.animated })
    }

    /** Die gespeicherte neutrale Farbwelt nimmt beim Zeichnen eigene Wege (andere Flächen, keine Übergänge). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun mainActivityStartsInNeutral() {
        RuntimeEnvironment.getApplication().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putString("theme", TypeTheme.NEUTRAL.key).commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        val view = controller.get().window.decorView
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        if (System.getenv("PREVIEW") == "1") {
            val out = File("build/previews").apply { mkdirs() }
            File(out, "app-neutral.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertFalse("App hat sich sofort wieder geschlossen", controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun mainActivityStarts() {
        println("DIAG TEST appstart")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertFalse("App hat sich sofort wieder geschlossen", controller.get().isFinishing)
        controller.pause().stop().destroy()
    }
}
