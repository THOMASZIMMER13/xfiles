package io.github.thomaszimmer13.xfiles.ui.files

import android.app.Application
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.FileDescriptions
import io.github.thomaszimmer13.xfiles.data.archive.CreateFormat
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.ClipItem
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.domain.Crumb
import io.github.thomaszimmer13.xfiles.domain.NameCheck
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.PasswordGate
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.focusAfterRemoval
import io.github.thomaszimmer13.xfiles.ui.explorer.message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Liste de fichiers venus de plusieurs dossiers (Récents, Recherche, Favoris, Catégories) : ce que
 * [FileActions] doit savoir d'elle.
 */
interface FileListHost {
    /** Éléments affichés, dans l'ordre de la liste (pour le voisin à focaliser et « Tout sélectionner »). */
    fun displayed(): List<FileItem>

    /** Relit la liste après un changement (corbeille, renommage, fin d'une copie…). */
    suspend fun refresh()

    /** Un élément a changé de nom : la liste peut le remplacer sur place. Par défaut, [refresh]. */
    suspend fun onRenamed(oldPath: String, newPath: String) = refresh()

    /** Des éléments ont été mis à la corbeille ou supprimés (avant [refresh]). */
    suspend fun onRemoved(paths: Set<String>) {}
}

/** État des actions de fichier : sélection, focus à replacer et dialogue ouvert. */
data class FileActionsState(
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val favorites: Set<String> = emptySet(),
    val confirmTrash: Boolean = true,
    /** Où placer le focus TalkBack après un renommage ou une suppression. */
    val focusRequest: FocusRequest? = null,
    val renameItem: FileItem? = null,
    val trashItem: FileItem? = null,
    val detailsItem: FileItem? = null,
    val playlistPath: String? = null,
    val confirmSelectionTrash: Boolean = false,
    val compressItems: List<FileItem>? = null,
)

/**
 * Actions de l'Explorer pour des fichiers de dossiers différents : mêmes opérations, mêmes annonces,
 * même focus. Chaque opération agit dans le dossier qui contient l'élément.
 */
class FileActions(
    private val app: Application,
    private val scope: CoroutineScope,
    val announcer: Announcer,
    private val host: FileListHost,
) {
    private val container = (app as XFilesApplication).container
    private val fileSource = container.fileSource
    private val trash = container.trash
    private val clipboard = container.clipboard
    private val transfers = container.transfers
    private val preferences = container.preferences

    val passwordGate = PasswordGate(scope)

    private val _state = MutableStateFlow(FileActionsState())
    val state: StateFlow<FileActionsState> = _state.asStateFlow()

    /** Noms du dossier de l'élément à renommer, pour vérifier le nouveau nom sans relire le disque à chaque lettre. */
    private var siblings: List<String> = emptyList()

    init {
        scope.launch { preferences.confirmTrash.collect { v -> _state.update { it.copy(confirmTrash = v) } } }
        scope.launch { preferences.favoriteFolders.collect { paths -> _state.update { it.copy(favorites = paths.toSet()) } } }
        // Fin d'une copie, d'une compression, d'une extraction : la liste a pu changer.
        scope.launch { transfers.outcomes.collect { refreshSafely() } }
    }

    // --- Dialogues ---

    fun askRename(item: FileItem) {
        scope.launch {
            siblings = withContext(Dispatchers.IO) { File(item.path).parentFile?.list()?.toList().orEmpty() }
            _state.update { it.copy(renameItem = item) }
        }
    }

    fun checkName(item: FileItem, name: String): NameCheck = NameValidator.check(name, siblings, item.name)

    fun dismissRename() = _state.update { it.copy(renameItem = null) }

    fun askTrash(item: FileItem) {
        if (_state.value.confirmTrash) _state.update { it.copy(trashItem = item) } else moveToTrash(item)
    }

    fun dismissTrash() = _state.update { it.copy(trashItem = null) }

    fun showDetails(item: FileItem) = _state.update { it.copy(detailsItem = item) }

    fun dismissDetails() = _state.update { it.copy(detailsItem = null) }

    fun askPlaylist(item: FileItem) = _state.update { it.copy(playlistPath = item.path) }

    fun dismissPlaylist() = _state.update { it.copy(playlistPath = null) }

    /** Fil d'Ariane du dossier qui contient [path], pour le dialogue Détails. */
    fun parentCrumbs(path: String): List<Crumb> =
        Breadcrumbs.of(File(path).parent.orEmpty(), container.volumeRepository.volumeRoots())

    /** Pose ces MP3 pour l'écran « Informations » et quitte la sélection ; renvoie le numéro de la demande. */
    fun prepareTags(items: List<FileItem>): Int = container.pendingTags.set(items.map { it.path }).also { if (_state.value.selecting) endSelection(moveFocusToTitle = false) }

    fun consumeFocusRequest() = _state.update { it.copy(focusRequest = null) }

    // --- Actions sur un élément ---

    fun rename(item: FileItem, newName: String) {
        _state.update { it.copy(renameItem = null) }
        scope.launch {
            try {
                val renamed = fileSource.rename(item.path, newName)
                // Favoris, récents et positions suivent le nouveau nom (fichier ou dossier).
                preferences.onPathRenamed(item.path, renamed)
                host.onRenamed(item.path, renamed)
                _state.update { it.copy(focusRequest = FocusRequest.Item(renamed)) }
                announcer.announce(app.getString(R.string.renamed, newName))
            } catch (e: FileOperationException) {
                announcer.announce(app.getString(e.reason.message(), item.name))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                announcer.announce(app.getString(R.string.op_failed, item.name))
            }
        }
    }

    fun moveToTrash(item: FileItem) = removeOne(item, permanent = false)

    fun deleteForever(item: FileItem) = removeOne(item, permanent = true)

    private fun removeOne(item: FileItem, permanent: Boolean) {
        _state.update { it.copy(trashItem = null) }
        scope.launch {
            val before = host.displayed().map { it.path }
            try {
                withContext(Dispatchers.IO) { if (permanent) fileSource.delete(item.path) else trash.moveToTrash(item.path) }
                host.onRemoved(setOf(item.path))
                refreshSafely()
                _state.update { it.copy(focusRequest = focusAfterRemoval(before, setOf(item.path)), selected = it.selected - item.path) }
                announcer.announce(app.getString(if (permanent) R.string.deleted_forever else R.string.moved_to_trash, item.name))
            } catch (e: FileOperationException) {
                refreshSafely()
                announcer.announce(app.getString(e.reason.message(), item.name))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                announcer.announce(app.getString(R.string.op_failed, item.name))
            }
        }
    }

    fun toggleFavorite(item: FileItem) {
        scope.launch {
            val now = preferences.toggleFavorite(item.path)
            announcer.announce(app.getString(if (now) R.string.favorite_added else R.string.favorite_removed, item.name))
        }
    }

    /** Copier ou Déplacer : met les éléments dans le presse-papiers ; on colle ensuite dans un dossier de l'Explorer. */
    fun putInClipboard(items: List<FileItem>, mode: TransferMode) {
        if (items.isEmpty()) return
        clipboard.set(items.map { ClipItem(it.path, it.name, it.isDirectory) }, mode)
        _state.update { it.copy(selecting = false, selected = emptySet()) }
        val plural = if (mode == TransferMode.COPY) R.plurals.clipboard_copy_ready else R.plurals.clipboard_move_ready
        announcer.announce(app.resources.getQuantityString(plural, items.size, items.size, items.first().name))
    }

    /** « Dupliquer » : copie à côté de l'original (« Rapport 2.pdf »). */
    fun duplicate(item: FileItem) {
        val dir = File(item.path).parent ?: return
        startOrBusy { transfers.duplicate(listOf(ClipItem(item.path, item.name, item.isDirectory)), dir, File(dir).name) }
    }

    /** Extrait l'archive dans son propre dossier, mot de passe demandé si besoin. */
    fun extract(item: FileItem) {
        val dir = File(item.path).parent ?: return
        passwordGate.run(item.path, item.name) { password ->
            passwordGate.clear()
            startOrBusy { transfers.extract(item.path, null, dir, File(dir).name, password) }
        }
    }

    fun compress(items: List<FileItem>) {
        if (items.isEmpty()) return
        _state.update { it.copy(selecting = false, selected = emptySet(), compressItems = items) }
    }

    fun dismissCompress() = _state.update { it.copy(compressItems = null) }

    fun suggestedArchiveName(items: List<FileItem>): String = if (items.size == 1) {
        val item = items[0]
        if (item.isDirectory) item.name else item.name.substringBeforeLast('.').ifEmpty { item.name }
    } else {
        app.getString(R.string.archive_default_name)
    }

    /** L'archive est créée dans le dossier du premier élément. */
    fun compressWith(name: String, format: CreateFormat, password: String?) {
        val items = _state.value.compressItems ?: return
        val dir = File(items.first().path).parent ?: return
        _state.update { it.copy(compressItems = null) }
        startOrBusy { transfers.compress(items.map { it.path }, dir, File(dir).name, format, password, name) }
    }

    private fun startOrBusy(start: () -> Boolean) {
        if (!start()) announcer.announce(app.getString(R.string.transfer_busy))
    }

    // --- Sélection multiple ---

    /** @param first élément coché d'emblée (action « Sélectionner » d'une ligne) ; null depuis la barre du haut. */
    fun startSelection(first: FileItem? = null) {
        _state.update {
            it.copy(
                selecting = true,
                selected = setOfNotNull(first?.path),
                focusRequest = if (first == null) FocusRequest.Title else it.focusRequest,
            )
        }
        if (first != null) announcer.announce(app.getString(R.string.selection_started_with, FileDescriptions.selectedCount(1)))
    }

    fun endSelection(moveFocusToTitle: Boolean) {
        if (!_state.value.selecting) return
        _state.update {
            it.copy(selecting = false, selected = emptySet(), focusRequest = if (moveFocusToTitle) FocusRequest.Title else it.focusRequest)
        }
        announcer.announce(app.getString(R.string.selection_ended))
    }

    fun toggleSelection(item: FileItem) {
        _state.update { it.copy(selected = if (item.path in it.selected) it.selected - item.path else it.selected + item.path) }
        announceCount()
    }

    fun toggleSelectAll() {
        _state.update {
            val all = host.displayed().mapTo(HashSet()) { item -> item.path }
            it.copy(selected = if (it.selected.containsAll(all)) emptySet() else all)
        }
        announceCount()
    }

    private fun announceCount() =
        announcer.announce(FileDescriptions.selectedCount(_state.value.selected.size).replaceFirstChar { it.uppercase() } + ".")

    /** Éléments cochés, dans l'ordre de la liste et sans doublon. */
    fun selectedItems(): List<FileItem> {
        val selected = _state.value.selected
        return host.displayed().filter { it.path in selected }.distinctBy { it.path }
    }

    fun askSelectionTrash() {
        if (_state.value.selected.isEmpty()) return
        if (_state.value.confirmTrash) _state.update { it.copy(confirmSelectionTrash = true) } else moveSelectionToTrash()
    }

    fun dismissSelectionTrash() = _state.update { it.copy(confirmSelectionTrash = false) }

    fun moveSelectionToTrash() = removeSelection(permanent = false)

    fun deleteSelectionForever() = removeSelection(permanent = true)

    private fun removeSelection(permanent: Boolean) {
        val targets = selectedItems()
        _state.update { it.copy(confirmSelectionTrash = false) }
        if (targets.isEmpty()) return
        scope.launch {
            val before = host.displayed().map { it.path }
            val done = mutableSetOf<String>()
            withContext(Dispatchers.IO) {
                for (item in targets) {
                    try {
                        if (permanent) fileSource.delete(item.path) else trash.moveToTrash(item.path)
                        done += item.path
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Compté dans le bilan ; on continue avec les autres.
                    }
                }
            }
            if (done.isNotEmpty()) host.onRemoved(done)
            refreshSafely()
            _state.update { it.copy(selecting = false, selected = emptySet(), focusRequest = focusAfterRemoval(before, done)) }
            val failed = targets.size - done.size
            val res = app.resources
            announcer.announce(
                buildList {
                    if (done.isNotEmpty()) add(res.getQuantityString(if (permanent) R.plurals.deleted_forever_many else R.plurals.moved_to_trash_many, done.size, done.size))
                    if (failed > 0) add(res.getQuantityString(R.plurals.op_failures, failed, failed))
                }.joinToString(" "),
            )
        }
    }

    fun putSelectionInClipboard(mode: TransferMode) = putInClipboard(selectedItems(), mode)

    fun compressSelection() = compress(selectedItems())

    /**
     * Renommage par lot : il travaille dans un seul dossier. Renvoie le numéro de la demande, ou null
     * (annoncé) si la sélection mélange plusieurs dossiers.
     */
    fun prepareBatchRename(): Int? {
        val items = selectedItems()
        if (items.isEmpty()) return null
        if (items.map { File(it.path).parent }.distinct().size > 1) {
            announcer.announce(app.getString(R.string.batch_rename_same_folder))
            return null
        }
        val sources = items.map { io.github.thomaszimmer13.xfiles.data.rename.RenameSource(it.path, it.name, it.lastModified, it.isDirectory) }
        val generation = container.pendingRename.set(sources)
        endSelection(moveFocusToTitle = false)
        return generation
    }

    /**
     * Applique une opération propre à l'écran (« Retirer des récents ») à la sélection, puis quitte le mode
     * sélection en replaçant le focus sur le voisin du premier élément retiré.
     */
    fun runOnSelection(operation: suspend (List<FileItem>) -> Unit) {
        val targets = selectedItems()
        if (targets.isEmpty()) return
        scope.launch {
            val before = host.displayed().map { it.path }
            operation(targets)
            refreshSafely()
            _state.update {
                it.copy(selecting = false, selected = emptySet(), focusRequest = focusAfterRemoval(before, targets.mapTo(HashSet()) { t -> t.path }))
            }
        }
    }

    /** Après le retrait d'un élément par une action propre à l'écran : focus sur son voisin. */
    fun focusAfter(before: List<String>, removed: Set<String>) =
        _state.update { it.copy(focusRequest = focusAfterRemoval(before, removed)) }

    private suspend fun refreshSafely() {
        try {
            host.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Liste laissée telle quelle.
        }
        // Les éléments disparus ne restent pas cochés.
        val present = host.displayed().mapTo(HashSet()) { it.path }
        _state.update { it.copy(selected = it.selected intersect present) }
    }
}
