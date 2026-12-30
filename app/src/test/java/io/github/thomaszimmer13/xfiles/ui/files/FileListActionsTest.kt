package io.github.thomaszimmer13.xfiles.ui.files

import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.media.Category
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.fileItemOf
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.favorites.FavoritesScreen
import io.github.thomaszimmer13.xfiles.ui.favorites.FavoritesViewModel
import io.github.thomaszimmer13.xfiles.ui.recents.RecentsScreen
import io.github.thomaszimmer13.xfiles.ui.recents.RecentsViewModel
import io.github.thomaszimmer13.xfiles.ui.search.SearchScreen
import io.github.thomaszimmer13.xfiles.ui.search.SearchViewModel
import io.github.thomaszimmer13.xfiles.ui.storage.CategoryScreen
import io.github.thomaszimmer13.xfiles.ui.storage.CategoryViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Lot A : les listes qui mêlent plusieurs dossiers (Récents, Recherche, Favoris, Catégories) ont les
 * actions de l'Explorer et la sélection multiple.
 *
 * Garde-fou : si un écran qui liste des fichiers du téléphone oublie une action essentielle, ce test échoue.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class FileListActionsTest {

    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = app.container.preferences
    private lateinit var dir: File
    private lateinit var other: File

    /** Actions que toute ligne de fichier ou de dossier du téléphone doit proposer, comme l'Explorer. */
    private val essentials get() = listOf(
        R.string.action_reveal, R.string.action_rename, R.string.action_copy, R.string.action_move,
        R.string.action_compress, R.string.action_select, R.string.action_details, R.string.action_move_to_trash,
    ).map(app::getString)

    /** En plus pour un fichier. */
    private val fileEssentials get() = essentials + listOf(R.string.action_open_with, R.string.action_share).map(app::getString)

    private val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)

    @Before fun setUp() {
        dir = tmp.newFolder("Documents")
        other = tmp.newFolder("Photos")
        File(dir, "a.txt").writeText("a")
        File(dir, "b.txt").writeText("bb")
        File(dir, "c.txt").writeText("ccc")
        File(dir, "Factures").mkdirs()
        File(other, "vacances.jpg").writeText("x")
    }

    /** Les préférences (DataStore) survivent d'un test à l'autre : on ne laisse ni historique ni favori. */
    @After fun cleanUp() = runBlocking {
        prefs.clearRecents()
        prefs.favoriteFolders.first().forEach { prefs.removeFavorite(it) }
    }

    private fun row(name: String): SemanticsNodeInteraction = compose.onNode(hasContentDescription("$name,", substring = true))

    private fun actions(name: String): List<String> =
        row(name).fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.map { it.label }

    private fun run(name: String, label: String) {
        row(name).fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }.action()
        compose.waitForIdle()
    }

    // Délai large : le premier test d'une JVM paie le démarrage de Compose et de Robolectric.
    private fun waitFor(name: String) =
        compose.waitLooping() { compose.onAllNodes(hasContentDescription("$name,", substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitGone(name: String) =
        compose.waitLooping() { compose.onAllNodes(hasContentDescription("$name,", substring = true)).fetchSemanticsNodes().isEmpty() }

    private fun waitText(text: String) =
        compose.waitLooping() { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun assertFileRow(name: String) {
        val list = actions(name)
        assertTrue("$name : manque ${fileEssentials - list.toSet()}", list.containsAll(fileEssentials))
        // Comme dans l'Explorer : la corbeille en dernier, pour ne pas la déclencher par erreur.
        assertEquals(app.getString(R.string.action_move_to_trash), list.last())
        row(name).onChildren().assertCountEquals(0)
    }

    private fun assertFolderRow(name: String) {
        val list = actions(name)
        assertTrue("$name : manque ${essentials - list.toSet()}", list.containsAll(essentials))
        assertEquals(app.getString(R.string.action_move_to_trash), list.last())
    }

    // --- Garde-fou : actions de chaque écran ---

    @Test fun recentsRowsHaveExplorerActions() {
        val a = File(dir, "a.txt").path
        runBlocking {
            prefs.recordOpened(a)
            prefs.recordFolder(File(dir, "Factures").path)
        }
        val viewModel = RecentsViewModel(app)
        compose.setContent { RecentsScreen(onOpen = {}, onReveal = {}, focusPath = null, viewModel = viewModel) }
        waitFor("a.txt")
        assertFileRow("a.txt")
        assertTrue(app.getString(R.string.action_remove_recent) in actions("a.txt"))
        waitFor("Factures")
        assertFolderRow("Factures")
    }

    @Test fun searchRowsHaveExplorerActions() {
        val viewModel = SearchViewModel(app)
        compose.setContent { SearchScreen(scope = tmp.root.path, onOpen = {}, onReveal = {}, onBack = {}, viewModel = viewModel) }
        compose.waitForIdle()
        viewModel.setQuery("a")
        // La pause de frappe suit l'horloge du téléphone simulé, qui n'avance presque pas toute seule.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        waitFor("a.txt")
        assertFileRow("a.txt")
        waitFor("vacances.jpg")
        assertFileRow("vacances.jpg")
        assertTrue(app.getString(R.string.ocr_action) in actions("vacances.jpg"))
        assertFolderRow("Factures")
    }

    @Test fun favoritesRowsHaveExplorerActions() {
        runBlocking {
            prefs.toggleFavorite(File(dir, "Factures").path)
            prefs.toggleFavorite(File(dir, "b.txt").path)
        }
        val viewModel = FavoritesViewModel(app)
        compose.setContent { FavoritesScreen(onOpen = {}, onReveal = {}, focusPath = null, viewModel = viewModel) }
        waitFor("b.txt")
        assertFileRow("b.txt")
        assertFolderRow("Factures")
        // Pas de « Ajouter aux favoris » en double : l'écran a déjà « Retirer des favoris ».
        val labels = actions("b.txt")
        assertEquals(1, labels.count { it == app.getString(R.string.action_remove_favorite) })
        assertFalse(app.getString(R.string.action_add_favorite) in labels)
    }

    @Test fun categoryRowsHaveExplorerActions() {
        val viewModel = CategoryViewModel(app)
        viewModel.source = { listOf(File(other, "vacances.jpg").path, File(dir, "c.txt").path) }
        compose.setContent { CategoryScreen(Category.IMAGES, onOpen = {}, onReveal = {}, onBack = {}, viewModel = viewModel) }
        waitFor("vacances.jpg")
        assertFileRow("vacances.jpg")
        assertFileRow("c.txt")
    }

    // --- Comportement ---

    @Test fun recentsDeletionRemovesFromHistoryAndFocusesNeighbour() {
        val (a, b) = listOf("a.txt", "b.txt").map { File(dir, it).path }
        runBlocking {
            prefs.recordOpened(b, now = 1_000)
            prefs.recordOpened(a, now = 2_000)
        }
        val viewModel = RecentsViewModel(app)
        compose.setContent { RecentsScreen(onOpen = {}, onReveal = {}, focusPath = null, viewModel = viewModel) }
        waitFor("b.txt")
        viewModel.actions.deleteForever(fileItemOf(File(a)))
        waitGone("a.txt")
        assertFalse(File(a).exists())
        assertTrue(runBlocking { prefs.recentFiles.first() }.none { it.path == a })
        waitText(app.getString(R.string.deleted_forever, "a.txt"))
        // Focus sur le voisin, et sur lui seul.
        compose.waitLooping() { compose.onAllNodes(focused.and(hasContentDescription("b.txt,", substring = true))).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(focused).assertCountEquals(1)
    }

    @Test fun categorySelectionDeletesSeveralFiles() {
        val files = listOf("a.txt", "b.txt", "c.txt").map { File(dir, it) }
        val viewModel = CategoryViewModel(app)
        viewModel.source = { files.map { it.path } }
        compose.setContent { CategoryScreen(Category.DOCUMENTS, onOpen = {}, onReveal = {}, onBack = {}, viewModel = viewModel) }
        waitFor("a.txt")

        // « Sélectionner » sur une ligne : mode sélection, cette ligne cochée, les autres deviennent des cases.
        run("a.txt", app.getString(R.string.action_select))
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertCountEquals(3)
        assertTrue(row("a.txt").fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == androidx.compose.ui.state.ToggleableState.On)
        // En mode sélection, une case n'a pas d'actions personnalisées.
        assertTrue(actions("b.txt").isEmpty())
        row("b.txt").fetchSemanticsNode().config[SemanticsActions.OnClick].action?.invoke()
        compose.waitForIdle()
        assertEquals(setOf(files[0].path, files[1].path), viewModel.actions.state.value.selected)

        viewModel.actions.deleteSelectionForever()
        waitGone("a.txt")
        waitGone("b.txt")
        assertFalse(files[0].exists())
        assertFalse(files[1].exists())
        assertTrue(files[2].exists())
        waitText(app.resources.getQuantityString(R.plurals.deleted_forever_many, 2, 2))
        assertFalse(viewModel.actions.state.value.selecting)
        compose.waitLooping() { compose.onAllNodes(focused.and(hasContentDescription("c.txt,", substring = true))).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun favoritesSelectionRemovesFavorites() {
        val (f, b) = listOf(File(dir, "Factures").path, File(dir, "b.txt").path)
        runBlocking {
            prefs.toggleFavorite(f)
            prefs.toggleFavorite(b)
        }
        val viewModel = FavoritesViewModel(app)
        compose.setContent { FavoritesScreen(onOpen = {}, onReveal = {}, focusPath = null, viewModel = viewModel) }
        waitFor("b.txt")
        viewModel.actions.startSelection()
        viewModel.actions.toggleSelectAll()
        viewModel.removeSelection()
        waitText(app.resources.getQuantityString(R.plurals.favorites_removed_many, 2, 2))
        val left = runBlocking { prefs.favoriteFolders.first() }
        assertTrue(left.toString(), f !in left && b !in left)
        // Les fichiers eux-mêmes restent.
        assertTrue(File(f).isDirectory && File(b).isFile)
    }

    @Test fun renamedSearchResultStaysInPlace() {
        val viewModel = SearchViewModel(app)
        compose.setContent { SearchScreen(scope = dir.path, onOpen = {}, onReveal = {}, onBack = {}, viewModel = viewModel) }
        compose.waitForIdle()
        viewModel.setQuery("txt")
        waitFor("c.txt")
        val before = viewModel.state.value.results!!.map { it.item.name }
        val b = viewModel.state.value.results!!.single { it.item.name == "b.txt" }.item
        viewModel.actions.rename(b, "z.txt")
        waitFor("z.txt")
        assertEquals(before.map { if (it == "b.txt") "z.txt" else it }, viewModel.state.value.results!!.map { it.item.name })
        assertTrue(File(dir, "z.txt").isFile)
        compose.waitLooping() { compose.onAllNodes(focused.and(hasContentDescription("z.txt,", substring = true))).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun renameFollowsFavoriteAndHistory() {
        val a = File(dir, "a.txt").path
        runBlocking {
            prefs.toggleFavorite(a)
            prefs.recordOpened(a)
        }
        val viewModel = RecentsViewModel(app)
        compose.setContent { RecentsScreen(onOpen = {}, onReveal = {}, focusPath = null, viewModel = viewModel) }
        waitFor("a.txt")
        viewModel.actions.rename(fileItemOf(File(a)), "nouveau.txt")
        try {
            waitFor("nouveau.txt")
        } catch (e: Throwable) {
            throw AssertionError(
                "fichiers=${dir.list()?.toList()} recents=${runBlocking { prefs.recentFiles.first() }.map { it.path }} " +
                    "etat=${viewModel.state.value.opened.map { it.item.path }} annonce=${viewModel.announcer.message.value}",
                e,
            )
        }
        val renamed = File(dir, "nouveau.txt").path
        assertTrue(renamed in runBlocking { prefs.favoriteFolders.first() })
        assertTrue(runBlocking { prefs.recentFiles.first() }.any { it.path == renamed })
    }

    @Test fun batchRenameRefusesMixedFolders() {
        val items = listOf(fileItemOf(File(dir, "a.txt")), fileItemOf(File(other, "vacances.jpg")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val announcer = Announcer(scope)
        val host = object : FileListHost {
            override fun displayed(): List<FileItem> = items
            override suspend fun refresh() {}
        }
        val actions = FileActions(app as Application, scope, announcer, host)
        actions.startSelection()
        actions.toggleSelectAll()
        assertNull(actions.prepareBatchRename())
        assertEquals(app.getString(R.string.batch_rename_same_folder), announcer.message.value?.trimEnd('​'))
        // Même dossier : accepté.
        actions.toggleSelection(items[1])
        assertTrue(actions.prepareBatchRename() != null)
    }
}
