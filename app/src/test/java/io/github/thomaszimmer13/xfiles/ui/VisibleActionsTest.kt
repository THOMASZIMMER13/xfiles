package io.github.thomaszimmer13.xfiles.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.TransferProgress
import io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.ROW_MENU_TAG
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.explorer.FolderScreen
import io.github.thomaszimmer13.xfiles.ui.explorer.FolderViewModel
import io.github.thomaszimmer13.xfiles.ui.remote.EditedCopiesDialog
import io.github.thomaszimmer13.xfiles.ui.remote.EditedCopiesViewModel
import io.github.thomaszimmer13.xfiles.ui.remote.RemoteFolderViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** Actions visibles sans TalkBack, et question posée quand un fichier distant a été modifié ailleurs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisibleActionsTest {

    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()

    @After fun tearDown() {
        app.container.remote.connector = null
    }

    /** Le bouton « ⋮ » montre les mêmes actions que TalkBack, sans ajouter d'arrêt au balayage. */
    @Test fun rowMenuShowsTheTalkBackActions() {
        var done = ""
        compose.setContent {
            ItemRow(
                icon = R.drawable.ic_file, title = "a.txt", detail = "1 Ko", spoken = "a.txt, document texte", clickLabel = "ouvrir",
                onClick = { done = "ouvert" }, actions = listOf(RowAction("Renommer") { done = "renommé" }, RowAction("Supprimer") { done = "supprimé" }),
            )
        }
        val row = compose.onNode(hasContentDescription("a.txt, document texte"))
        assertEquals(listOf("Renommer", "Supprimer"), row.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label })
        assertEquals("bouton visible pour TalkBack", 0, compose.onAllNodes(hasTestTag(ROW_MENU_TAG)).fetchSemanticsNodes().size)
        row.performTouchInput { click(centerRight.copy(x = right - 40 * density)) }
        compose.waitForIdle()
        compose.onNode(hasText("Renommer")).performClick()
        compose.waitForIdle()
        assertEquals("renommé", done)
    }

    @Test fun folderRowsHaveTheMenu() {
        tmp.newFile("a.txt").writeText("x")
        val vm = FolderViewModel(app)
        compose.setContent { FolderScreen(path = tmp.root.path, focusPath = null, onOpen = {}, onBack = {}, onJump = {}, rootLabel = "Emplacements", viewModel = vm) }
        val matcher = hasContentDescription("a.txt,", substring = true)
        compose.waitLooping { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        val row = compose.onNode(matcher)
        val labels = row.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        row.performTouchInput { click(centerRight.copy(x = right - 40 * density)) }
        compose.waitLooping { compose.onAllNodes(hasText(labels.first())).fetchSemanticsNodes().isNotEmpty() }
        labels.forEach { label -> assertTrue(label, compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()) }
    }

    private class Server(val files: MutableMap<String, String>) : RemoteClient {
        override val isAlive = true
        override fun list(path: String) = files.keys.filter { RemoteClient.parent(it) == path }.sorted()
            .map { RemoteEntry(RemoteClient.nameOf(it), it, false, files.getValue(it).toByteArray().size.toLong(), 1_700_000_000_000) }
        override fun download(path: String, out: OutputStream, progress: TransferProgress?) = out.write(files.getValue(path).toByteArray())
        override fun upload(input: InputStream, size: Long, path: String, progress: TransferProgress?) { files[path] = input.readBytes().decodeToString() }
        override fun mkdir(path: String) = Unit
        override fun rename(from: String, to: String) { files[to] = files.remove(from)!! }
        override fun delete(path: String, isDirectory: Boolean) { files.remove(path) }
        override fun close() = Unit
    }

    /** « Ouvrir avec », modification ailleurs, retour : XFiles propose d'enregistrer, et le fait. */
    @Test fun editedRemoteFileIsOfferedAndSaved() {
        val files = ConcurrentHashMap(mapOf("/Docs/a.txt" to "avant"))
        app.container.remote.connector = { Server(files) }
        val vm = RemoteFolderViewModel(app)
        vm.load(ShizukuAccess.SERVER_ID, "/Docs")
        val edits = EditedCopiesViewModel(app)
        compose.setContent { EditedCopiesDialog(edits) }
        compose.waitLooping { vm.state.value.entries.isNotEmpty() }
        vm.openWith(vm.state.value.entries.single())
        compose.waitLooping { vm.state.value.openingWith != null }
        val local = vm.state.value.openingWith!!
        edits.check()
        repeat(20) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertEquals("rien n'a changé", null, edits.current.value)
        local.writeText("après, en plus long")
        edits.check()
        val save = hasText(app.getString(R.string.action_save))
        compose.waitLooping { compose.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        // Rouvert avant de répondre : la version modifiée, pas un nouveau téléchargement.
        vm.consumeOpeningWith()
        vm.openWith(vm.state.value.entries.single())
        compose.waitLooping { vm.state.value.openingWith != null }
        assertEquals("après, en plus long", local.readText())
        compose.onNode(save).performClick()
        compose.waitLooping { files["/Docs/a.txt"] == "après, en plus long" && !app.container.transfers.isBusy }
        assertEquals(setOf("/Docs/a.txt"), files.keys.toSet())
        assertTrue(app.container.edited.changed().isEmpty())
    }
}
