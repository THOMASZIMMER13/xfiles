package io.github.thomaszimmer13.xfiles.ui.remote

import android.os.Environment
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.TransferProgress
import io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess
import io.github.thomaszimmer13.xfiles.data.trash.TrashEntry
import io.github.thomaszimmer13.xfiles.ui.trash.TrashItem
import io.github.thomaszimmer13.xfiles.ui.trash.TrashRow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Lot B : sélection multiple dans un dossier distant (serveurs, comptes, Android/data) et dans la corbeille.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteSelectionTest {

    @get:Rule val compose = createComposeRule()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int) = app.getString(id)

    /** Serveur en mémoire : dossier /Docs avec trois fichiers. */
    private class FakeClient(val files: MutableMap<String, ByteArray>) : RemoteClient {
        override val isAlive = true
        override fun list(path: String): List<RemoteEntry> =
            files.keys.filter { RemoteClient.parent(it) == path }.sorted().map { RemoteEntry(RemoteClient.nameOf(it), it, false, files.getValue(it).size.toLong(), 0) }
        override fun download(path: String, out: OutputStream, progress: TransferProgress?) = out.write(files.getValue(path))
        override fun upload(input: InputStream, size: Long, path: String, progress: TransferProgress?) { files[path] = input.readBytes() }
        override fun mkdir(path: String) {}
        override fun rename(from: String, to: String) { files[to] = files.remove(from)!! }
        override fun delete(path: String, isDirectory: Boolean) { files.remove(path) }
        override fun close() {}
    }

    private val files = ConcurrentHashMap(mapOf("/Docs/a.txt" to "a".toByteArray(), "/Docs/b.txt" to "bb".toByteArray(), "/Docs/c.txt" to "ccc".toByteArray()))

    private fun show(): RemoteFolderViewModel {
        app.container.remote.connector = { FakeClient(files) }
        val viewModel = RemoteFolderViewModel(app)
        // Créé ici : la fabrique d'AndroidX garderait l'application du test précédent.
        val transferPanel = io.github.thomaszimmer13.xfiles.ui.transfer.TransferViewModel(app)
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                // Avancement et bilan des transferts : panneau commun à tous les écrans.
                io.github.thomaszimmer13.xfiles.ui.transfer.TransferPanel(transferPanel)
                RemoteFolderScreen(serverId = ShizukuAccess.SERVER_ID, path = "/Docs", onOpen = {}, onBack = {}, viewModel = viewModel)
            }
        }
        compose.waitLooping() { compose.onAllNodes(hasContentDescription("c.txt,", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        return viewModel
    }

    @After fun tearDown() {
        app.container.remote.connector = null
    }

    private fun actions(name: String) = compose.onNode(hasContentDescription("$name,", substring = true))
        .fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.map { it.label }

    @Test fun remoteRowsOfferOpenWithAndSelect() {
        show()
        val labels = actions("a.txt")
        assertTrue(labels.toString(), labels.containsAll(listOf(s(R.string.action_open_with), s(R.string.action_select))))
        // Supprimer reste la dernière action.
        assertEquals(s(R.string.remote_delete), labels.last())
    }

    @Test fun remoteSelectionDeletesSeveral() {
        val viewModel = show()
        compose.onNode(hasContentDescription("a.txt,", substring = true)).fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == s(R.string.action_select) }.action()
        compose.waitForIdle()
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertCountEquals(3)
        assertTrue(actions("b.txt").isEmpty())
        compose.onNode(hasContentDescription("b.txt,", substring = true)).fetchSemanticsNode().config[SemanticsActions.OnClick].action?.invoke()
        compose.waitForIdle()
        assertEquals(setOf("/Docs/a.txt", "/Docs/b.txt"), viewModel.state.value.selected)

        viewModel.deleteSelection()
        compose.waitLooping() { compose.onAllNodes(hasText(app.resources.getQuantityString(R.plurals.remote_deleted_many, 2, 2), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(setOf("/Docs/c.txt"), files.keys)
        assertFalse(viewModel.state.value.selecting)
        val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        compose.waitLooping() { compose.onAllNodes(focused.and(hasContentDescription("c.txt,", substring = true))).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun remoteSelectionDownloadsSeveral() {
        val viewModel = show()
        viewModel.startSelection()
        viewModel.toggleSelectAll()
        viewModel.downloadSelection()
        compose.waitLooping() { compose.onAllNodes(hasText(app.resources.getQuantityString(R.plurals.remote_downloaded_many, 3, 3), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        assertEquals("ccc", File(downloads, "c.txt").readText())
        assertTrue(File(downloads, "a.txt").isFile && File(downloads, "b.txt").isFile)
    }

    @Test fun trashRowsSelect() {
        val entry = TrashEntry("1-a", "/s/.xfiles-corbeille", "/s/Documents/Facture.pdf", "Facture.pdf", false, 2_000, null, System.currentTimeMillis())
        var selecting = false
        compose.setContent {
            TrashRow(TrashItem(entry, listOf("Documents")), 0, 1, null, {}, {}, {}, onSelect = { selecting = true })
        }
        val labels = compose.onNodeWithContentDescription("Facture.pdf,", substring = true).fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf(s(R.string.action_restore), s(R.string.action_select), s(R.string.action_delete_forever)), labels)
        compose.onNodeWithContentDescription("Facture.pdf,", substring = true).fetchSemanticsNode().config[SemanticsActions.CustomActions][1].action()
        assertTrue(selecting)
    }

    @Test fun trashRowInSelectionIsACheckbox() {
        val entry = TrashEntry("1-a", "/s/.xfiles-corbeille", "/s/Documents/Facture.pdf", "Facture.pdf", false, 2_000, null, System.currentTimeMillis())
        var toggled = 0
        compose.setContent {
            TrashRow(TrashItem(entry, listOf("Documents")), 0, 1, null, {}, {}, {}, onSelect = {}, selecting = true, selected = true, onToggle = { toggled++ })
        }
        val node = compose.onNodeWithContentDescription("Facture.pdf,", substring = true).fetchSemanticsNode()
        assertEquals(Role.Checkbox, node.config[SemanticsProperties.Role])
        assertEquals(ToggleableState.On, node.config[SemanticsProperties.ToggleableState])
        assertFalse(node.config.contains(SemanticsActions.CustomActions))
        node.config[SemanticsActions.OnClick].action?.invoke()
        assertEquals(1, toggled)
    }

    @Test fun remoteListRowInSelectionIsACheckbox() {
        compose.setContent {
            RemoteEntryList(
                entries = listOf(RemoteEntry("r.pdf", "/Docs/r.pdf", false, 10, 0)),
                listState = rememberLazyListState(),
                itemFocus = remember { FocusRequester() },
                focusedPath = null,
                selecting = true,
                selected = emptySet(),
            ) { EntryActions({}, {}, {}, {}, {}, {}, {}) }
        }
        val node = compose.onNodeWithContentDescription("r.pdf", substring = true).fetchSemanticsNode()
        assertEquals(Role.Checkbox, node.config[SemanticsProperties.Role])
        assertEquals(ToggleableState.Off, node.config[SemanticsProperties.ToggleableState])
    }
}
