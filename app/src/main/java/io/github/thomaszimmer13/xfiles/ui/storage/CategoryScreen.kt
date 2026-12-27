package io.github.thomaszimmer13.xfiles.ui.storage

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.FileDescriptions
import io.github.thomaszimmer13.xfiles.data.media.Categories
import io.github.thomaszimmer13.xfiles.data.media.Category
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.fileItemOf
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.IncomingBanner
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.itemIcon
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import io.github.thomaszimmer13.xfiles.ui.components.rememberFileLauncher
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Un fichier de la catégorie, avec son emplacement lisible (« Mémoire interne, DCIM, Camera »). */
data class CategoryEntry(val item: FileItem, val parents: List<String>)

data class CategoryUiState(
    val category: Category? = null,
    val entries: List<CategoryEntry> = emptyList(),
    val loading: Boolean = true,
)

class CategoryViewModel(application: Application) : AndroidViewModel(application), FileListHost {
    private val container = (application as XFilesApplication).container
    private val _state = MutableStateFlow(CategoryUiState())
    val state: StateFlow<CategoryUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)

    /** Actions de l'Explorer sur les fichiers de la catégorie (corbeille, sélection, renommer…). */
    val actions = FileActions(application, viewModelScope, announcer, this)

    /** Chemins d'une catégorie (index des médias d'Android) ; remplaçable dans les tests. */
    internal var source: (Category) -> List<String> = { Categories.paths(getApplication(), it) }

    override fun displayed(): List<FileItem> = _state.value.entries.map { it.item }

    /** Après une opération : les fichiers disparus sont retirés, les autres relus (taille, date). */
    override suspend fun refresh() {
        val roots = container.volumeRepository.volumeRoots()
        val updated = withContext(Dispatchers.IO) {
            _state.value.entries.mapNotNull { e -> File(e.item.path).takeIf { it.isFile }?.let { describe(it, roots) } }
        }
        _state.update { it.copy(entries = updated) }
    }

    /** Un fichier renommé reste à sa place dans la liste. */
    override suspend fun onRenamed(oldPath: String, newPath: String) {
        val roots = container.volumeRepository.volumeRoots()
        val renamed = withContext(Dispatchers.IO) { describe(File(newPath), roots) }
        _state.update { s -> s.copy(entries = s.entries.map { if (it.item.path == oldPath) renamed else it }) }
    }

    private fun describe(file: File, roots: List<Pair<String, String>>) =
        CategoryEntry(fileItemOf(file), Breadcrumbs.of(file.parent.orEmpty(), roots).map { c -> c.name })

    fun load(category: Category, force: Boolean = false) {
        if (!force && _state.value.category == category && !_state.value.loading) return
        if (_state.value.category != category) _state.value = CategoryUiState(category)
        viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) {
                val roots = container.volumeRepository.volumeRoots()
                runCatching { source(category) }.getOrDefault(emptyList())
                    .map(::File).filter { it.isFile }
                    .map { describe(it, roots) }
            }
            _state.update { it.copy(entries = entries, loading = false) }
            if (entries.size >= Categories.MAX_LISTED) announcer.announce(getApplication<Application>().getString(R.string.category_truncated, Categories.MAX_LISTED))
        }
    }
}

/**
 * Une catégorie (Images, Vidéos, Audio, Documents, Archives, APK), du plus récent au plus ancien.
 * Ordre de balayage : Retour → titre (« Images, 245 éléments ») → Sélectionner → fichiers.
 * Appui double : ouvrir ; actions : celles de l'Explorer (afficher dans le dossier, ouvrir avec, partager,
 * renommer, copier, déplacer…, sélectionner, détails, mettre à la corbeille).
 * En mode sélection, les fichiers deviennent des cases à cocher (supprimer ou déplacer 20 photos d'un coup).
 */
@Composable
fun CategoryScreen(
    category: Category,
    onOpen: (String) -> Unit,
    onReveal: (String) -> Unit,
    onBack: () -> Unit,
    viewModel: CategoryViewModel = viewModel(),
) {
    LaunchedEffect(category) { viewModel.load(category) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val launcher = rememberFileLauncher(onRoute = onOpen, onProblem = { viewModel.announcer.announce(it) })
    val actions = viewModel.actions
    val actionsState by actions.state.collectAsStateWithLifecycle()
    val row = rememberFileRowContext(actions, launcher, onOpen, onReveal)
    BackHandler(enabled = actionsState.selecting) { actions.endSelection(moveFocusToTitle = false) }

    val ready = state.category == category && !state.loading
    val title = stringResource(categoryLabel(category))
    val spokenTitle = if (ready) "$title, ${FileDescriptions.itemCount(state.entries.size)}" else title
    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    FocusOnceEffect(ready = true) { titleFocus.requestFocus() }
    var focusPath by remember { mutableStateOf<String?>(null) }
    FileFocusEffect(
        actions, listState, titleFocus, rowFocus,
        indexOf = { p -> state.entries.indexOfFirst { it.item.path == p } },
        onItem = { focusPath = it },
        listKey = state.entries,
    )

    val openLabel = stringResource(R.string.action_open)

    Column(Modifier.fillMaxSize()) {
        if (actionsState.selecting) {
            SelectionTopBar(actions, state.entries.size, titleFocus)
        } else {
            XFilesTopBar(
                title = title,
                spokenTitle = spokenTitle,
                onBack = onBack,
                titleFocus = titleFocus,
                actions = {
                    if (ready && state.entries.isNotEmpty()) {
                        IconButton(onClick = { actions.startSelection() }) {
                            Icon(painterResource(R.drawable.ic_select), contentDescription = stringResource(R.string.action_select))
                        }
                    }
                },
            )
            IncomingBanner(onSaveHere = null)
        }
        Box(Modifier.weight(1f)) {
            when {
                !ready -> Centered(stringResource(R.string.folder_loading))
                state.entries.isEmpty() -> Centered(stringResource(R.string.category_empty))
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(state.entries, key = { _, it -> it.item.path }) { index, entry ->
                        val item = entry.item
                        val where = entry.parents.joinToString(", ")
                        ItemRow(
                            icon = itemIcon(item.name, false),
                            title = item.name,
                            detail = listOf(FileDescriptions.visibleDetail(item), entry.parents.joinToString(" › ")).filter { it.isNotEmpty() }.joinToString(" · "),
                            spoken = positioned(
                                FileDescriptions.spoken(item) + if (where.isNotEmpty()) ", " + stringResource(R.string.favorite_in, where) else "",
                                index,
                                state.entries.size,
                            ),
                            clickLabel = openLabel,
                            onClick = { launcher.open(item.path, item.name, false) },
                            focusRequester = if (item.path == focusPath) rowFocus else null,
                            actions = row.rowActions(item, actionsState.favorites),
                            selecting = actionsState.selecting,
                            selected = item.path in actionsState.selected,
                            onToggle = { actions.toggleSelection(item) },
                        )
                    }
                }
            }
        }
        if (actionsState.selecting) FileSelectionBar(actions, row)
        StatusMessage(announcement)
    }

    FileActionsDialogs(actions)
}

fun categoryLabel(category: Category): Int = when (category) {
    Category.IMAGES -> R.string.category_images
    Category.VIDEOS -> R.string.category_videos
    Category.AUDIO -> R.string.category_audio
    Category.DOCUMENTS -> R.string.category_documents
    Category.ARCHIVES -> R.string.category_archives
    Category.APK -> R.string.category_apk
}

@Composable
internal fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}
