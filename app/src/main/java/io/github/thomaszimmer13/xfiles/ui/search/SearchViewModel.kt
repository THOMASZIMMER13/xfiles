package io.github.thomaszimmer13.xfiles.ui.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.source.fileItemOf
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import io.github.thomaszimmer13.xfiles.data.document.TextSearch
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.domain.Breadcrumbs
import io.github.thomaszimmer13.xfiles.domain.NameMatcher
import io.github.thomaszimmer13.xfiles.domain.SearchFilters
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.files.FileActions
import io.github.thomaszimmer13.xfiles.ui.files.FileListHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/** Résultat de recherche : l'élément et les dossiers qui le contiennent (« Mémoire interne, Documents »). */
/** [excerpt] : passage du texte où la recherche a été trouvée, quand le nom ne suffisait pas. */
data class SearchResult(val item: FileItem, val parents: List<String>, val excerpt: String? = null)

data class SearchUiState(
    val query: String = "",
    val searching: Boolean = false,
    /** Null tant qu'aucune recherche n'a abouti. */
    val results: List<SearchResult>? = null,
    val truncated: Boolean = false,
    val filters: SearchFilters = SearchFilters(),
)

/** Recherche par nom, et si on le demande dans le texte, dans un dossier et ses sous-dossiers (ou dans tous les emplacements). */
class SearchViewModel(application: Application) : AndroidViewModel(application), FileListHost {

    private val container = (application as XFilesApplication).container
    private val volumes = container.volumeRepository
    private val preferences = container.preferences

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)

    /** Actions de l'Explorer sur les résultats (corbeille, sélection, renommer…). */
    val actions = FileActions(application, viewModelScope, announcer, this)

    override fun displayed(): List<FileItem> = _state.value.results.orEmpty().map { it.item }

    /** Après une opération : les résultats disparus sont retirés, les autres relus (taille, date). */
    override suspend fun refresh() {
        val current = _state.value.results ?: return
        val showHidden = preferences.sortOptions.first().showHidden
        val updated = withContext(Dispatchers.IO) {
            current.mapNotNull { r -> File(r.item.path).takeIf { it.exists() }?.let { r.copy(item = fileItemOf(it, showHidden)) } }
        }
        _state.update { it.copy(results = updated) }
    }

    /** Un résultat renommé reste à sa place, sous son nouveau nom. */
    override suspend fun onRenamed(oldPath: String, newPath: String) {
        val showHidden = preferences.sortOptions.first().showHidden
        val renamed = withContext(Dispatchers.IO) { fileItemOf(File(newPath), showHidden) }
        _state.update { s -> s.copy(results = s.results?.map { if (it.item.path == oldPath) it.copy(item = renamed) else it }) }
        refresh()
    }

    private val pdf by lazy { io.github.thomaszimmer13.xfiles.data.document.PdfText(application) }
    private var scope: String? = null
    private var job: Job? = null

    fun setScope(newScope: String?) {
        if (newScope == scope && _state.value.query.isNotEmpty()) return
        scope = newScope
        job?.cancel()
        _state.value = SearchUiState()
    }

    /**
     * Nouvelle saisie : la recherche part après une courte pause de frappe, et son résultat est annoncé
     * une seule fois (« 12 résultats »), pas à chaque lettre.
     */
    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        start(if (_state.value.filters.content) CONTENT_DEBOUNCE_MS else DEBOUNCE_MS)
    }

    fun setFilters(filters: SearchFilters) {
        if (filters == _state.value.filters) return
        _state.update { it.copy(filters = filters) }
        start(0)
    }

    /** Arrête la recherche ; ce qui est déjà trouvé reste. */
    fun stop() {
        if (!_state.value.searching) return
        job?.cancel()
        _state.update { it.copy(searching = false, results = it.results.orEmpty()) }
        announceResults()
    }

    private fun start(delayMs: Long) {
        job?.cancel()
        val s = _state.value
        val matcher = NameMatcher(s.query)
        if (matcher.isEmpty && !s.filters.narrows) {
            _state.update { it.copy(searching = false, results = null, truncated = false) }
            return
        }
        job = viewModelScope.launch {
            delay(delayMs)
            _state.update { it.copy(searching = true, results = null, truncated = false) }
            val showHidden = preferences.sortOptions.first().showHidden
            val truncated = withContext(Dispatchers.IO) { search(matcher, s, showHidden) }
            _state.update { it.copy(searching = false, results = it.results.orEmpty(), truncated = truncated) }
            announceResults()
        }
    }

    private fun announceResults() {
        val s = _state.value
        val res = getApplication<Application>().resources
        val count = s.results.orEmpty().size
        announcer.announce(
            when {
                s.truncated -> res.getString(R.string.search_truncated, MAX_RESULTS)
                count == 0 -> res.getString(R.string.search_none)
                else -> res.getQuantityString(R.plurals.search_count, count, count)
            },
        )
    }

    /** Les résultats s'ajoutent à la liste par paquets, toujours à la fin : le focus ne bouge pas. Vrai s'il y en a trop. */
    private suspend fun search(matcher: NameMatcher, s: SearchUiState, showHidden: Boolean): Boolean {
        val filters = s.filters
        val text = TextSearch(s.query, pdf = { pdf.read(it) }).takeIf { filters.content && it.isUseful }
        val roots = volumes.volumeRoots()
        val starts = scope?.let { listOf(File(it)) } ?: roots.map { File(it.second) }
        val results = mutableListOf<SearchResult>()
        var published = 0L
        fun publish() {
            val now = System.currentTimeMillis()
            if (now - published < PUBLISH_MS) return
            published = now
            val copy = results.toList()
            if (copy.isNotEmpty()) _state.update { it.copy(results = copy) }
        }
        for (start in starts) {
            // Audit F-05 : les liens symboliques ne sont jamais suivis (boucles sur le stockage externe).
            val walk = start.walkTopDown().onEnter { dir ->
                dir == start || (!java.nio.file.Files.isSymbolicLink(dir.toPath()) && dir.name != LocalTrash.DIR_NAME && !LocalTransfer.isReplaceTemp(dir.name) && (showHidden || !dir.name.startsWith(".")))
            }
            for (file in walk) {
                coroutineContext.ensureActive()
                if (file == start || file.name == LocalTrash.DIR_NAME) continue
                // Éléments temporaires d'un remplacement en cours : jamais proposés, même cachés affichés.
                if (LocalTransfer.isReplaceTemp(file.name)) continue
                if (!showHidden && file.name.startsWith(".")) continue
                val isDirectory = file.isDirectory
                if (!filters.accepts(file.name, isDirectory, file::length, file::lastModified)) continue
                val named = matcher.matches(file.name)
                val excerpt = if (named || isDirectory || text == null) null else runInterruptible { text.find(file) }
                if (named || excerpt != null) {
                    val parents = Breadcrumbs.of(file.parent.orEmpty(), roots).map { it.name }
                    results += SearchResult(fileItemOf(file, showHidden), parents, excerpt)
                }
                val full = results.size >= MAX_RESULTS
                if (full) published = 0
                publish()
                if (full) return true
            }
        }
        published = 0
        publish()
        return false
    }

    companion object {
        private const val DEBOUNCE_MS = 400L

        /** Lire le contenu des fichiers est long : on attend que la phrase soit tapée. */
        private const val CONTENT_DEBOUNCE_MS = 1200L
        private const val PUBLISH_MS = 500L
        private const val MAX_RESULTS = 300

        /** Sans majuscules ni accents : « éte » trouve « Été 2024 ». */
        fun normalize(text: String): String = NameMatcher.normalize(text)
    }
}
