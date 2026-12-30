package io.github.thomaszimmer13.xfiles.ui.incoming

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Fenêtre d'un fichier ouvert depuis une autre app : le contenu tout de suite, Retour rend la main. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenedFileAppTest {
    @get:Rule val compose = createComposeRule()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()

    private fun offer(name: String, bytes: ByteArray): Uri = Uri.parse("content://mail/$name").also {
        shadowOf(app.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(bytes) }
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() ||
        compose.onAllNodes(hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test fun anArchiveOpensAtOnceAndBackCloses() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("lettre.txt")); z.write("bonjour".toByteArray()); z.closeEntry() }
        }.toByteArray()
        var closed = 0
        compose.setContent { OpenedFileApp(offer("envoi.zip", zip), "application/zip", onClose = { closed++ }) }
        compose.waitLooping { shown("lettre.txt") }
        assertTrue(shown(app.getString(R.string.received_save)))
        assertEquals(0, closed)
        compose.onNode(hasContentDescription(app.getString(R.string.action_back))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitLooping { closed > 0 }
        assertEquals(1, closed)
    }

    @Test fun anUnknownTypeSaysSoAndStays() {
        var closed = 0
        compose.setContent { OpenedFileApp(offer("photo.jpg", ByteArray(3)), "image/jpeg", onClose = { closed++ }) }
        compose.waitLooping { shown("ne sait pas ouvrir") }
        assertTrue(shown("photo.jpg"))
        assertEquals(0, closed)
    }

    @Test fun anUnreadableFileSaysSo() {
        compose.setContent { OpenedFileApp(null, null, onClose = {}) }
        compose.waitLooping { shown("Impossible de lire ce fichier") }
        assertFalse(shown(app.getString(R.string.received_save)))
    }
}
