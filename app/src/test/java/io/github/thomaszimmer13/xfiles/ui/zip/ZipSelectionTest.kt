package io.github.thomaszimmer13.xfiles.ui.zip

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Lot C : dans une archive, Partager, Détails et la sélection multiple (extraire plusieurs éléments d'un coup). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZipSelectionTest {

    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int) = app.getString(id)
    private lateinit var zip: File

    @Before fun setUp() {
        zip = File(tmp.newFolder("Docs"), "photos.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, text) in listOf("a.txt" to "a", "b.txt" to "bb", "c.txt" to "ccc")) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
    }

    private fun show(): ZipViewModel {
        val viewModel = ZipViewModel(app)
        compose.setContent { ZipScreen(zipPath = zip.path, inner = "", focusRoute = null, onOpen = {}, onBack = {}, viewModel = viewModel) }
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription("c.txt,", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        return viewModel
    }

    private fun actions(name: String) = compose.onNode(hasContentDescription("$name,", substring = true))
        .fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.map { it.label }

    @Test fun archiveRowsOfferShareSelectDetails() {
        show()
        assertEquals(
            listOf(R.string.action_open_with, R.string.action_share, R.string.action_extract, R.string.action_select, R.string.action_details).map(::s),
            actions("a.txt"),
        )
        // Détails : un dialogue avec un titre et l'emplacement dans l'archive.
        compose.onNode(hasContentDescription("a.txt,", substring = true)).fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == s(R.string.action_details) }.action()
        compose.waitForIdle()
        compose.onNode(hasText(s(R.string.details_title))).assertExists()
    }

    @Test fun selectionExtractsSeveral() {
        val viewModel = show()
        compose.onNode(hasContentDescription("a.txt,", substring = true)).fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == s(R.string.action_select) }.action()
        compose.waitForIdle()
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertCountEquals(3)
        assertTrue(actions("b.txt").isEmpty())
        compose.onNode(hasContentDescription("c.txt,", substring = true)).fetchSemanticsNode().config[SemanticsActions.OnClick].action?.invoke()
        compose.waitForIdle()
        assertEquals(setOf("a.txt", "c.txt"), viewModel.selection.value.selected)

        val children = io.github.thomaszimmer13.xfiles.data.archive.ZipArchive.children(viewModel.state.value.entries, "")
        val dir = zip.parentFile!!
        viewModel.extractSelection(zip.path, children)
        // L'extraction passe par des fils d'arrière-plan : on laisse tourner la boucle principale.
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 30_000 && !(File(dir, "a.txt").isFile && File(dir, "c.txt").isFile)) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
        assertTrue(dir.list()?.toList().toString(), File(dir, "a.txt").isFile && File(dir, "c.txt").isFile)
        assertEquals("ccc", File(dir, "c.txt").readText())
        assertFalse(File(dir, "b.txt").exists())
        assertFalse(viewModel.selection.value.selecting)
    }
}
