package io.github.thomaszimmer13.xfiles.ui.trash

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.trash.TrashEntry
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.message
import io.github.thomaszimmer13.xfiles.ui.explorer.neighborFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Élément de la corbeille, avec son dossier d'origine prêt à afficher (« Mémoire interne, Documents »). */
data class TrashItem(val entry: TrashEntry, val origin: List<String>) {
    /** Identifiant stable dans la liste (deux éléments peuvent porter le même nom). */
    val key: String get() = entry.storedPath
}

data class TrashUiState(
    val items: List<TrashItem> = emptyList(),
    val loading: Boolean = true,
    val focusRequest: FocusRequest? = null,
    /** Mode sélection (lot B) : un appui double coche ou décoche ; clés = [TrashItem.key]. */
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
)

class TrashViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as XFilesApplication).container
    private val trash = container.trash
    private val volumes = container.volumeRepository

    private val _state = MutableStateFlow(TrashUiState())
    val state: StateFlow<TrashUiState> = _state.asStateFlow()

    val announcer = Announcer(viewModelScope)

    init {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { trash.purgeExpired() } }
            refresh()
        }
    }

    /** Relit la corbeille (au retour dans l'app, une autre app a pu y toucher). */
    fun reload() {
        viewModelScope.launch { refresh() }
    }

    private suspend fun refresh() {
        val items = withContext(Dispatchers.IO) {
            val roots = volumes.volumeRoots()
            runCatching { trash.list() }.getOrDefault(emptyList()).map { entry ->
                val parent = File(entry.originalPath).parent.orEmpty()
                TrashItem(entry, Breadcrumbs.of(parent, roots).map { it.name })
            }
        }
        val present = items.mapTo(HashSet()) { it.key }
        _state.update { it.copy(items = items, loading = false, selected = it.selected intersect present) }
    }

    fun consumeFocusRequest() {
        _state.update { it.copy(focusRequest = null) }
    }

    fun restore(item: TrashItem) = act(item) {
        val restoredPath = trash.restore(item.entry)
        val app = getApplication<Application>()
        val restoredName = File(restoredPath).name
        val where = item.origin.lastOrNull().orEmpty()
        if (restoredName == item.entry.name) {
            app.getString(R.string.restored, item.entry.name, where)
        } else {
            app.getString(R.string.restored_renamed, item.entry.name, where, restoredName)
        }
    }

    fun deleteForever(item: TrashItem) = act(item) {
        trash.deleteForever(item.entry)
        getApplication<Application>().getString(R.string.deleted_forever, item.entry.name)
    }

    fun emptyTrash() {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val message = try {
                withContext(Dispatchers.IO) { trash.empty() }
                app.getString(R.string.trash_emptied)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                app.getString(R.string.trash_empty_failed)
            }
            refresh()
            _state.update { it.copy(focusRequest = FocusRequest.Title) }
            announcer.announce(message)
        }
    }

    // --- Sélection multiple (lot B) ---

    /** @param first élément coché d'emblée (action « Sélectionner ») ; null depuis la barre du haut. */
    fun startSelection(first: TrashItem? = null) {
        _state.update { it.copy(selecting = true, selected = setOfNotNull(first?.key), focusRequest = if (first == null) FocusRequest.Title else it.focusRequest) }
        if (first != null) {
            announcer.announce(getApplication<Application>().getString(R.string.selection_started_with, io.github.thomaszimmer13.xfiles.a11y.FileDescriptions.selectedCount(1)))
        }
    }

    fun endSelection(moveFocusToTitle: Boolean) {
        if (!_state.value.selecting) return
        _state.update { it.copy(selecting = false, selected = emptySet(), focusRequest = if (moveFocusToTitle) FocusRequest.Title else it.focusRequest) }
        announcer.announce(getApplication<Application>().getString(R.string.selection_ended))
    }

    fun toggleSelection(item: TrashItem) {
        _state.update { it.copy(selected = if (item.key in it.selected) it.selected - item.key else it.selected + item.key) }
        announceCount()
    }

    fun toggleSelectAll() {
        _state.update {
            val all = it.items.mapTo(HashSet()) { i -> i.key }
            it.copy(selected = if (it.selected.containsAll(all)) emptySet() else all)
        }
        announceCount()
    }

    private fun announceCount() = announcer.announce(
        io.github.thomaszimmer13.xfiles.a11y.FileDescriptions.selectedCount(_state.value.selected.size).replaceFirstChar { it.uppercase() } + ".",
    )

    fun restoreSelection() = runOnSelection(R.plurals.restored_many) { trash.restore(it.entry) }

    fun deleteSelectionForever() = runOnSelection(R.plurals.deleted_forever_many) { trash.deleteForever(it.entry) }

    /** Applique [operation] à chaque élément coché, puis un seul bilan et le focus sur le voisin. */
    private fun runOnSelection(doneMessage: Int, operation: (TrashItem) -> Unit) {
        val targets = _state.value.let { s -> s.items.filter { it.key in s.selected } }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val before = _state.value.items.map { it.key }
            val done = mutableSetOf<String>()
            withContext(Dispatchers.IO) {
                for (item in targets) {
                    try {
                        operation(item)
                        done += item.key
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Compté dans le bilan ; on continue avec les autres.
                    }
                }
            }
            refresh()
            _state.update {
                it.copy(selecting = false, selected = emptySet(), focusRequest = io.github.thomaszimmer13.xfiles.ui.explorer.focusAfterRemoval(before, done))
            }
            val failed = targets.size - done.size
            val res = getApplication<Application>().resources
            announcer.announce(
                buildList {
                    if (done.isNotEmpty()) add(res.getQuantityString(doneMessage, done.size, done.size))
                    if (failed > 0) add(res.getQuantityString(R.plurals.op_failures, failed, failed))
                }.joinToString(" "),
            )
        }
    }

    /** Exécute une opération sur un élément, puis relit la corbeille et place le focus sur son voisin. */
    private fun act(item: TrashItem, operation: () -> String) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            // En cas d'échec l'élément reste là : le focus y revient.
            var focus: FocusRequest = FocusRequest.Item(item.key)
            val message = try {
                val neighbor = neighborFocus(_state.value.items, item.key) { it.key }
                withContext(Dispatchers.IO) { operation() }.also { focus = neighbor }
            } catch (e: FileOperationException) {
                app.getString(e.reason.message(), item.entry.name)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                app.getString(R.string.op_failed, item.entry.name)
            }
            refresh()
            _state.update { it.copy(focusRequest = focus) }
            announcer.announce(message)
        }
    }
}
