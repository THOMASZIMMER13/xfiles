package io.github.thomaszimmer13.xfiles.ui.files

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.a11y.FileDescriptions
import io.github.thomaszimmer13.xfiles.data.archive.isArchive
import io.github.thomaszimmer13.xfiles.data.media.MediaKinds
import io.github.thomaszimmer13.xfiles.data.ocr.OcrService
import io.github.thomaszimmer13.xfiles.data.open.FileOpener
import io.github.thomaszimmer13.xfiles.data.open.Shortcuts
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.components.FileLauncher
import io.github.thomaszimmer13.xfiles.ui.components.PasswordGateDialog
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.SelectionBar
import io.github.thomaszimmer13.xfiles.ui.components.SelectionExtra
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.rememberNotificationPermission
import io.github.thomaszimmer13.xfiles.ui.explorer.CompressDialog
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailsDialog
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.NameDialog
import io.github.thomaszimmer13.xfiles.ui.explorer.TrashConfirmDialog
import io.github.thomaszimmer13.xfiles.ui.player.AddToPlaylistDialog
import io.github.thomaszimmer13.xfiles.ui.tags.PendingTags
import java.io.File

/** Libellés des actions de ligne, lus une fois par écran. */
class FileActionLabels internal constructor(
    val reveal: String,
    val openWith: String,
    val share: String,
    val rename: String,
    val copy: String,
    val move: String,
    val duplicate: String,
    val ocr: String,
    val enqueue: String,
    val addPlaylist: String,
    val tags: String,
    val extract: String,
    val compress: String,
    val addFavorite: String,
    val removeFavorite: String,
    val shortcut: String,
    val select: String,
    val details: String,
    val trash: String,
)

@Composable
fun rememberFileActionLabels() = FileActionLabels(
    reveal = stringResource(R.string.action_reveal),
    openWith = stringResource(R.string.action_open_with),
    share = stringResource(R.string.action_share),
    rename = stringResource(R.string.action_rename),
    copy = stringResource(R.string.action_copy),
    move = stringResource(R.string.action_move),
    duplicate = stringResource(R.string.action_duplicate),
    ocr = stringResource(R.string.ocr_action),
    enqueue = stringResource(R.string.player_enqueue),
    addPlaylist = stringResource(R.string.player_add_to_playlist),
    tags = stringResource(R.string.tags_action),
    extract = stringResource(R.string.action_extract_beside),
    compress = stringResource(R.string.action_compress),
    addFavorite = stringResource(R.string.action_add_favorite),
    removeFavorite = stringResource(R.string.action_remove_favorite),
    shortcut = stringResource(R.string.action_add_shortcut),
    select = stringResource(R.string.action_select),
    details = stringResource(R.string.action_details),
    trash = stringResource(R.string.action_move_to_trash),
)

/**
 * Actions personnalisées TalkBack d'un fichier ou dossier, dans l'ordre de l'Explorer :
 * afficher dans le dossier, ouvrir avec, partager, renommer, copier, déplacer, dupliquer, (reconnaître le texte,
 * file de lecture, liste de lecture, informations d'un MP3, extraire), compresser, favori, (raccourci), [extras], sélectionner,
 * détails, et en dernier mettre à la corbeille.
 *
 * @param favorites null pour ne pas proposer l'action Favori (écran Favoris, qui a « Retirer des favoris »).
 * @param extras actions propres à l'écran, placées avant Sélectionner.
 */
fun fileRowActions(
    item: FileItem,
    labels: FileActionLabels,
    actions: FileActions,
    launcher: FileLauncher,
    onOpen: (String) -> Unit,
    onReveal: ((String) -> Unit)?,
    favorites: Set<String>?,
    withNotifications: (() -> Unit) -> Unit,
    addShortcut: (FileItem) -> Unit,
    extras: List<RowAction> = emptyList(),
): List<RowAction> = buildList {
    val file = !item.isDirectory
    onReveal?.let { reveal -> add(RowAction(labels.reveal) { reveal(item.path) }) }
    if (file) {
        add(RowAction(labels.openWith) { launcher.openWith(item.path, item.name) })
        add(RowAction(labels.share) { launcher.share(item.path, item.name) })
    }
    add(RowAction(labels.rename) { actions.askRename(item) })
    add(RowAction(labels.copy) { actions.putInClipboard(listOf(item), TransferMode.COPY) })
    add(RowAction(labels.move) { actions.putInClipboard(listOf(item), TransferMode.MOVE) })
    add(RowAction(labels.duplicate) { withNotifications { actions.duplicate(item) } })
    if (file && (OcrService.isImage(item.name) || item.name.endsWith(".pdf", ignoreCase = true))) {
        add(RowAction(labels.ocr) { onOpen(Routes.ocr(item.path)) })
    }
    if (file && MediaKinds.isMedia(item.name)) add(RowAction(labels.enqueue) { launcher.enqueue(listOf(item.path)) })
    if (file && MediaKinds.isAudio(item.name)) add(RowAction(labels.addPlaylist) { actions.askPlaylist(item) })
    if (file && PendingTags.canEdit(item.name)) add(RowAction(labels.tags) { onOpen(Routes.tags(actions.prepareTags(listOf(item)))) })
    if (file && isArchive(item.name)) add(RowAction(labels.extract) { withNotifications { actions.extract(item) } })
    add(RowAction(labels.compress) { actions.compress(listOf(item)) })
    if (favorites != null) {
        add(RowAction(if (item.path in favorites) labels.removeFavorite else labels.addFavorite) { actions.toggleFavorite(item) })
    }
    if (!file) add(RowAction(labels.shortcut) { addShortcut(item) })
    addAll(extras)
    add(RowAction(labels.select) { actions.startSelection(item) })
    add(RowAction(labels.details) { actions.showDetails(item) })
    add(RowAction(labels.trash) { actions.askTrash(item) })
}

/** Ce dont une ligne a besoin pour construire ses actions : à créer une fois par écran. */
class FileRowContext(
    val labels: FileActionLabels,
    val actions: FileActions,
    val launcher: FileLauncher,
    val onOpen: (String) -> Unit,
    val onReveal: ((String) -> Unit)?,
    val withNotifications: (() -> Unit) -> Unit,
    val addShortcut: (FileItem) -> Unit,
) {
    fun rowActions(item: FileItem, favorites: Set<String>?, extras: List<RowAction> = emptyList()) =
        fileRowActions(item, labels, actions, launcher, onOpen, onReveal, favorites, withNotifications, addShortcut, extras)
}

@Composable
fun rememberFileRowContext(
    actions: FileActions,
    launcher: FileLauncher,
    onOpen: (String) -> Unit,
    onReveal: ((String) -> Unit)?,
): FileRowContext {
    val context = LocalContext.current
    val labels = rememberFileActionLabels()
    val withNotifications = rememberNotificationPermission()
    val unsupported = stringResource(R.string.shortcut_unsupported)
    return FileRowContext(labels, actions, launcher, onOpen, onReveal, withNotifications) { item ->
        if (!Shortcuts.pinFolder(context, item.path, item.name)) actions.announcer.announce(unsupported)
    }
}

/**
 * Barre du haut en mode sélection : « Terminer la sélection » → titre
 * (« Sélection : 3 éléments sélectionnés, sur 12 éléments ») → Tout sélectionner.
 */
@Composable
fun SelectionTopBar(actions: FileActions, total: Int, titleFocus: FocusRequester?) {
    val state by actions.state.collectAsStateWithLifecycle()
    SelectionHeader(state.selected.size, total, { actions.endSelection(moveFocusToTitle = true) }, actions::toggleSelectAll, titleFocus)
}

/** Barre du haut en mode sélection, sans état : pour les listes qui ne passent pas par [FileActions] (corbeille, serveurs). */
@Composable
fun SelectionHeader(count: Int, total: Int, onEnd: () -> Unit, onToggleAll: () -> Unit, titleFocus: FocusRequester?) {
    val allSelected = total > 0 && count >= total
    XFilesTopBar(
        title = FileDescriptions.selectedCount(count).replaceFirstChar { it.uppercase() },
        spokenTitle = stringResource(R.string.selection_spoken, FileDescriptions.selectedCount(count), FileDescriptions.itemCount(total)),
        onBack = onEnd,
        backIcon = R.drawable.ic_close,
        backLabel = stringResource(R.string.action_end_selection),
        titleFocus = titleFocus,
        actions = {
            IconButton(onClick = onToggleAll) {
                Icon(
                    painterResource(R.drawable.ic_select_all),
                    contentDescription = stringResource(if (allSelected) R.string.action_unselect_all else R.string.action_select_all),
                )
            }
        },
    )
}

/** Barre d'actions de la sélection, en bas : Copier, Déplacer, Renommer, Partager, Compresser, Corbeille, [extras]. */
@Composable
fun FileSelectionBar(actions: FileActions, row: FileRowContext, extras: List<SelectionExtra> = emptyList()) {
    val state by actions.state.collectAsStateWithLifecycle()
    val foldersNotShared = stringResource(R.string.selection_share_folders)
    val tagsLabel = stringResource(R.string.tags_action)
    // Seulement des MP3 cochés : leurs informations se modifient ensemble.
    val chosen = actions.selectedItems()
    val tags = if (chosen.isEmpty() || chosen.any { it.isDirectory || !PendingTags.canEdit(it.name) }) emptyList()
    else listOf(SelectionExtra(R.drawable.ic_music, tagsLabel) { row.onOpen(Routes.tags(actions.prepareTags(actions.selectedItems()))) })
    SelectionBar(
        enabled = state.selected.isNotEmpty(),
        onCopy = { actions.putSelectionInClipboard(TransferMode.COPY) },
        onMove = { actions.putSelectionInClipboard(TransferMode.MOVE) },
        onCompress = actions::compressSelection,
        onRename = { actions.prepareBatchRename()?.let { row.onOpen(Routes.batchRename(it)) } },
        onShare = {
            val items = actions.selectedItems()
            if (items.any { it.isDirectory }) actions.announcer.announce(foldersNotShared)
            else row.launcher.shareMany(items.map { it.path to it.name })
        },
        onTrash = actions::askSelectionTrash,
        extras = tags + extras,
    )
}

/** Dialogues des actions : renommer, corbeille, détails, compresser, liste de lecture, mot de passe d'archive. */
@Composable
fun FileActionsDialogs(actions: FileActions) {
    val state by actions.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pathLabel = stringResource(R.string.details_path)
    val pathCopied = stringResource(R.string.path_copied)
    val passwordRequest by actions.passwordGate.request.collectAsStateWithLifecycle()

    state.renameItem?.let { item ->
        NameDialog(
            title = stringResource(R.string.rename_title, item.name),
            confirmLabel = stringResource(R.string.action_rename),
            initialName = item.name,
            keepExtension = !item.isDirectory,
            check = { actions.checkName(item, it) },
            onConfirm = { actions.rename(item, it) },
            onDismiss = actions::dismissRename,
        )
    }

    state.trashItem?.let { item ->
        TrashConfirmDialog(
            trashMessage = stringResource(R.string.confirm_trash_message, item.name),
            deleteMessage = stringResource(R.string.confirm_delete_message, item.name),
            onMoveToTrash = { actions.moveToTrash(item) },
            onDeleteForever = { actions.deleteForever(item) },
            onDismiss = actions::dismissTrash,
        )
    }

    if (state.confirmSelectionTrash && state.selected.isNotEmpty()) {
        val count = state.selected.size
        TrashConfirmDialog(
            trashMessage = pluralStringResource(R.plurals.confirm_trash_many, count, count),
            deleteMessage = pluralStringResource(R.plurals.confirm_delete_many, count, count),
            onMoveToTrash = actions::moveSelectionToTrash,
            onDeleteForever = actions::deleteSelectionForever,
            onDismiss = actions::dismissSelectionTrash,
        )
    }

    state.compressItems?.let { items ->
        CompressDialog(
            subject = if (items.size == 1) items[0].name else FileDescriptions.itemCount(items.size),
            suggestedName = remember(items) { actions.suggestedArchiveName(items) },
            onConfirm = { name, format, password -> actions.compressWith(name, format, password) },
            onDismiss = actions::dismissCompress,
        )
    }

    state.detailsItem?.let { item ->
        DetailsDialog(
            item = item,
            parentCrumbs = remember(item.path) { actions.parentCrumbs(item.path) },
            onCopyPath = {
                FileOpener.copyToClipboard(context, pathLabel, item.path)
                actions.dismissDetails()
                actions.announcer.announce(pathCopied)
            },
            onDismiss = actions::dismissDetails,
        )
    }

    state.playlistPath?.let { path ->
        val folder = File(path).parentFile
        if (folder != null) {
            AddToPlaylistDialog(
                paths = listOf(path),
                folder = folder,
                onDone = { message ->
                    actions.dismissPlaylist()
                    actions.announcer.announce(message)
                },
                onDismiss = actions::dismissPlaylist,
            )
        }
    }

    PasswordGateDialog(passwordRequest, onSubmit = actions.passwordGate::submit, onDismiss = actions.passwordGate::dismiss)
}

/**
 * Replace le focus TalkBack demandé par [actions] (voisin d'un élément retiré, élément renommé, titre).
 * @param indexOf position de la ligne de ce chemin dans la LazyColumn (en-têtes de section compris), -1 si absente.
 * @param onItem appelé avec le chemin qui doit porter [itemFocus] avant la demande de focus.
 */
@Composable
fun FileFocusEffect(
    actions: FileActions,
    listState: LazyListState,
    titleFocus: FocusRequester,
    itemFocus: FocusRequester,
    indexOf: (String) -> Int,
    onItem: (String) -> Unit,
    listKey: Any?,
) {
    val state by actions.state.collectAsStateWithLifecycle()
    val request = state.focusRequest
    LaunchedEffect(request, listKey) {
        when (request) {
            null -> return@LaunchedEffect
            FocusRequest.Title -> {
                withFrameNanos { }
                runCatching { titleFocus.requestFocus() }
            }
            is FocusRequest.Item -> {
                val index = indexOf(request.path)
                if (index < 0) {
                    // Pas encore dans la liste (elle se relit après un renommage) : on attend qu'elle change,
                    // ce qui relance cet effet. Toujours absent au bout de 2 s : focus sur le titre.
                    kotlinx.coroutines.delay(2_000)
                    runCatching { titleFocus.requestFocus() }
                } else {
                    onItem(request.path)
                    listState.scrollToItem(index)
                    withFrameNanos { }
                    withFrameNanos { }
                    runCatching { itemFocus.requestFocus() }
                }
            }
        }
        actions.consumeFocusRequest()
    }
}
