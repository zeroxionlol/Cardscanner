package com.zeroxion.cardscanner

import android.os.Looper
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * Neue Bilder entstehen nur, wenn der Test die Uhr vorstellt. Ohne das zeichnen die endlosen Animationen
 * der App in Robolectric ununterbrochen weiter, bis der Speicher voll ist und Compose abbricht.
 */
class PausedFrames : ExternalResource() {
    override fun before() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    /**
     * Arbeitet das zuletzt angeforderte Bild noch ab. Compose merkt es sich über den Test hinaus; verwirft
     * Robolectric es beim Aufräumen, wartet Compose im nächsten Test vergeblich darauf und zeichnet nichts.
     */
    override fun after() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }
}
