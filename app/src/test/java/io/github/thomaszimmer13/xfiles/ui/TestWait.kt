package io.github.thomaszimmer13.xfiles.ui

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import org.robolectric.shadows.ShadowLooper

/**
 * Attend [condition] en faisant tourner la boucle principale : le travail lancé sur Dispatchers.IO reprend
 * sur le fil principal, et `waitUntil` seul ne le fait pas toujours avancer quand la machine est chargée
 * (échecs aléatoires en CI).
 */
fun ComposeContentTestRule.waitLooping(timeoutMs: Long = 60_000, condition: () -> Boolean) {
    val start = System.currentTimeMillis()
    while (!condition()) {
        if (System.currentTimeMillis() - start > timeoutMs) throw AssertionError("Condition non atteinte en $timeoutMs ms")
        ShadowLooper.idleMainLooper()
        Thread.sleep(20)
        waitForIdle()
    }
}
