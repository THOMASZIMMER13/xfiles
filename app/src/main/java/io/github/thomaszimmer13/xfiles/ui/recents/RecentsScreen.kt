package io.github.thomaszimmer13.xfiles.ui.recents

import android.app.Application
import android.content.ContentResolver
import android.os.Bundle
import android.provider.MediaStore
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.painterResource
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
import io.github.thomaszimmer13.xfiles.a11y.DateFormatter
import io.github.thomaszimmer13.xfiles.a11y.FileTypeDescriber
import io.github.thomaszimmer13.xfiles.a11y.SizeFormatter
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.fileItemOf
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.ConfirmDialog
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
import io.github.thomaszimmer13.xfiles.ui.files.FileFocusEffect
import io.github.thomaszimmer13.xfiles.ui.files.FileListHost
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
import java.util.concurrent.TimeUnit

/** Fichier récent ; [openedAt] est renseigné pour les fichiers ouverts depuis XFiles. */
data class RecentFile(val item: FileItem, val parents: List<String>, val openedAt: Long?)

/** Dossier parcouru récemment dans XFiles. */
data class RecentFolder(val path: String, val name: String, val parents: List<String>, val openedAt: Long, val item: FileItem)

data class RecentsUiState(
    val folders: List<RecentFolder> = emptyList(),
    val opened: List<RecentFile> = emptyList(),
    val modified: List<RecentFile> = emptyList(),
    val loaded: Boolean = false,
)

class RecentsViewModel(application: Application) : AndroidViewModel(application), FileListHost {
    private val container = (application as XFilesApplication).container
    private val preferences = container.preferences
    private val volumes = container.volumeRepository

    private val _state = MutableStateFlow(RecentsUiState())
    val state: StateFlow<RecentsUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)

    /**
     * Une seule relecture à la fois : sans cela, une relecture lancée avant la mise à jour des préférences
     * (renommage) pouvait finir après celle qui suit, et l'élément renommé disparaissait de la liste.
     */
    private val refreshLock = kotlinx.coroutines.sync.Mutex()

    /** Actions de l'Explorer (corbeille, sélection, renommer…) sur les éléments des Récents. */
    val actions = FileActions(application, viewModelScope, announcer, this)

    override fun displayed(): List<FileItem> = _state.value.let { s -> s.folders.map { it.item } + s.opened.map { it.item } + s.modified.map { it.item } }

    override suspend fun onRemoved(paths: Set<String>) {
        // Un élément mis à la corbeille ne reste pas dans l'historique.
        paths.forEach {
            preferences.removeRecent(it)
            preferences.removeRecentFolder(it)
        }
    }
    private var history: List<io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository.RecentEntry> = emptyList()
    private var folderHistory: List<io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository.RecentEntry> = emptyList()

    init {
        viewModelScope.launch {
            preferences.recentFiles.collect {
                history = it
                refresh()
            }
        }
        viewModelScope.launch {
            preferences.recentFolders.collect {
                folderHistory = it
                refresh()
            }
        }
    }

    fun reload() {
        viewModelScope.launch { refresh() }
    }

    override suspend fun refresh() = refreshLock.withLock { refreshNow() }

    private suspend fun refreshNow() {
        var folders: List<RecentFolder> = emptyList()
        val (opened, modified) = withContext(Dispatchers.IO) {
            val roots = volumes.volumeRoots()
            val rootPaths = roots.map { it.second }.toSet()
            // Les emplacements eux-mêmes (Mémoire interne…) sont déjà à la racine de l'Explorer.
            folders = folderHistory.filter { it.path !in rootPaths && File(it.path).isDirectory }.take(MAX_FOLDERS).map { entry ->
                val crumbs = Breadcrumbs.of(entry.path, roots).map { it.name }
                RecentFolder(entry.path, crumbs.lastOrNull() ?: File(entry.path).name, crumbs.dropLast(1), entry.openedAt, fileItemOf(File(entry.path)))
            }
            fun describe(file: File, openedAt: Long?) =
                RecentFile(fileItemOf(file), Breadcrumbs.of(file.parent.orEmpty(), roots).map { it.name }, openedAt)

            val opened = history.map { File(it.path) to it.openedAt }.filter { it.first.isFile }.take(MAX_SHOWN).map { describe(it.first, it.second) }
            val openedPaths = opened.mapTo(HashSet()) { it.item.path }
            val modified = runCatching { recentlyModified() }.getOrDefault(emptyList())
                .filter { it !in openedPaths }
                .map(::File)
                .filter { it.isFile }
                .take(MAX_SHOWN)
                .map { describe(it, null) }
            opened to modified
        }
        _state.value = RecentsUiState(folders, opened, modified, loaded = true)
    }

    /**
     * Fichiers modifiés ces 7 derniers jours, d'après l'index des médias d'Android (photos, téléchargements,
     * documents…). Les dossiers cachés, la corbeille et les données des apps sont exclus.
     */
    private fun recentlyModified(): List<String> {
        val since = (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)) / 1000
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} >= ? AND ${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(since.toString()))
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Files.FileColumns.DATE_MODIFIED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, 150)
        }
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val paths = mutableListOf<String>()
        @Suppress("DEPRECATION")
        val column = MediaStore.Files.FileColumns.DATA
        getApplication<Application>().contentResolver.query(uri, arrayOf(column), args, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val path = cursor.getString(0) ?: continue
                val segments = path.split('/')
                if (segments.any { it.startsWith(".") || io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer.isReplaceTemp(it) }) continue
                if ("/Android/data/" in path || "/Android/obb/" in path || "/${LocalTrash.DIR_NAME}/" in path) continue
                paths += path
            }
        }
        return paths
    }

    /** Retire de l'historique ; le focus passe au voisin. */
    fun removeFromHistory(file: RecentFile) = removeOne(file.item.path, file.item.name) { preferences.removeRecent(it) }

    fun removeFolder(folder: RecentFolder) = removeOne(folder.path, folder.name) { preferences.removeRecentFolder(it) }

    private fun removeOne(path: String, name: String, remove: suspend (String) -> Unit) {
        viewModelScope.launch {
            val before = displayed().map { it.path }
            remove(path)
            refresh()
            actions.focusAfter(before, setOf(path))
            announcer.announce(getApplication<Application>().getString(R.string.recent_removed, name))
        }
    }

    /** Sélection : retire de l'historique les éléments cochés qui y sont (les fichiers seulement modifiés n'y sont pas). */
    fun removeSelectionFromHistory() {
        val inHistory = _state.value.let { s -> s.folders.map { it.path } + s.opened.map { it.item.path } }.toSet()
        actions.runOnSelection { items ->
            val targets = items.filter { it.path in inHistory }
            targets.forEach {
                preferences.removeRecent(it.path)
                preferences.removeRecentFolder(it.path)
            }
            val res = getApplication<Application>().resources
            announcer.announce(res.getQuantityString(R.plurals.recents_removed_many, targets.size, targets.size))
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            preferences.clearRecents()
            announcer.announce(getApplication<Application>().getString(R.string.recents_cleared))
        }
    }

    private companion object {
        const val MAX_SHOWN = 30
        const val MAX_FOLDERS = 8
    }
}

/**
 * Onglet Récents : « Dossiers récents », « Ouverts récemment » (depuis XFiles) puis « Modifiés récemment »
 * (7 derniers jours). Ordre de balayage : titre → Sélectionner → Effacer l'historique → sections → message d'état.
 * Chaque ligne a les actions de l'Explorer (renommer, copier, sélectionner, corbeille…) plus « Retirer de
 * l'historique » ; en mode sélection, les lignes deviennent des cases à cocher, comme dans l'Explorer.
 */
@Composable
fun RecentsScreen(
    onOpen: (String) -> Unit,
    onReveal: (String) -> Unit,
    focusPath: String?,
    viewModel: RecentsViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val actions = viewModel.actions
    val actionsState by actions.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.reload() }
    val launcher = rememberFileLauncher(onRoute = onOpen, onProblem = { viewModel.announcer.announce(it) })
    val row = rememberFileRowContext(actions, launcher, onOpen, onReveal)
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = actionsState.selecting) { actions.endSelection(moveFocusToTitle = false) }

    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val focusTarget = focusPath?.let { target ->
        state.folders.firstOrNull { target == it.path || target.startsWith(it.path + "/") }?.path
            ?: (state.opened + state.modified).firstOrNull { target == it.item.path || it.item.path.startsWith("$target/") }?.item?.path
    }
    var focusedPath by remember { mutableStateOf<String?>(null) }
    FocusOnceEffect(ready = state.loaded && focusTarget != null) {
        focusedPath = focusTarget
        withFrameNanos { }
        rowFocus.requestFocus()
    }
    // Position d'un chemin dans la liste, en-têtes de section compris.
    fun indexOf(path: String): Int {
        var index = 0
        if (state.folders.isNotEmpty()) {
            index++
            state.folders.indexOfFirst { it.path == path }.let { if (it >= 0) return index + it }
            index += state.folders.size
        }
        if (state.opened.isNotEmpty()) {
            index++
            state.opened.indexOfFirst { it.item.path == path }.let { if (it >= 0) return index + it }
            index += state.opened.size
        }
        if (state.modified.isNotEmpty()) {
            index++
            state.modified.indexOfFirst { it.item.path == path }.let { if (it >= 0) return index + it }
        }
        return -1
    }
    FileFocusEffect(actions, listState, titleFocus, rowFocus, ::indexOf, onItem = { focusedPath = it }, listKey = state)

    val openLabel = stringResource(R.string.action_open)
    val removeLabel = stringResource(R.string.action_remove_recent)
    val total = state.folders.size + state.opened.size + state.modified.size

    @Composable
    fun FolderRow(folder: RecentFolder, index: Int, count: Int) {
        val where = folder.parents.joinToString(", ")
        val spoken = listOfNotNull(
            folder.name,
            stringResource(R.string.kind_folder),
            DateFormatter.spoken(folder.openedAt, verb = "ouvert"),
            if (where.isEmpty()) null else stringResource(R.string.favorite_in, where),
        ).joinToString(", ")
        ItemRow(
            icon = R.drawable.ic_tab_explorer,
            title = folder.name,
            detail = listOf(DateFormatter.short(folder.openedAt), folder.parents.joinToString(" › ")).filter { it.isNotEmpty() }.joinToString(" · "),
            spoken = positioned(spoken, index, count),
            clickLabel = openLabel,
            onClick = { onOpen(folder.path) },
            focusRequester = if (folder.path == focusedPath) rowFocus else null,
            actions = row.rowActions(folder.item, actionsState.favorites, extras = listOf(RowAction(removeLabel) { viewModel.removeFolder(folder) })),
            selecting = actionsState.selecting,
            selected = folder.path in actionsState.selected,
            onToggle = { actions.toggleSelection(folder.item) },
        )
    }

    @Composable
    fun Row(file: RecentFile, index: Int, count: Int) {
        val item = file.item
        val where = file.parents.joinToString(", ")
        val date = file.openedAt?.let { DateFormatter.spoken(it, verb = "ouvert") } ?: item.lastModified.takeIf { it > 0 }?.let { DateFormatter.spoken(it) }
        val spoken = listOfNotNull(
            item.name,
            FileTypeDescriber.describe(item.name, false),
            SizeFormatter.spoken(item.sizeBytes),
            date,
            if (where.isEmpty()) null else stringResource(R.string.favorite_in, where),
        ).joinToString(", ")
        ItemRow(
            icon = itemIcon(item.name, false),
            title = item.name,
            detail = listOf(
                SizeFormatter.short(item.sizeBytes),
                DateFormatter.short(file.openedAt ?: item.lastModified),
                file.parents.joinToString(" › "),
            ).filter { it.isNotEmpty() }.joinToString(" · "),
            spoken = positioned(spoken, index, count),
            clickLabel = openLabel,
            onClick = { launcher.open(item.path, item.name, false) },
            focusRequester = if (item.path == focusedPath) rowFocus else null,
            actions = row.rowActions(
                item,
                actionsState.favorites,
                extras = if (file.openedAt != null) listOf(RowAction(removeLabel) { viewModel.removeFromHistory(file) }) else emptyList(),
            ),
            selecting = actionsState.selecting,
            selected = item.path in actionsState.selected,
            onToggle = { actions.toggleSelection(item) },
        )
    }

    Column(Modifier.fillMaxSize()) {
        if (actionsState.selecting) {
            SelectionTopBar(actions, total, titleFocus)
        } else {
            XFilesTopBar(
                title = stringResource(R.string.tab_recents),
                titleFocus = titleFocus,
                actions = {
                    if (total > 0) {
                        IconButton(onClick = { actions.startSelection() }) {
                            Icon(painterResource(R.drawable.ic_select), contentDescription = stringResource(R.string.action_select))
                        }
                    }
                    IconButton(onClick = { confirmClear = true }, enabled = state.opened.isNotEmpty() || state.folders.isNotEmpty()) {
                        Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.action_clear_recents))
                    }
                },
            )
        }
        if (!actionsState.selecting) IncomingBanner(onSaveHere = null)
        Box(Modifier.weight(1f)) {
            if (state.loaded && total == 0) {
                Text(
                    stringResource(R.string.empty_recents),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxSize().padding(24.dp).align(Alignment.Center),
                )
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    if (state.folders.isNotEmpty()) {
                        item(key = "h-folders") { SectionHeader(stringResource(R.string.section_recent_folders)) }
                        itemsIndexed(state.folders, key = { _, it -> "d:" + it.path }) { i, f -> FolderRow(f, i, state.folders.size) }
                    }
                    if (state.opened.isNotEmpty()) {
                        item(key = "h-opened") { SectionHeader(stringResource(R.string.section_recent_opened)) }
                        itemsIndexed(state.opened, key = { _, it -> "o:" + it.item.path }) { i, f -> Row(f, i, state.opened.size) }
                    }
                    if (state.modified.isNotEmpty()) {
                        item(key = "h-modified") { SectionHeader(stringResource(R.string.section_recent_modified)) }
                        itemsIndexed(state.modified, key = { _, it -> "m:" + it.item.path }) { i, f -> Row(f, i, state.modified.size) }
                    }
                }
            }
        }
        if (actionsState.selecting) {
            FileSelectionBar(
                actions,
                row,
                extras = listOf(SelectionExtra(R.drawable.ic_close, removeLabel, viewModel::removeSelectionFromHistory)),
            )
        }
        StatusMessage(announcement)
    }

    FileActionsDialogs(actions)

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_clear_recents_title),
            message = stringResource(R.string.confirm_clear_recents_message),
            confirmLabel = stringResource(R.string.action_clear),
            onConfirm = {
                confirmClear = false
                viewModel.clearHistory()
            },
            onDismiss = { confirmClear = false },
        )
    }
}
