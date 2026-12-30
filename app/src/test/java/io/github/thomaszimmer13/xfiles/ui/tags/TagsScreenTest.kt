package io.github.thomaszimmer13.xfiles.ui.tags

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.media.Id3Fields
import io.github.thomaszimmer13.xfiles.data.media.Id3Tags
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Écran « Informations du MP3 », pour un fichier et pour plusieurs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagsScreenTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()

    private fun mp3(name: String, fields: Id3Fields): File {
        val frame = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0) + ByteArray(413)
        val raw = File(tmp.root, "brut").apply { writeBytes(frame + frame + frame) }
        return File(tmp.root, name).also { Id3Tags.write(raw, fields, it); raw.delete() }
    }

    private fun show(files: List<File>): () -> Boolean {
        var closed = false
        val generation = app.container.pendingTags.set(files.map { it.path })
        val vm = TagsViewModel(app)
        compose.setContent { TagsScreen(generation, onBack = { closed = true }, viewModel = vm) }
        compose.waitLooping { !vm.state.value.loading }
        return { closed }
    }

    private fun save(closed: () -> Boolean) {
        compose.onNode(hasText(app.getString(R.string.action_save))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitLooping { closed() && !app.container.transfers.isBusy }
    }

    @Test fun oneFile() {
        val file = mp3("a.mp3", Id3Fields(title = "Ancien", artist = "Qui"))
        val closed = show(listOf(file))
        assertTrue(compose.onAllNodes(hasContentDescription("Informations de a.mp3")).fetchSemanticsNodes().isNotEmpty())
        compose.onNode(hasSetTextAction() and hasText("Titre")).performTextReplacement(" Nouveau ")
        save(closed)
        assertEquals(Id3Fields(title = "Nouveau", artist = "Qui"), Id3Tags.read(file))
        assertArrayEquals("aucun fichier provisoire ne reste", arrayOf("a.mp3"), tmp.root.list())
    }

    /** Plusieurs : seul ce qui est tapé change ; les titres, différents, restent. */
    @Test fun severalFiles() {
        val files = listOf(mp3("1.mp3", Id3Fields(title = "Un", album = "X", year = "2001")), mp3("2.mp3", Id3Fields(title = "Deux", album = "X")))
        val fake = File(tmp.root, "faux.mp3").apply { writeText("texte") }
        val closed = show(files + fake)
        assertTrue(compose.onAllNodes(hasText("1 fichier n'est pas un MP3 lisible", substring = true)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasText("Titre, valeurs différentes")).fetchSemanticsNodes().isNotEmpty())
        compose.onNode(hasSetTextAction() and hasText("Album")).performTextReplacement("Compilation")
        compose.onNode(hasText(app.getString(R.string.tags_number))).performSemanticsAction(SemanticsActions.OnClick)
        save(closed)
        assertEquals(Id3Fields(title = "Un", album = "Compilation", year = "2001", track = "1/2"), Id3Tags.read(files[0]))
        assertEquals(Id3Fields(title = "Deux", album = "Compilation", track = "2/2"), Id3Tags.read(files[1]))
        assertEquals("texte", fake.readText())
    }

    @Test fun nothingTypedWritesNothing() {
        val file = mp3("a.mp3", Id3Fields(title = "T")).apply { setLastModified(1_000_000_000_000) }
        val vm = TagsViewModel(app).also { app.container.pendingTags.set(listOf(file.path)) }
        vm.load()
        compose.waitLooping { !vm.state.value.loading }
        vm.type(TagField.TITLE, "autre")
        vm.type(TagField.TITLE, "T")
        vm.save()
        assertEquals(false, vm.state.value.done)
        assertEquals(1_000_000_000_000, file.lastModified())
    }
}
