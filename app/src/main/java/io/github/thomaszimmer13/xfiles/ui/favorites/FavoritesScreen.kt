package io.github.thomaszimmer13.xfiles.ui.favorites

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import io.github.thomaszimmer13.xfiles.a11y.FileTypeDescriber
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.prefs.RemoteFavorite
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.FileDescriptions
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.fileItemOf
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.SectionHeader
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.itemIcon
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import io.github.thomaszimmer13.xfiles.ui.components.IncomingBanner
import io.github.thomaszimmer13.xfiles.ui.components.rememberFileLauncher
import io.github.thomaszimmer13.xfiles.ui.components.SelectionExtra
import io.github.thomaszimmer13.xfiles.ui.files.FileActions
import io.github.thomaszimmer13.xfiles.ui.files.FileActionsDialogs
import io.github.thomaszimmer13.xfiles.ui.files.FileActionsState
import io.github.thomaszimmer13.xfiles.ui.files.FileFocusEffect
import io.github.thomaszimmer13.xfiles.ui.files.FileListHost
import io.github.thomaszimmer13.xfiles.ui.files.FileRowContext
import io.github.thomaszimmer13.xfiles.ui.files.FileSelectionBar
import io.github.thomaszimmer13.xfiles.ui.files.SelectionTopBar
import io.github.thomaszimmer13.xfiles.ui.files.rememberFileRowContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Un favori : [item] est nul si l'élément n'existe plus (déplacé ou supprimé hors de XFiles). */
data class Favorite(val path: String, val name: String, val item: FileItem?, val parents: List<String>)

data class FavoritesUiState(
    val folders: List<Favorite> = emptyList(),
    val files: List<Favorite> = emptyList(),
    val loaded: Boolean = false,
    /** Favori qui vient d'être monté ou descendu : le focus TalkBack reste dessus. */
    val movedPath: String? = null,
    /** Dossiers favoris sur les serveurs et comptes en ligne. */
    val remote: List<RemoteFavoriteRow> = emptyList(),
)

/** [name] : nom du dossier, ou du serveur pour sa racine ; [server] : sur quel serveur, null pour une racine. */
data class RemoteFavoriteRow(val favorite: RemoteFavorite, val name: String, val server: String?) {
    val route: String get() = Routes.remote(favorite.serverId, favorite.path)
}

class FavoritesViewModel(application: Application) : AndroidViewModel(application), FileListHost {
    private val container = (application as XFilesApplication).container
    private val preferences = container.preferences
    private val volumes = container.volumeRepository

    private val _state = MutableStateFlow(FavoritesUiState())
    val state: StateFlow<FavoritesUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)

    /**
     * Une seule relecture à la fois : sans cela, une relecture lancée avant la mise à jour des préférences
     * (renommage) pouvait finir après celle qui suit, et l'élément renommé disparaissait de la liste.
     */
    private val refreshLock = kotlinx.coroutines.sync.Mutex()

    /** Actions de l'Explorer sur les favoris (corbeille, sélection, renommer…). */
    val actions = FileActions(application, viewModelScope, announcer, this)

    override fun displayed(): List<FileItem> = _state.value.let { s -> (s.folders + s.files).mapNotNull { it.item } }

    /** Un favori mis à la corbeille n'a plus de raison de rester dans les favoris. */
    override suspend fun onRemoved(paths: Set<String>) = paths.forEach { preferences.removeFavorite(it) }
    private var paths: List<String> = emptyList()

    init {
        viewModelScope.launch {
            preferences.favoriteFolders.collect {
                paths = it
                refresh()
            }
        }
    }

    init {
        viewModelScope.launch {
            if (container.servers.servers.value.isEmpty()) container.servers.load()
            combine(preferences.remoteFavorites, container.servers.servers) { favorites, servers ->
                favorites.mapNotNull { f ->
                    val server = servers.firstOrNull { it.id == f.serverId } ?: container.servers.get(f.serverId) ?: return@mapNotNull null
                    if (f.path == "/") RemoteFavoriteRow(f, server.name, null) else RemoteFavoriteRow(f, RemoteClient.nameOf(f.path), server.name)
                }
            }.collect { rows -> _state.update { it.copy(remote = rows) } }
        }
    }

    /** Retire un dossier de serveur des favoris ; le focus passe au voisin. */
    fun remove(row: RemoteFavoriteRow) {
        viewModelScope.launch {
            val before = _state.value.let { s -> (s.folders + s.files).map { it.path } + s.remote.map { it.route } }
            preferences.removeRemoteFavorite(row.favorite)
            _state.first { row !in it.remote }
            actions.focusAfter(before, setOf(row.route))
            announcer.announce(getApplication<Application>().getString(R.string.favorite_removed, row.name))
        }
    }

    fun reload() {
        viewModelScope.launch { refresh() }
    }

    override suspend fun refresh() = refreshLock.withLock { refreshNow() }

    private suspend fun refreshNow() {
        val all = withContext(Dispatchers.IO) {
            val roots = volumes.volumeRoots()
            paths.map { path ->
                val file = File(path)
                val crumbs = Breadcrumbs.of(path, roots)
                Favorite(
                    path = path,
                    name = crumbs.lastOrNull()?.name ?: file.name,
                    item = if (file.exists()) fileItemOf(file) else null,
                    parents = crumbs.dropLast(1).map { it.name },
                )
            }
        }
        // Un favori introuvable reste avec les dossiers (les favoris de dossiers sont les plus anciens).
        _state.update {
            it.copy(
                folders = all.filter { f -> f.item?.isDirectory != false },
                files = all.filter { f -> f.item?.isDirectory == false },
                loaded = true,
            )
        }
    }

    /** Monte ou descend [favorite] d'une place dans sa section, et annonce sa nouvelle position. */
    fun move(favorite: Favorite, up: Boolean) {
        viewModelScope.launch {
            val isFolder = favorite.item?.isDirectory != false
            val position = preferences.moveFavorite(favorite.path, up) { path ->
                val f = File(path)
                f.isDirectory || !f.exists()
            } ?: return@launch
            val count = if (isFolder) _state.value.folders.size else _state.value.files.size
            _state.update { it.copy(movedPath = favorite.path) }
            announcer.announce(
                getApplication<Application>().getString(
                    if (up) R.string.favorite_moved_up else R.string.favorite_moved_down,
                    favorite.name, position + 1, count,
                ),
            )
        }
    }

    fun consumeMoved() {
        _state.update { it.copy(movedPath = null) }
    }

    /** Retire des favoris ; le focus passe au voisin. */
    fun remove(favorite: Favorite) {
        viewModelScope.launch {
            val before = _state.value.let { s -> (s.folders + s.files).map { it.path } + s.remote.map { it.route } }
            preferences.removeFavorite(favorite.path)
            paths = paths - favorite.path
            refresh()
            actions.focusAfter(before, setOf(favorite.path))
            announcer.announce(getApplication<Application>().getString(R.string.favorite_removed, favorite.name))
        }
    }

    /** Sélection : retire des favoris tous les éléments cochés. */
    fun removeSelection() {
        actions.runOnSelection { items ->
            items.forEach { preferences.removeFavorite(it.path) }
            paths = paths - items.map { it.path }.toSet()
            val res = getApplication<Application>().resources
            announcer.announce(res.getQuantityString(R.plurals.favorites_removed_many, items.size, items.size))
        }
    }
}

/**
 * Onglet Favoris : sections « Dossiers » et « Fichiers ».
 * Appui double : ouvrir ; actions : celles de l'Explorer (afficher dans le dossier, ouvrir avec, partager,
 * renommer, copier, déplacer…), plus Monter, Descendre et Retirer des favoris, puis Sélectionner, Détails
 * et Mettre à la corbeille. En mode sélection, les lignes deviennent des cases à cocher.
 */
@Composable
fun FavoritesScreen(
    onOpen: (String) -> Unit,
    onReveal: (String) -> Unit,
    focusPath: String?,
    viewModel: FavoritesViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.reload() }
    val launcher = rememberFileLauncher(onRoute = onOpen, onProblem = { viewModel.announcer.announce(it) })
    val actions = viewModel.actions
    val actionsState by actions.state.collectAsStateWithLifecycle()
    val row = rememberFileRowContext(actions, launcher, onOpen, onReveal)
    BackHandler(enabled = actionsState.selecting) { actions.endSelection(moveFocusToTitle = false) }
    val titleFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var actionFocus by remember { mutableStateOf<String?>(null) }
    val rowFocus = remember { FocusRequester() }
    val focusTarget = focusPath?.let { target ->
        val remote = Routes.parse(target) as? Routes.Route.Remote
        if (remote != null) state.remote.firstOrNull { it.favorite.serverId == remote.serverId && it.favorite.path == remote.path }?.route
        else (state.folders + state.files).firstOrNull { target == it.path || target.startsWith(it.path + "/") }?.path
    }
    FocusOnceEffect(ready = state.loaded && focusTarget != null) {
        withFrameNanos { }
        rowFocus.requestFocus()
    }
    // Après « Monter » ou « Descendre » : le focus suit le favori à sa nouvelle place.
    val moved = state.movedPath
    LaunchedEffect(moved, state.folders, state.files) {
        if (moved == null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { rowFocus.requestFocus() }
        viewModel.consumeMoved()
    }
    // Position d'un chemin dans la liste, en-têtes de section compris.
    fun indexOf(path: String): Int {
        var index = 0
        if (state.folders.isNotEmpty()) {
            index++
            state.folders.indexOfFirst { it.path == path }.let { if (it >= 0) return index + it }
            index += state.folders.size
        }
        if (state.files.isNotEmpty()) {
            index++
            state.files.indexOfFirst { it.path == path }.let { if (it >= 0) return index + it }
            index += state.files.size
        }
        state.remote.indexOfFirst { it.route == path }.let { if (it >= 0) return index + 1 + it }
        return -1
    }
    FileFocusEffect(actions, listState, titleFocus, rowFocus, ::indexOf, onItem = { actionFocus = it }, listKey = state)
    val focusedPath = moved ?: actionFocus ?: focusTarget
    val total = (state.folders + state.files).count { it.item != null }
    val removeLabel = stringResource(R.string.action_remove_favorite)

    Column(Modifier.fillMaxSize()) {
        if (actionsState.selecting) {
            SelectionTopBar(actions, total, titleFocus)
        } else {
            XFilesTopBar(
                title = stringResource(R.string.tab_favorites),
                titleFocus = titleFocus,
                actions = {
                    if (total > 0) {
                        IconButton(onClick = { actions.startSelection() }) {
                            Icon(painterResource(R.drawable.ic_select), contentDescription = stringResource(R.string.action_select))
                        }
                    }
                },
            )
            IncomingBanner(onSaveHere = null)
        }
        Box(Modifier.weight(1f)) {
            if (state.loaded && state.folders.isEmpty() && state.files.isEmpty() && state.remote.isEmpty()) {
                Text(
                    stringResource(R.string.empty_favorites),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxSize().padding(24.dp).align(Alignment.Center),
                )
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    if (state.folders.isNotEmpty()) {
                        item(key = "h-folders") { SectionHeader(stringResource(R.string.section_folders)) }
                        itemsIndexed(state.folders, key = { _, it -> "d:" + it.path }) { index, fav ->
                            FavoriteRow(fav, index, state.folders.size, if (fav.path == focusedPath) rowFocus else null, launcher::open, viewModel::remove, viewModel::move, row, actionsState)
                        }
                    }
                    if (state.files.isNotEmpty()) {
                        item(key = "h-files") { SectionHeader(stringResource(R.string.section_files)) }
                        itemsIndexed(state.files, key = { _, it -> "f:" + it.path }) { index, fav ->
                            FavoriteRow(fav, index, state.files.size, if (fav.path == focusedPath) rowFocus else null, launcher::open, viewModel::remove, viewModel::move, row, actionsState)
                        }
                    }
                    if (state.remote.isNotEmpty()) {
                        item(key = "h-remote") { SectionHeader(stringResource(R.string.section_remote_favorites)) }
                        itemsIndexed(state.remote, key = { _, it -> "r:" + it.route }) { index, fav ->
                            val where = fav.server?.let { stringResource(R.string.favorite_on_server, it) }
                            // Pendant une sélection (fichiers du téléphone), ces lignes restent lisibles mais inactives.
                            val idle = actionsState.selecting
                            ItemRow(
                                icon = R.drawable.ic_cloud,
                                title = fav.name,
                                detail = where,
                                spoken = positioned(listOfNotNull(fav.name, FileTypeDescriber.describe(fav.name, true), where).joinToString(", "), index, state.remote.size),
                                clickLabel = stringResource(R.string.action_open),
                                onClick = if (idle) null else ({ onOpen(fav.route) }),
                                actions = if (idle) emptyList() else listOf(RowAction(removeLabel) { viewModel.remove(fav) }),
                                focusRequester = if (fav.route == focusedPath) rowFocus else null,
                            )
                        }
                    }
                }
            }
        }
        if (actionsState.selecting) {
            FileSelectionBar(actions, row, extras = listOf(SelectionExtra(R.drawable.ic_close, removeLabel, viewModel::removeSelection)))
        }
        StatusMessage(announcement)
    }

    FileActionsDialogs(actions)
}

@Composable
internal fun FavoriteRow(
    fav: Favorite,
    index: Int,
    count: Int,
    focusRequester: FocusRequester?,
    open: (String, String, Boolean) -> Unit,
    onRemove: (Favorite) -> Unit,
    onMove: (Favorite, Boolean) -> Unit,
    row: FileRowContext,
    actionsState: FileActionsState,
) {
    val item = fav.item
    val where = fav.parents.joinToString(", ")
    val inText = if (where.isEmpty()) null else stringResource(R.string.favorite_in, where)
    val missing = stringResource(R.string.favorite_missing)
    val spoken = if (item == null) {
        listOfNotNull(fav.name, inText, missing).joinToString(", ")
    } else {
        listOfNotNull(FileDescriptions.spoken(item).replaceFirst(item.name, fav.name), inText).joinToString(", ")
    }
    val detail = if (item == null) missing else listOf(FileDescriptions.visibleDetail(item), fav.parents.joinToString(" › ")).filter { it.isNotEmpty() }.joinToString(" · ")
    ItemRow(
        icon = itemIcon(fav.name, item?.isDirectory != false),
        title = fav.name,
        detail = detail,
        spoken = positioned(spoken, index, count),
        clickLabel = stringResource(R.string.action_open),
        onClick = item?.let { { open(it.path, it.name, it.isDirectory) } },
        focusRequester = focusRequester,
        actions = run {
            // Propres aux favoris : Monter, Descendre, Retirer des favoris (seules actions d'un favori introuvable).
            val own = buildList {
                if (index > 0) add(RowAction(stringResource(R.string.action_move_up)) { onMove(fav, true) })
                if (index < count - 1) add(RowAction(stringResource(R.string.action_move_down)) { onMove(fav, false) })
                add(RowAction(stringResource(R.string.action_remove_favorite)) { onRemove(fav) })
            }
            if (item == null) own else row.rowActions(item, favorites = null, extras = own)
        },
        // Un favori introuvable ne peut pas être coché.
        selecting = actionsState.selecting && item != null,
        selected = item != null && item.path in actionsState.selected,
        onToggle = item?.let { { row.actions.toggleSelection(it) } },
    )
}
