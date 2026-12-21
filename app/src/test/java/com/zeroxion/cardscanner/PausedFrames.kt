package com.zeroxion.cardscanner

import org.junit.rules.ExternalResource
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
}
