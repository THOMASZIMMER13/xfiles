package io.github.thomaszimmer13.xfiles.ui.remote

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository
import io.github.thomaszimmer13.xfiles.data.prefs.RemoteFavorite
import io.github.thomaszimmer13.xfiles.data.remote.MemoryRemote
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.domain.SortKey
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import io.github.thomaszimmer13.xfiles.ui.browser.BrowserStack
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.explorer.FolderViewModel
import io.github.thomaszimmer13.xfiles.ui.favorites.FavoritesScreen
import io.github.thomaszimmer13.xfiles.ui.favorites.FavoritesViewModel
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Dossiers de serveur : trier, chercher, mettre en favori, copier et déplacer entre serveurs et vers le téléphone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteFeaturesTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = app.container.preferences
    private val nas = MemoryRemote()
    private val web = MemoryRemote()

    @Before fun servers() {
        runBlocking {
            app.container.servers.save(RemoteServer("nas", Protocol.SMB, "NAS", "nas", basePath = "Public"))
            app.container.servers.save(RemoteServer("web", Protocol.WEBDAV, "Web", "web"))
        }
        app.container.remote.connector = { if (it.id == "nas") nas.client() else web.client() }
    }

    private fun open(server: String, path: String, search: Boolean = false) = RemoteFolderViewModel(app).also { vm ->
        vm.load(server, path, search)
        compose.waitLooping { vm.state.value.server != null && !vm.state.value.loading }
    }

    private fun idle() = compose.waitLooping { !app.container.transfers.isBusy }
    private fun RemoteFolderViewModel.names() = state.value.entries.map { it.name }

    @Test fun sortIsKeptForThisFolderOnly() {
        nas.file("/D/petit.txt", "1", 3_000).file("/D/a gros.txt", "123456", 1_000).file("/E/x.txt", "1").file("/E/a.txt", "22")
        val vm = open("nas", "/D")
        assertEquals(listOf("a gros.txt", "petit.txt"), vm.names())
        vm.applySort(SortOptions(SortKey.DATE, descending = true), onlyHere = true)
        compose.waitLooping { vm.names().first() == "petit.txt" }
        // Rouvert : le même ordre d'emblée. Les autres dossiers gardent le tri général.
        assertEquals("petit.txt", open("nas", "/D").names().first())
        assertEquals("a.txt", open("nas", "/E").names().first())
        // Tri général : ce dossier perd le sien.
        vm.applySort(SortOptions(SortKey.NAME), onlyHere = false)
        compose.waitLooping { vm.names().first() == "a gros.txt" }
        assertFalse(vm.state.value.folderSort.own)
    }

    @Test fun searchFindsInSubfoldersAndSurvivesForbiddenOnes() {
        nas.file("/Musique/Été 2024/chanson.mp3", "a").file("/Musique/privé/été.txt", "b").file("/Musique/autre.txt", "c").file("/Ailleurs/été.txt", "d")
        nas.before = { if (it == "list /Musique/privé") throw RemoteException(RemoteException.Reason.DENIED, "non") }
        val vm = open("nas", "/Musique", search = true)
        assertEquals("rien n'est demandé avant de chercher", 0, nas.calls.size)
        vm.setQuery("ETE")
        vm.startSearch()
        compose.waitLooping { vm.state.value.search!!.finished }
        assertEquals(listOf("/Musique/Été 2024"), vm.state.value.entries.map { it.path })
        assertEquals(1, vm.state.value.search!!.unreadable)
        vm.setQuery("*.mp3")
        vm.startSearch()
        compose.waitLooping { vm.state.value.search!!.finished }
        assertEquals(listOf("/Musique/Été 2024/chanson.mp3"), vm.state.value.entries.map { it.path })
        // Renommer un résultat le garde dans la liste, sans relancer la recherche.
        val before = nas.calls.count { it.startsWith("list") }
        vm.rename(vm.state.value.entries.single(), "refrain.mp3")
        compose.waitLooping { vm.names() == listOf("refrain.mp3") }
        assertEquals(before, nas.calls.count { it.startsWith("list") })
        vm.delete(vm.state.value.entries.single())
        compose.waitLooping { vm.names().isEmpty() }
        assertNull(nas.text("/Musique/Été 2024/refrain.mp3"))
    }

    @Test fun moveFromOneServerToAnother() {
        nas.file("/D/a.txt", "un").file("/D/b.txt", "deux")
        web.file("/Reçu/a.txt", "déjà là")
        val from = open("nas", "/D")
        from.putInClipboard(from.state.value.entries, TransferMode.MOVE)
        val to = open("web", "/Reçu")
        to.paste()
        idle()
        // Rien n'est remplacé, les originaux sont partis.
        assertEquals(listOf("/Reçu/a 2.txt", "/Reçu/a.txt", "/Reçu/b.txt"), web.files())
        assertEquals("déjà là", web.text("/Reçu/a.txt"))
        assertEquals(emptyList<String>(), nas.files())
        assertNull(app.container.clipboard.content.value)
        compose.waitLooping { to.names().size == 3 }
    }

    /** Panne au deuxième élément : le premier est passé, le reste est encore dans le presse-papiers et sur l'original. */
    @Test fun whatDidNotPassStaysInTheClipboard() {
        nas.file("/D/a.txt", "un").file("/D/b.txt", "deux").file("/D/c.txt", "trois")
        web.dir("/R")
        web.before = { if (it == "upload /R/b.txt") throw RemoteException(RemoteException.Reason.DENIED, "plein") }
        val from = open("nas", "/D")
        from.putInClipboard(from.state.value.entries, TransferMode.MOVE)
        open("web", "/R").paste()
        idle()
        assertEquals(listOf("/R/a.txt"), web.files())
        assertEquals(listOf("/D/b.txt", "/D/c.txt"), nas.files())
        assertEquals(listOf("b.txt", "c.txt"), app.container.clipboard.content.value!!.items.map { it.name })
        assertEquals("nas", app.container.clipboard.content.value!!.serverId)
    }

    @Test fun moveInsideOneServerIsARenameAndFavoritesFollow() {
        nas.file("/D/Photos/1.jpg", "un").dir("/E")
        runBlocking { prefs.toggleRemoteFavorite(RemoteFavorite("nas", "/D/Photos")) }
        val from = open("nas", "/D")
        from.putInClipboard(from.state.value.entries, TransferMode.MOVE)
        open("nas", "/E").paste()
        idle()
        assertEquals(listOf("/E/Photos/1.jpg"), nas.files())
        assertFalse(nas.calls.any { it.startsWith("download") })
        assertEquals(listOf(RemoteFavorite("nas", "/E/Photos")), runBlocking { prefs.remoteFavorites.first() })
    }

    @Test fun pasteFromAServerIntoAPhoneFolder() {
        nas.file("/D/Photos/1.jpg", "un")
        val from = open("nas", "/D")
        from.putInClipboard(from.state.value.entries, TransferMode.COPY)
        val vm = FolderViewModel(app)
        val dir = tmp.newFolder("ici")
        vm.load(dir.path)
        compose.waitLooping { !vm.state.value.loading }
        vm.paste()
        idle()
        assertEquals("un", File(dir, "Photos/1.jpg").readText())
        // Focus sur ce qui vient d'arriver.
        compose.waitLooping { vm.state.value.items.any { it.name == "Photos" } }
    }

    private fun actionsOf(text: String) = compose.onNode(hasContentDescription(text, substring = true) and hasClickAction())
        .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    /** Tout le parcours à l'écran : chercher, afficher dans le dossier (focus sur l'élément), mettre en favori, rouvrir. */
    @Test fun searchRevealAndFavoriteOnScreen() {
        nas.file("/Docs/Factures/edf.pdf", "x").file("/Docs/a.txt", "y")
        compose.setContent {
            BrowserStack(resetSignal = 0, rootLabel = "Racine", openRequest = null) { open, _, _ ->
                androidx.compose.runtime.LaunchedEffect(Unit) { open(Routes.remoteSearch("nas", "/")) }
            }
        }
        val field = hasSetTextAction()
        compose.waitLooping { compose.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(field).performTextInput("edf")
        compose.onNode(hasText(app.getString(R.string.action_search)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        val row = hasContentDescription("edf.pdf", substring = true) and hasClickAction()
        compose.waitLooping { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        val spoken = compose.onNode(row).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertTrue(spoken, spoken.endsWith("dans Docs, Factures"))
        actionsOf("edf.pdf").first { it.label == app.getString(R.string.action_reveal) }.action()
        compose.waitLooping {
            compose.onAllNodes(row).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.Focused) == true
        }
        // Dans son dossier : plus de « dans… », et pas de champ de recherche.
        assertEquals(0, compose.onAllNodes(field).fetchSemanticsNodes().size)
        assertFalse(actionsOf("edf.pdf").any { it.label == app.getString(R.string.action_reveal) })
    }

    @Test fun favoriteFolderIsListedAndOpens() {
        nas.file("/Docs/Factures/edf.pdf", "x")
        val vm = open("nas", "/Docs")
        vm.toggleFavorite("/Docs/Factures")
        compose.waitLooping { runBlocking { prefs.remoteFavorites.first() }.isNotEmpty() }
        val favorites = FavoritesViewModel(app)
        var opened: String? = null
        compose.setContent { FavoritesScreen(onOpen = { opened = it }, onReveal = {}, focusPath = null, viewModel = favorites) }
        val row = hasContentDescription("Factures, dossier, sur NAS", substring = true)
        compose.waitLooping { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(Routes.remote("nas", "/Docs/Factures"), opened)
        actionsOf("Factures").single { it.label == app.getString(R.string.action_remove_favorite) }.action()
        compose.waitLooping { compose.onAllNodes(row).fetchSemanticsNodes().isEmpty() }
    }

    /** Un coffre ne laisse aucun nom dans les réglages. */
    @Test fun aVaultFolderIsNeverRemembered() {
        val state = RemoteFolderUiState(server = RemoteServer("coffre1", Protocol.VAULT, "Coffre", "x"), path = "/secret")
        assertFalse(state.canRemember)
        assertTrue(state.copy(server = RemoteServer("nas", Protocol.SMB, "NAS", "x")).canRemember)
    }

    @Test fun forgettingAServerErasesItsTraces() = runBlocking {
        prefs.toggleRemoteFavorite(RemoteFavorite("nas", "/D"))
        prefs.toggleRemoteFavorite(RemoteFavorite("web", "/W"))
        prefs.setSortFor(PreferencesRepository.remoteFolder("nas", "/D"), SortOptions(SortKey.SIZE, true), onlyHere = true)
        prefs.forgetServer("nas")
        assertEquals(listOf(RemoteFavorite("web", "/W")), prefs.remoteFavorites.first())
        assertFalse(prefs.sortFor(PreferencesRepository.remoteFolder("nas", "/D")).first().own)
    }
}
