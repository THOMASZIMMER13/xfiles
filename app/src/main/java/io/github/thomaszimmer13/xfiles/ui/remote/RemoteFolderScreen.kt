package io.github.thomaszimmer13.xfiles.ui.remote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.foundation.background
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.RowMenu
import io.github.thomaszimmer13.xfiles.ui.components.asCustomActions
import io.github.thomaszimmer13.xfiles.ui.components.ToolButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.a11y.FileDescriptions
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.ui.components.ActionsDropdown
import io.github.thomaszimmer13.xfiles.ui.explorer.ClipboardBanner
import io.github.thomaszimmer13.xfiles.ui.explorer.SortDialog
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.itemIcon
import io.github.thomaszimmer13.xfiles.ui.components.rememberFileLauncher
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.NameDialog
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailLine
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow
import io.github.thomaszimmer13.xfiles.a11y.DateFormatter
import io.github.thomaszimmer13.xfiles.a11y.FileTypeDescriber
import io.github.thomaszimmer13.xfiles.a11y.SizeFormatter
import io.github.thomaszimmer13.xfiles.data.open.FileOpener
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

/** Élément de [parent] (chemin distant) qui mène vers [target] : celui d'où l'on revient. */
internal fun remoteChildToward(parent: String, target: String?): String? {
    val prefix = if (parent == "/") "/" else "$parent/"
    if (target == null || !target.startsWith(prefix) || target.length <= prefix.length) return null
    return prefix + target.removePrefix(prefix).substringBefore('/')
}

/**
 * Dossier d'un serveur : une ligne par élément (nom, taille, date), actions Télécharger, Copier, Déplacer, Renommer,
 * Supprimer… ; « Coller ici » reçoit le presse-papiers d'XFiles, venu du téléphone ou d'un serveur. Ouvrir un fichier
 * le copie d'abord dans le téléphone (cache), puis l'ouvre comme un fichier local.
 *
 * Avec [search], le même écran cherche sous [path] : champ de recherche, puis résultats, avec les mêmes actions et
 * « Afficher dans le dossier ».
 */
@Composable
fun RemoteFolderScreen(
    serverId: String,
    path: String,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    /** Chemin d'où l'on revient : le focus est replacé sur l'élément qui y mène (audit M-06). */
    focusPath: String? = null,
    search: Boolean = false,
    /** Affiche un résultat de recherche dans son dossier, focus dessus. */
    onReveal: (String) -> Unit = {},
    viewModel: RemoteFolderViewModel = viewModel(key = (if (search) "remote-search" else "remote") + ":$serverId:$path"),
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val appLock = remember(context) { (context.applicationContext as io.github.thomaszimmer13.xfiles.XFilesApplication).container.appLock }
    val protect by appLock.protectServers.collectAsStateWithLifecycle()
    val confirmed by appLock.serversConfirmed.collectAsStateWithLifecycle()
    // Réglage « Confirmer mon identité » : rien n'est chargé avant (le dossier Android n'est pas concerné).
    if (protect && !confirmed && serverId != io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess.SERVER_ID) {
        io.github.thomaszimmer13.xfiles.ui.security.IdentityGate(
            title = stringResource(R.string.security_servers_gate_title),
            onConfirmed = appLock::confirmServers,
            onBack = onBack,
        )
        return
    }
    LaunchedEffect(serverId, path) { if (viewModel.state.value.server == null) viewModel.load(serverId, path, search) else viewModel.refreshQuietly() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val launcher = rememberFileLauncher(onRoute = onOpen, onProblem = { viewModel.announcer.announce(it) })
    val titleFocus = remember { FocusRequester() }
    val itemFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val focusTarget = remember(focusPath) {
        if (search) viewModel.state.value.entries.firstOrNull { focusPath != null && (focusPath == it.path || focusPath.startsWith(it.path + "/")) }?.path
        else remoteChildToward(path, focusPath)
    }
    val fieldFocus = remember { FocusRequester() }
    if (search) androidx.compose.runtime.DisposableEffect(Unit) { onDispose { viewModel.stopSearch(quiet = true) } }
    FocusOnceEffect(ready = !state.loading && !state.locked) {
        val index = state.entries.indexOfFirst { it.path == focusTarget }
        if (index >= 0) {
            listState.scrollToItem(index)
            withFrameNanos { }
            runCatching { itemFocus.requestFocus() }.onFailure { titleFocus.requestFocus() }
        } else if (search && state.entries.isEmpty()) {
            fieldFocus.requestFocus()
        } else {
            titleFocus.requestFocus()
        }
    }
    // Ligne qui porte itemFocus : gardée après la demande, pour que l'élément reste focalisable.
    var focusedPath by remember { mutableStateOf(focusTarget) }
    RemoteFocusEffect(state.entries, state.focusRequest, listState, itemFocus, titleFocus, { focusedPath = it }, viewModel::consumeFocusRequest)
    var newFolder by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    val clip by remember(context) { (context.applicationContext as io.github.thomaszimmer13.xfiles.XFilesApplication).container.clipboard.content }.collectAsStateWithLifecycle()
    val favorites by remember(context) { (context.applicationContext as io.github.thomaszimmer13.xfiles.XFilesApplication).container.preferences.remoteFavorites }
        .collectAsStateWithLifecycle(emptyList())
    var renaming by remember { mutableStateOf<RemoteEntry?>(null) }
    var deleting by remember { mutableStateOf<RemoteEntry?>(null) }
    var details by remember { mutableStateOf<RemoteEntry?>(null) }
    val pathLabel = stringResource(R.string.details_path)
    val pathCopied = stringResource(R.string.path_copied)
    val copyPath: (RemoteEntry) -> Unit = { entry ->
        FileOpener.copyToClipboard(context, pathLabel, viewModel.displayPath(entry))
        viewModel.announcer.announce(pathCopied)
    }

    LaunchedEffect(state.opened) {
        state.opened?.let {
            viewModel.consumeOpened()
            launcher.open(it.path, it.name, false)
        }
    }
    LaunchedEffect(state.sharing) {
        state.sharing?.let {
            viewModel.consumeSharing()
            launcher.share(it.path, it.name)
        }
    }
    LaunchedEffect(state.openingWith) {
        state.openingWith?.let {
            viewModel.consumeOpeningWith()
            launcher.openWith(it.path, it.name)
        }
    }
    LaunchedEffect(state.sharingMany) {
        state.sharingMany?.let { files ->
            viewModel.consumeSharingMany()
            launcher.shareMany(files.map { it.path to it.name })
        }
    }
    var confirmDeleteSelection by remember { mutableStateOf(false) }
    // Retour arrière en mode sélection : on quitte seulement la sélection.
    androidx.activity.compose.BackHandler(enabled = state.selecting) { viewModel.endSelection(moveFocusToTitle = false) }

    val server = state.server
    val folderName = if (path == "/") server?.name.orEmpty() else RemoteClient.nameOf(path)
    val spokenTitle = when {
        server == null -> folderName
        state.locked -> stringResource(R.string.vault_title_locked, server.name)
        search -> stringResource(R.string.search_in, if (path == "/") server.name else stringResource(R.string.remote_folder_on, folderName, server.name))
        path == "/" -> stringResource(R.string.remote_title_root, server.name, state.entries.size)
        else -> stringResource(R.string.remote_title, folderName, server.name, state.entries.size)
    }
    Column(Modifier.fillMaxSize()) {
        if (state.selecting) {
            io.github.thomaszimmer13.xfiles.ui.files.SelectionHeader(
                count = state.selected.size,
                total = state.entries.size,
                onEnd = { viewModel.endSelection(moveFocusToTitle = true) },
                onToggleAll = viewModel::toggleSelectAll,
                titleFocus = titleFocus,
            )
        } else XFilesTopBar(
            title = if (search) stringResource(R.string.action_search) else folderName,
            spokenTitle = spokenTitle,
            onBack = onBack,
            titleFocus = titleFocus,
            actions = {
                if (server != null && server.protocol == Protocol.VAULT && !state.locked) {
                    IconButton(onClick = viewModel::lockVault) {
                        Icon(painterResource(R.drawable.ic_lock), contentDescription = stringResource(R.string.vault_lock))
                    }
                }
                if (server != null && !state.locked && state.entries.isNotEmpty()) {
                    IconButton(onClick = { viewModel.startSelection() }) {
                        Icon(painterResource(R.drawable.ic_select), contentDescription = stringResource(R.string.action_select))
                    }
                }
                if (server != null && !state.locked && !search) {
                    IconButton(onClick = { onOpen(Routes.remoteSearch(serverId, path)) }) {
                        Icon(painterResource(R.drawable.ic_search), contentDescription = stringResource(R.string.action_search))
                    }
                    androidx.compose.foundation.layout.Box {
                        IconButton(onClick = { showMore = true }) {
                            Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.action_more))
                        }
                        ActionsDropdown(
                            showMore,
                            listOfNotNull(
                                RowAction(stringResource(R.string.new_folder_title)) { newFolder = true },
                                RowAction(stringResource(R.string.sort_title)) { showSort = true },
                                if (state.canRemember) RowAction(stringResource(if (state.isFavorite) R.string.action_remove_favorite else R.string.action_add_favorite)) { viewModel.toggleFavorite(path) } else null,
                            ),
                        ) { showMore = false }
                    }
                }
            },
        )
        val waiting = clip
        if (waiting != null && server != null && !search && !state.locked && !state.selecting) {
            ClipboardBanner(waiting, onPaste = viewModel::paste, onClear = viewModel::clearClipboard)
        }
        val searching = state.search
        if (searching != null && !state.locked && !state.selecting) RemoteSearchHeader(searching, state.entries.size, fieldFocus, viewModel)
        StatusMessage(announcement)
        when {
            state.locked && server != null -> io.github.thomaszimmer13.xfiles.ui.vault.VaultUnlockPanel(server, state.unlocking, viewModel)
            state.loading && state.entries.isEmpty() -> Text(stringResource(R.string.remote_connecting), modifier = Modifier.padding(16.dp))
            state.error != null && state.entries.isEmpty() -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(state.error!!, style = MaterialTheme.typography.bodyLarge)
                Button(onClick = viewModel::refresh) { Text(stringResource(R.string.remote_retry)) }
                when (server?.protocol) {
                    null, Protocol.VAULT -> Unit
                    Protocol.SHIZUKU -> TextButton(onClick = { onOpen(Routes.SHIZUKU) }) { Text(stringResource(R.string.shizuku_open_guide)) }
                    else -> TextButton(onClick = { onOpen(Routes.serverEdit(server.id)) }) { Text(stringResource(R.string.remote_edit_server)) }
                }
            }
            search && state.entries.isEmpty() -> Unit
            state.entries.isEmpty() -> Text(stringResource(R.string.folder_empty), modifier = Modifier.padding(16.dp))
            else -> RemoteEntryList(
                entries = state.entries,
                listState = listState,
                itemFocus = itemFocus,
                focusedPath = focusedPath,
                modifier = Modifier.weight(1f),
                selecting = state.selecting,
                selected = state.selected,
                onToggle = viewModel::toggleSelection,
            ) { entry ->
                        EntryActions(
                            open = { if (entry.isDirectory) onOpen(Routes.remote(serverId, entry.path)) else viewModel.open(entry) },
                            download = { viewModel.download(entry) },
                            share = if (entry.isDirectory) null else ({ viewModel.share(entry) }),
                            rename = { renaming = entry },
                            details = { details = entry },
                            copyPath = { copyPath(entry) },
                            delete = { deleting = entry },
                            openWith = if (entry.isDirectory) null else ({ viewModel.openWith(entry) }),
                            select = { viewModel.startSelection(entry) },
                            copy = { viewModel.putInClipboard(listOf(entry), TransferMode.COPY) },
                            move = { viewModel.putInClipboard(listOf(entry), TransferMode.MOVE) },
                            favorite = if (entry.isDirectory && state.canRemember) ({ viewModel.toggleFavorite(entry.path) }) else null,
                            isFavorite = favorites.any { it.serverId == serverId && it.path == entry.path },
                            reveal = if (search) ({ onReveal(Routes.remote(serverId, entry.path)) }) else null,
                            where = if (search) RemoteClient.parent(entry.path).trim('/').split('/').filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { server?.name } else null,
                        )
            }
        }
        if (state.selecting) {
            val enabled = state.selected.isNotEmpty()
            Column {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    ToolButton(R.drawable.ic_paste, stringResource(R.string.remote_download_short), enabled, viewModel::downloadSelection)
                    ToolButton(R.drawable.ic_copy, stringResource(R.string.action_copy), enabled) { viewModel.putSelectionInClipboard(TransferMode.COPY) }
                    ToolButton(R.drawable.ic_move, stringResource(R.string.action_move), enabled) { viewModel.putSelectionInClipboard(TransferMode.MOVE) }
                    ToolButton(R.drawable.ic_share, stringResource(R.string.action_share), enabled, viewModel::shareSelection)
                    ToolButton(R.drawable.ic_delete, stringResource(R.string.remote_delete), enabled) { confirmDeleteSelection = true }
                }
            }
        }
    }

    if (confirmDeleteSelection && state.selected.isNotEmpty()) {
        val count = state.selected.size
        AlertDialog(
            onDismissRequest = { confirmDeleteSelection = false },
            title = { Text(stringResource(R.string.remote_delete_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(androidx.compose.ui.res.pluralStringResource(R.plurals.remote_delete_many_message, count, count)) },
            confirmButton = { TextButton(onClick = { confirmDeleteSelection = false; viewModel.deleteSelection() }) { Text(stringResource(R.string.remote_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDeleteSelection = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    if (showSort) {
        SortDialog(
            folder = state.folderSort,
            canBeOwn = state.canRemember,
            onApply = { options, onlyHere -> showSort = false; viewModel.applySort(options, onlyHere) },
            onDismiss = { showSort = false },
        )
    }
    if (newFolder) {
        NameDialog(
            title = stringResource(R.string.new_folder_title),
            confirmLabel = stringResource(R.string.action_create),
            initialName = NameValidator.uniqueName(stringResource(R.string.new_folder_default), viewModel.names()),
            keepExtension = false,
            check = { NameValidator.check(it, viewModel.names()) },
            onConfirm = { newFolder = false; viewModel.mkdir(it) },
            onDismiss = { newFolder = false },
        )
    }
    renaming?.let { entry ->
        NameDialog(
            title = stringResource(R.string.rename_title, entry.name),
            confirmLabel = stringResource(R.string.action_rename),
            initialName = entry.name,
            keepExtension = !entry.isDirectory,
            check = { NameValidator.check(it, viewModel.names(), entry.name) },
            onConfirm = { renaming = null; viewModel.rename(entry, it) },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.remote_delete_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(if (entry.isDirectory) R.string.remote_delete_folder_message else R.string.remote_delete_message, entry.name)) },
            confirmButton = { TextButton(onClick = { deleting = null; viewModel.delete(entry) }) { Text(stringResource(R.string.remote_delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    details?.let { entry ->
        RemoteDetailsDialog(
            entry = entry,
            serverName = server?.name.orEmpty(),
            onCopyPath = { details = null; copyPath(entry) },
            onDismiss = { details = null },
        )
    }
    state.hostKey?.let { key ->
        AlertDialog(
            onDismissRequest = viewModel::rejectHostKey,
            title = { Text(stringResource(if (key.changed) R.string.remote_host_key_changed_title else R.string.remote_host_key_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(if (key.changed) R.string.remote_host_key_changed_message else R.string.remote_host_key_message, key.fingerprint)) },
            confirmButton = { TextButton(onClick = viewModel::trustHostKey) { Text(stringResource(R.string.remote_host_key_trust)) } },
            dismissButton = { TextButton(onClick = viewModel::rejectHostKey) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * Après une création, un renommage ou une suppression (audit M-06) : focus sur l'élément concerné
 * ou son voisin, sinon sur le titre (dossier devenu vide).
 */
@Composable
internal fun RemoteFocusEffect(
    entries: List<RemoteEntry>,
    focusRequest: FocusRequest?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    itemFocus: FocusRequester,
    titleFocus: FocusRequester,
    /** Ligne à munir de [itemFocus] avant la demande de focus. */
    onFocusPath: (String) -> Unit,
    onConsumed: () -> Unit,
) {
    LaunchedEffect(focusRequest, entries) {
        when (focusRequest) {
            null -> return@LaunchedEffect
            FocusRequest.Title -> {
                withFrameNanos { }
                runCatching { titleFocus.requestFocus() }
            }
            is FocusRequest.Item -> {
                val index = entries.indexOfFirst { it.path == focusRequest.path }
                if (index < 0) return@LaunchedEffect
                onFocusPath(focusRequest.path)
                listState.scrollToItem(index)
                withFrameNanos { }
                withFrameNanos { }
                runCatching { itemFocus.requestFocus() }
            }
        }
        onConsumed()
    }
}

/** Liste d'un dossier distant : une ligne TalkBack par élément ; [focusedPath] reçoit [itemFocus]. */
@Composable
internal fun RemoteEntryList(
    entries: List<RemoteEntry>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    itemFocus: FocusRequester,
    focusedPath: String?,
    modifier: Modifier = Modifier,
    selecting: Boolean = false,
    selected: Set<String> = emptySet(),
    onToggle: (RemoteEntry) -> Unit = {},
    actionsFor: (RemoteEntry) -> EntryActions,
) {
    LazyColumn(modifier, state = listState) {
        items(entries, key = { it.path }) { entry ->
            EntryRow(
                entry = entry,
                focusRequester = if (entry.path == focusedPath) itemFocus else null,
                actions = actionsFor(entry),
                selecting = selecting,
                selected = entry.path in selected,
                onToggle = { onToggle(entry) },
            )
        }
    }
}

/** Actions d'une ligne ; [share] et [openWith] sont null pour un dossier. */
internal class EntryActions(
    val open: () -> Unit,
    val download: () -> Unit,
    val share: (() -> Unit)?,
    val rename: () -> Unit,
    val details: () -> Unit,
    val copyPath: () -> Unit,
    val delete: () -> Unit,
    val openWith: (() -> Unit)? = null,
    /** Entre en mode sélection en cochant cet élément. */
    val select: (() -> Unit)? = null,
    /** Mettent l'élément dans le presse-papiers, pour le coller sur le téléphone ou un serveur. */
    val copy: (() -> Unit)? = null,
    val move: (() -> Unit)? = null,
    /** Dossier : ajoute aux Favoris ou en retire. */
    val favorite: (() -> Unit)? = null,
    val isFavorite: Boolean = false,
    /** Résultat de recherche : l'afficher dans son dossier. */
    val reveal: (() -> Unit)? = null,
    /** Résultat de recherche : dossiers qui le contiennent, lus après la date. */
    val where: String? = null,
)

/** Champ de recherche, bouton Rechercher ou Arrêter, et ce qui a été parcouru (lu quand on y passe, pas annoncé). */
@Composable
private fun RemoteSearchHeader(search: RemoteSearch, count: Int, fieldFocus: FocusRequester, viewModel: RemoteFolderViewModel) {
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun start() {
        keyboard?.hide()
        viewModel.startSearch()
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = search.query,
            onValueChange = viewModel::setQuery,
            label = { Text(stringResource(R.string.search_label)) },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { start() }),
            modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
        )
        if (search.running) {
            Button(onClick = { viewModel.stopSearch() }, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.remote_search_stop)) }
        } else {
            Button(onClick = ::start, enabled = search.query.isNotBlank(), modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.action_search)) }
        }
        val folders = androidx.compose.ui.res.pluralStringResource(R.plurals.remote_search_folders, search.folders, search.folders)
        val status = when {
            search.running -> listOf(stringResource(R.string.search_running), folders).joinToString(" ")
            !search.finished -> stringResource(R.string.remote_search_hint)
            search.truncated -> stringResource(R.string.search_truncated, count)
            count == 0 -> listOf(stringResource(R.string.search_none), folders).joinToString(" ")
            else -> listOf(androidx.compose.ui.res.pluralStringResource(R.plurals.search_count, count, count), folders).joinToString(" ")
        }
        Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}

/**
 * Une ligne = un seul élément TalkBack : nom, type, taille, date (si le serveur les donne).
 * Actions : (Afficher dans le dossier), Télécharger, Ouvrir avec, Partager, Copier, Déplacer, Renommer, (Favoris),
 * Détails, Copier le chemin, Sélectionner, et en dernier Supprimer du serveur. En mode sélection, la ligne devient une case à cocher.
 */
@Composable
private fun EntryRow(entry: RemoteEntry, focusRequester: FocusRequester?, actions: EntryActions, selecting: Boolean, selected: Boolean, onToggle: () -> Unit) {
    val item = entry.asItem()
    val spoken = FileDescriptions.spoken(item) + actions.where?.let { ", " + stringResource(R.string.favorite_in, it) }.orEmpty()
    val openLabel = stringResource(R.string.action_open)
    val downloadLabel = stringResource(R.string.remote_download)
    val shareLabel = stringResource(R.string.action_share)
    val renameLabel = stringResource(R.string.action_rename)
    val detailsLabel = stringResource(R.string.action_details)
    val copyPathLabel = stringResource(R.string.action_copy_path)
    val deleteLabel = stringResource(R.string.remote_delete)
    val openWithLabel = stringResource(R.string.action_open_with)
    val selectLabel = stringResource(R.string.action_select)
    val checkLabel = stringResource(if (selected) R.string.toggle_unselect else R.string.toggle_select)
    val copyLabel = stringResource(R.string.action_copy)
    val moveLabel = stringResource(R.string.action_move)
    val favoriteLabel = stringResource(if (actions.isFavorite) R.string.action_remove_favorite else R.string.action_add_favorite)
    val revealLabel = stringResource(R.string.action_reveal)
    val menu = buildList {
        actions.reveal?.let { reveal -> add(RowAction(revealLabel) { reveal() }) }
        add(RowAction(downloadLabel) { actions.download() })
        actions.openWith?.let { openWith -> add(RowAction(openWithLabel) { openWith() }) }
        actions.share?.let { share -> add(RowAction(shareLabel) { share() }) }
        actions.copy?.let { copy -> add(RowAction(copyLabel) { copy() }) }
        actions.move?.let { move -> add(RowAction(moveLabel) { move() }) }
        add(RowAction(renameLabel) { actions.rename() })
        actions.favorite?.let { favorite -> add(RowAction(favoriteLabel) { favorite() }) }
        add(RowAction(detailsLabel) { actions.details() })
        add(RowAction(copyPathLabel) { actions.copyPath() })
        actions.select?.let { select -> add(RowAction(selectLabel) { select() }) }
        add(RowAction(deleteLabel) { actions.delete() })
    }
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester).focusable() else Modifier)
                .then(if (selecting && selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                .clickable(onClick = if (selecting) onToggle else actions.open)
                .clearAndSetSemantics {
                    contentDescription = spoken
                    if (selecting) {
                        role = androidx.compose.ui.semantics.Role.Checkbox
                        toggleableState = androidx.compose.ui.state.ToggleableState(selected)
                        onClick(label = checkLabel) { onToggle(); true }
                        return@clearAndSetSemantics
                    }
                    onClick(label = openLabel) { actions.open(); true }
                    customActions = menu.asCustomActions()
                }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (selecting) {
                // Décoratif : l'état est porté par la ligne (case à cocher pour TalkBack).
                androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = null)
            } else {
                Icon(painterResource(if (entry.isDirectory) R.drawable.ic_tab_explorer else itemIcon(entry.name, false)), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val detail = listOfNotNull(FileDescriptions.visibleDetail(item).ifEmpty { null }, actions.where).joinToString(" · ")
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!selecting) RowMenu(menu)
        }
        HorizontalDivider(Modifier.padding(start = 56.dp))
    }
}

/** Détails d'un élément distant : seules les informations connues du serveur sont lues. */
@Composable
private fun RemoteDetailsDialog(entry: RemoteEntry, serverName: String, onCopyPath: () -> Unit, onDismiss: () -> Unit) {
    val rows = buildList {
        add(DetailRow(stringResource(R.string.details_name), entry.name))
        add(DetailRow(stringResource(R.string.details_type), FileTypeDescriber.describe(entry.name, entry.isDirectory).replaceFirstChar { it.uppercase() }))
        if (!entry.isDirectory && entry.size >= 0) {
            add(DetailRow(stringResource(R.string.details_size), SizeFormatter.short(entry.size), "${SizeFormatter.spoken(entry.size)}, ${entry.size} octets"))
        }
        if (entry.lastModified > 0) add(DetailRow(stringResource(R.string.details_modified), DateFormatter.full(entry.lastModified)))
        add(DetailRow(stringResource(R.string.details_location), serverName))
        add(DetailRow(stringResource(R.string.details_path), entry.path))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                rows.forEach { DetailLine(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        dismissButton = { TextButton(onClick = onCopyPath) { Text(stringResource(R.string.action_copy_path)) } },
    )
}
