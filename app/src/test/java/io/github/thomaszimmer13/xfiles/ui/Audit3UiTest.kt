package io.github.thomaszimmer13.xfiles.ui

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.remote.TransferProgress
import io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess
import io.github.thomaszimmer13.xfiles.data.transfer.ClipItem
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.ui.document.EditorScreen
import io.github.thomaszimmer13.xfiles.ui.explorer.FolderViewModel
import io.github.thomaszimmer13.xfiles.ui.remote.RemoteFolderViewModel
import io.github.thomaszimmer13.xfiles.ui.remote.ServerEditScreen
import io.github.thomaszimmer13.xfiles.ui.remote.ServerEditViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** Audit du 27 décembre 2026 : défauts des écrans. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Audit3UiTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()

    @After fun tearDown() {
        app.container.remote.connector = null
        app.container.clipboard.clear()
    }

    private fun editText(v: View = compose.activity.window.decorView): EditText? = when (v) {
        is EditText -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { editText(v.getChildAt(it)) }
        else -> null
    }

    /** Changer d'onglet (ou verrouiller l'app) puis revenir : le texte tapé est toujours là. */
    @Test fun editorKeepsUnsavedTextWhenLeavingTheScreen() {
        val file = tmp.newFile("note.txt").apply { writeText("début") }
        var shown by mutableStateOf(true)
        compose.setContent { if (shown) EditorScreen(path = file.path, onBack = {}) }
        compose.waitLooping { editText() != null }
        compose.runOnUiThread { editText()!!.append(" et suite") }
        compose.runOnUiThread { shown = false }
        compose.waitLooping { editText() == null }
        compose.runOnUiThread { shown = true }
        compose.waitLooping { editText() != null }
        assertEquals("début et suite", editText()!!.text.toString())
    }

    /** Ajouter un deuxième serveur sans relancer l'app : l'écran ne doit pas se refermer tout seul. */
    @Test fun secondServerCanBeAdded() {
        var shown by mutableStateOf(true)
        var backs = 0
        compose.setContent { if (shown) ServerEditScreen(serverId = null, onBack = { backs++; shown = false }) }
        compose.waitForIdle()
        val vm = androidx.lifecycle.ViewModelProvider(compose.activity)["server-edit:new", ServerEditViewModel::class.java]
        vm.update(RemoteServer("audit-1", Protocol.SFTP, "NAS", "192.168.1.2"))
        vm.save()
        compose.waitLooping { backs == 1 }
        compose.runOnUiThread { shown = true }
        repeat(20) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        assertEquals("l'écran s'est refermé tout seul", 1, backs)
        val fresh = androidx.lifecycle.ViewModelProvider(compose.activity)["server-edit:new", ServerEditViewModel::class.java]
        assertTrue("ancien serveur encore affiché", fresh.state.value.server.id != "audit-1")
    }

    /** Renommer un fichier favori depuis l'Explorer : il reste favori, et sa position de lecture suit. */
    @Test fun renamedFileStaysFavoriteAndKeepsItsPosition() {
        val dir = tmp.newFolder("Livres")
        val book = File(dir, "a.mp3").apply { writeText("x") }
        val prefs = app.container.preferences
        runBlocking {
            prefs.toggleFavorite(book.path)
            prefs.setResumePosition(book.path, 60_000)
            prefs.setDocPosition(book.path, 7)
        }
        val vm = FolderViewModel(app)
        vm.load(dir.path)
        compose.waitLooping { vm.state.value.items.isNotEmpty() }
        vm.rename(vm.state.value.items.single(), "b.mp3")
        compose.waitLooping { vm.state.value.items.singleOrNull()?.name == "b.mp3" }
        val renamed = File(dir, "b.mp3").path
        runBlocking {
            assertTrue("favori perdu", renamed in prefs.favoriteFolders.first())
            assertEquals(60_000L, prefs.resumePositions.first()[renamed])
            assertEquals(7, prefs.docPositions.first()[renamed])
        }
    }

    /** Serveur en mémoire dont la connexion tombe une fois, au deuxième envoi. */
    private class FlakyClient(val files: MutableMap<String, ByteArray>, val drops: IntArray) : RemoteClient {
        override val isAlive = true
        override fun list(path: String) = files.keys.filter { RemoteClient.parent(it) == path }.sorted()
            .map { RemoteEntry(RemoteClient.nameOf(it), it, false, files.getValue(it).size.toLong(), 0) }
        override fun download(path: String, out: OutputStream, progress: TransferProgress?) = out.write(files.getValue(path))
        override fun upload(input: InputStream, size: Long, path: String, progress: TransferProgress?) {
            if (path.endsWith("b.txt") && drops[0]-- > 0) throw RemoteException(RemoteException.Reason.UNREACHABLE)
            files[path] = input.readBytes()
        }
        override fun mkdir(path: String) {}
        override fun rename(from: String, to: String) {}
        override fun delete(path: String, isDirectory: Boolean) { files.remove(path) }
        override fun close() {}
    }

    /** Coupure réseau au milieu d'un déplacement vers un serveur : ni doublon, ni échec, ni perte. */
    @Test fun uploadSurvivesOneNetworkDrop() {
        val remote = ConcurrentHashMap<String, ByteArray>()
        val drops = intArrayOf(1)
        app.container.remote.connector = { FlakyClient(remote, drops) }
        val dir = tmp.newFolder("envoi")
        val local = listOf("a.txt", "b.txt", "c.txt").map { File(dir, it).apply { writeText("contenu $it") } }
        app.container.clipboard.set(local.map { ClipItem(it.path, it.name, false) }, TransferMode.MOVE)
        val vm = RemoteFolderViewModel(app)
        vm.load(ShizukuAccess.SERVER_ID, "/Docs")
        compose.waitLooping { !vm.state.value.loading }
        vm.uploadClipboard()
        compose.waitLooping { !app.container.transfers.isBusy && app.container.transfers.progress.value == null }
        assertEquals(setOf("/Docs/a.txt", "/Docs/b.txt", "/Docs/c.txt"), remote.keys.toSet())
        assertTrue(local.none { it.exists() })
    }
}
