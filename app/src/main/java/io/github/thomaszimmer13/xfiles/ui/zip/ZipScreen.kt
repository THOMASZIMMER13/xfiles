package io.github.thomaszimmer13.xfiles.ui.zip

import io.github.thomaszimmer13.xfiles.data.fs.Ephemeral
import android.app.Application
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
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
import io.github.thomaszimmer13.xfiles.data.archive.ArchiveEntry
import io.github.thomaszimmer13.xfiles.data.archive.Archives
import io.github.thomaszimmer13.xfiles.data.archive.ZipArchive
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.PasswordGate
import io.github.thomaszimmer13.xfiles.ui.components.PasswordGateDialog
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.itemIcon
import io.github.thomaszimmer13.xfiles.ui.components.rememberFileLauncher
import io.github.thomaszimmer13.xfiles.ui.components.rememberNotificationPermission
import io.github.thomaszimmer13.xfiles.ui.explorer.message
import io.github.thomaszimmer13.xfiles.ui.components.ToolButton
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ZipUiState(
    val zipPath: String? = null,
    val entries: List<ArchiveEntry> = emptyList(),
    val loading: Boolean = true,
    /** Message d'erreur (archive chiffrée, abîmée…), ou null. */
    val error: String? = null,
)

class ZipViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val transfers = container.transfers
    private val volumes = container.volumeRepository

    private val _state = MutableStateFlow(ZipUiState())
    val state: StateFlow<ZipUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)
    val passwordGate = PasswordGate(viewModelScope)

    /** Archive refermée (écran quitté) : ses mots de passe sont oubliés (audit F-04). */
    override fun onCleared() {
        passwordGate.clear()
        super.onCleared()
    }

    /** Lit l'archive (une seule fois tant qu'on reste dans la même). */
    fun load(zipPath: String) {
        if (_state.value.zipPath == zipPath && _state.value.error == null && !_state.value.loading) return
        // Autre archive : le mot de passe de la précédente n'est plus gardé (audit F-04).
        if (_state.value.zipPath != null && _state.value.zipPath != zipPath) passwordGate.clear()
        _state.value = ZipUiState(zipPath = zipPath)
        list(zipPath, passwordGate.knownPassword(zipPath))
    }

    private var listJob: kotlinx.coroutines.Job? = null

    private fun list(zipPath: String, password: String?) {
        // Une seule lecture à la fois : la réponse d'une archive quittée remplacerait la suivante (A-13).
        listJob?.cancel()
        listJob = viewModelScope.launch {
            val name = File(zipPath).name
            _state.value = try {
                ZipUiState(zipPath, withContext(Dispatchers.IO) { Archives.list(zipPath, password) }, loading = false)
            } catch (e: FileOperationException) {
                if (e.reason == FileOperationException.Reason.ENCRYPTED && password == null) {
                    // Noms chiffrés (7z, RAR) : il faut le mot de passe pour voir le contenu.
                    passwordGate.run(zipPath, name, force = true) { list(zipPath, it) }
                }
                ZipUiState(zipPath, loading = false, error = getApplication<Application>().getString(e.reason.message(), name))
            }
        }
    }

    /** Réessaie après une erreur (par exemple mot de passe refusé puis dialogue fermé). */
    fun retry(zipPath: String) {
        _state.value = ZipUiState(zipPath = zipPath)
        list(zipPath, passwordGate.knownPassword(zipPath))
    }

    /**
     * Où extraire : à côté de l'archive, ou dans Téléchargements si ce n'est qu'une copie de passage (archive d'un
     * serveur, ou ouverte depuis une autre app) : à côté, le résultat serait invisible puis effacé.
     */
    internal fun targetDir(zipPath: String): String? =
        if (io.github.thomaszimmer13.xfiles.data.fs.Ephemeral.isEphemeral(zipPath, getApplication<Application>().cacheDir)) {
            io.github.thomaszimmer13.xfiles.data.media.Categories.downloadsDir().path
        } else {
            File(zipPath).parent
        }

    /** Nom du dossier où l'on extrait. */
    fun parentName(zipPath: String): String {
        val parent = targetDir(zipPath).orEmpty()
        return Breadcrumbs.of(parent, volumes.volumeRoots()).lastOrNull()?.name ?: File(parent).name
    }

    /** Extrait [entry] (null = toute l'archive) à côté de l'archive. */
    fun extract(zipPath: String, entry: ArchiveEntry?) {
        val parent = targetDir(zipPath) ?: return
        passwordGate.run(zipPath, File(zipPath).name) { password ->
            if (!transfers.extract(zipPath, entry?.path, parent, parentName(zipPath), password)) {
                announcer.announce(getApplication<Application>().getString(R.string.transfer_busy))
            }
        }
    }

    /** Extrait un fichier dans le cache de l'app pour l'ouvrir dans une autre app (aperçu). */
    fun preview(zipPath: String, entry: ArchiveEntry, open: (String) -> Unit) {
        previewMany(zipPath, listOf(entry)) { open(it.single()) }
    }

    /** Extrait des fichiers dans le dossier d'aperçu (vidé d'abord), pour les ouvrir ou les partager. */
    fun previewMany(zipPath: String, entries: List<ArchiveEntry>, then: (List<String>) -> Unit) {
        if (entries.isEmpty()) return
        passwordGate.run(zipPath, File(zipPath).name) { password ->
            viewModelScope.launch {
                var current = entries.first()
                try {
                    val paths = withContext(Dispatchers.IO) {
                        val cache = getApplication<Application>().cacheDir
                        val dir = File(cache, Ephemeral.PREVIEW_DIR)
                        io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow(dir, cache)
                        dir.mkdirs()
                        entries.map { entry ->
                            current = entry
                            Archives.extract(zipPath, entry.path, dir, password = password)
                        }
                    }
                    then(paths)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FileOperationException) {
                    announcer.announce(getApplication<Application>().getString(e.reason.message(), current.name))
                } catch (_: Exception) {
                    announcer.announce(getApplication<Application>().getString(R.string.op_failed, current.name))
                }
            }
        }
    }

    // --- Sélection multiple (lot C) ---

    data class Selection(val selecting: Boolean = false, val selected: Set<String> = emptySet())

    private val _selection = MutableStateFlow(Selection())
    val selection: StateFlow<Selection> = _selection.asStateFlow()

    fun startSelection(first: ArchiveEntry?) {
        _selection.value = Selection(true, setOfNotNull(first?.path))
        if (first != null) {
            announcer.announce(getApplication<Application>().getString(R.string.selection_started_with, FileDescriptions.selectedCount(1)))
        }
    }

    fun endSelection(announce: Boolean = true) {
        if (!_selection.value.selecting) return
        _selection.value = Selection()
        if (announce) announcer.announce(getApplication<Application>().getString(R.string.selection_ended))
    }

    fun toggleSelection(entry: ArchiveEntry) {
        val s = _selection.value
        _selection.value = s.copy(selected = if (entry.path in s.selected) s.selected - entry.path else s.selected + entry.path)
        announceCount()
    }

    fun toggleSelectAll(children: List<ArchiveEntry>) {
        val all = children.mapTo(HashSet()) { it.path }
        val s = _selection.value
        _selection.value = s.copy(selected = if (s.selected.containsAll(all)) emptySet() else all)
        announceCount()
    }

    private fun announceCount() =
        announcer.announce(FileDescriptions.selectedCount(_selection.value.selected.size).replaceFirstChar { it.uppercase() } + ".")

    /** Extrait tous les éléments cochés à côté de l'archive, en une seule opération. */
    fun extractSelection(zipPath: String, children: List<ArchiveEntry>) {
        val prefixes = children.filter { it.path in _selection.value.selected }.map { it.path }
        if (prefixes.isEmpty()) return
        val parent = targetDir(zipPath) ?: return
        _selection.value = Selection()
        passwordGate.run(zipPath, File(zipPath).name) { password ->
            if (!transfers.extractMany(zipPath, prefixes, parent, parentName(zipPath), password)) {
                announcer.announce(getApplication<Application>().getString(R.string.transfer_busy))
            }
        }
    }

    /** Partage les fichiers cochés (les dossiers ne se partagent pas). */
    fun shareSelection(zipPath: String, children: List<ArchiveEntry>, share: (List<Pair<String, String>>) -> Unit) {
        val targets = children.filter { it.path in _selection.value.selected }
        if (targets.isEmpty()) return
        if (targets.any { it.isDirectory }) return announcer.announce(getApplication<Application>().getString(R.string.selection_share_folders))
        previewMany(zipPath, targets) { paths ->
            _selection.value = Selection()
            share(paths.zip(targets).map { (path, entry) -> path to entry.name })
        }
    }
}

/**
 * Contenu d'une archive (zip, 7z, tar, RAR…), en lecture seule, parcouru comme un dossier.
 * Ordre de balayage : Retour → titre (« Photos.zip, archive, 12 éléments ») → Tout extraire → éléments.
 * Fichier : appui double = ouvrir (aperçu) ; actions : ouvrir avec, partager, extraire, sélectionner, détails.
 * Dossier : appui double = entrer ; actions : extraire, sélectionner, détails.
 * En mode sélection (lot C), les lignes deviennent des cases à cocher ; en bas, Extraire et Partager.
 *
 * @param inner dossier interne affiché (« » = racine) ; [focusRoute] : route d'où l'on revient.
 */
@Composable
fun ZipScreen(
    zipPath: String,
    inner: String,
    focusRoute: String?,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    viewModel: ZipViewModel = viewModel(),
) {
    LaunchedEffect(zipPath) { viewModel.load(zipPath) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val launcher = rememberFileLauncher(onRoute = onOpen, onProblem = { viewModel.announcer.announce(it) })
    val withNotifications = rememberNotificationPermission()
    val passwordRequest by viewModel.passwordGate.request.collectAsStateWithLifecycle()

    val ready = state.zipPath == zipPath && !state.loading
    // Calculés une fois par dossier, pas à chaque déplacement du focus (archives de milliers d'éléments).
    val children = remember(ready, state.entries, inner) {
        if (ready) ZipArchive.children(state.entries, inner)
            .sortedWith(compareBy({ !it.isDirectory }, { io.github.thomaszimmer13.xfiles.domain.FileSorter.naturalKey(it.name.lowercase()) })) else emptyList()
    }
    val childCounts = remember(state.entries) { state.entries.groupingBy { it.parent }.eachCount() }
    val zipName = File(zipPath).name
    val title = if (inner.isEmpty()) zipName else inner.substringAfterLast('/')
    val kind = if (inner.isEmpty()) stringResource(R.string.archive_kind) else null
    val spokenTitle = listOfNotNull(title, kind, if (ready && state.error == null) FileDescriptions.itemCount(children.size) else null).joinToString(", ")

    // Retour depuis un sous-dossier de l'archive : focus sur ce sous-dossier.
    val focusEntry = (focusRoute?.let(Routes::parse) as? Routes.Route.Zip)?.takeIf { it.path == zipPath }?.inner
        ?.let { inner2 -> children.firstOrNull { inner2 == it.path || inner2.startsWith(it.path + "/") }?.path }
    val listState = rememberLazyListState()
    val rowFocus = remember { FocusRequester() }
    val titleFocus = remember { FocusRequester() }
    FocusOnceEffect(ready = ready) {
        val index = children.indexOfFirst { it.path == focusEntry }
        if (index >= 0) {
            listState.scrollToItem(index)
            withFrameNanos { }
            rowFocus.requestFocus()
        } else {
            titleFocus.requestFocus()
        }
    }

    val openLabel = stringResource(R.string.action_open)
    val openWithLabel = stringResource(R.string.action_open_with)
    val extractLabel = stringResource(R.string.action_extract)
    val shareLabel = stringResource(R.string.action_share)
    val selectLabel = stringResource(R.string.action_select)
    val detailsLabel = stringResource(R.string.action_details)

    val selection by viewModel.selection.collectAsStateWithLifecycle()
    // Changer de dossier dans l'archive referme la sélection, qui ne porte que sur un dossier.
    LaunchedEffect(inner) { viewModel.endSelection(announce = false) }
    androidx.activity.compose.BackHandler(enabled = selection.selecting) { viewModel.endSelection() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun focusTitle() = scope.launch {
        withFrameNanos { }
        runCatching { titleFocus.requestFocus() }
    }
    var detailsEntry by remember { androidx.compose.runtime.mutableStateOf<ArchiveEntry?>(null) }

    Column(Modifier.fillMaxSize()) {
        if (selection.selecting) {
            io.github.thomaszimmer13.xfiles.ui.files.SelectionHeader(
                count = selection.selected.size,
                total = children.size,
                onEnd = { viewModel.endSelection(); focusTitle() },
                onToggleAll = { viewModel.toggleSelectAll(children) },
                titleFocus = titleFocus,
            )
        } else XFilesTopBar(
            title = title,
            spokenTitle = spokenTitle,
            onBack = onBack,
            titleFocus = titleFocus,
            actions = {
                if (ready && state.error == null) {
                    if (children.isNotEmpty()) {
                        IconButton(onClick = { viewModel.startSelection(null); focusTitle() }) {
                            Icon(painterResource(R.drawable.ic_select), contentDescription = stringResource(R.string.action_select))
                        }
                    }
                    IconButton(onClick = { withNotifications { viewModel.extract(zipPath, null) } }) {
                        Icon(painterResource(R.drawable.ic_unarchive), contentDescription = stringResource(R.string.action_extract_all))
                    }
                }
            },
        )
        Box(Modifier.weight(1f)) {
            val error = state.error
            when {
                !ready -> Centered(stringResource(R.string.folder_loading))
                error != null -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    TextButton(onClick = { viewModel.retry(zipPath) }) { Text(stringResource(R.string.action_retry)) }
                }
                children.isEmpty() -> Centered(stringResource(R.string.folder_empty))
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(children, key = { _, it -> it.path }) { index, entry ->
                        val item = FileItem(
                            path = entry.path,
                            name = entry.name,
                            isDirectory = entry.isDirectory,
                            sizeBytes = entry.size,
                            lastModified = entry.time,
                            childCount = if (entry.isDirectory) childCounts[entry.path] ?: 0 else null,
                        )
                        ItemRow(
                            icon = itemIcon(entry.name, entry.isDirectory),
                            title = entry.name,
                            detail = FileDescriptions.visibleDetail(item),
                            spoken = positioned(FileDescriptions.spoken(item), index, children.size),
                            clickLabel = openLabel,
                            onClick = {
                                if (entry.isDirectory) {
                                    onOpen(Routes.zip(zipPath, entry.path))
                                } else {
                                    viewModel.preview(zipPath, entry) { launcher.openTemporary(it, entry.name, chooser = false) }
                                }
                            },
                            focusRequester = if (entry.path == focusEntry) rowFocus else null,
                            actions = buildList {
                                if (!entry.isDirectory) {
                                    add(RowAction(openWithLabel) { viewModel.preview(zipPath, entry) { launcher.openTemporary(it, entry.name, chooser = true) } })
                                    add(RowAction(shareLabel) { viewModel.preview(zipPath, entry) { launcher.share(it, entry.name) } })
                                }
                                add(RowAction(extractLabel) { withNotifications { viewModel.extract(zipPath, entry) } })
                                add(RowAction(selectLabel) { viewModel.startSelection(entry) })
                                add(RowAction(detailsLabel) { detailsEntry = entry })
                            },
                            selecting = selection.selecting,
                            selected = entry.path in selection.selected,
                            onToggle = { viewModel.toggleSelection(entry) },
                        )
                    }
                }
            }
        }
        if (selection.selecting) {
            val enabled = selection.selected.isNotEmpty()
            Column {
                androidx.compose.material3.HorizontalDivider()
                androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    ToolButton(R.drawable.ic_unarchive, extractLabel, enabled) { withNotifications { viewModel.extractSelection(zipPath, children) } }
                    ToolButton(R.drawable.ic_share, shareLabel, enabled) { viewModel.shareSelection(zipPath, children) { launcher.shareMany(it) } }
                }
            }
        }
        StatusMessage(announcement)
    }
    PasswordGateDialog(passwordRequest, onSubmit = viewModel.passwordGate::submit, onDismiss = viewModel.passwordGate::dismiss)
    detailsEntry?.let { entry ->
        ArchiveDetailsDialog(entry, location = listOf(zipName) + inner.split('/').filter { it.isNotEmpty() }, onDismiss = { detailsEntry = null })
    }
}

/** Détails d'un élément d'archive : seules les informations connues sont lues (jamais « 1970 »). */
@Composable
private fun ArchiveDetailsDialog(entry: ArchiveEntry, location: List<String>, onDismiss: () -> Unit) {
    val rows = buildList {
        add(io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow(stringResource(R.string.details_name), entry.name))
        add(
            io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow(
                stringResource(R.string.details_type),
                io.github.thomaszimmer13.xfiles.a11y.FileTypeDescriber.describe(entry.name, entry.isDirectory).replaceFirstChar { it.uppercase() },
            ),
        )
        if (!entry.isDirectory && entry.size >= 0) {
            add(
                io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow(
                    stringResource(R.string.details_size),
                    io.github.thomaszimmer13.xfiles.a11y.SizeFormatter.short(entry.size),
                    "${io.github.thomaszimmer13.xfiles.a11y.SizeFormatter.spoken(entry.size)}, ${entry.size} octets",
                ),
            )
        }
        if (entry.time > 0) {
            add(io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow(stringResource(R.string.details_modified), io.github.thomaszimmer13.xfiles.a11y.DateFormatter.full(entry.time)))
        }
        add(io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow(stringResource(R.string.details_location), location.joinToString(" › "), location.joinToString(", ")))
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                rows.forEach { io.github.thomaszimmer13.xfiles.ui.explorer.DetailLine(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}
