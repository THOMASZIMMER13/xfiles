package io.github.thomaszimmer13.xfiles.ui.remote

import android.app.Application
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.HostKeyException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.prefs.FolderSort
import io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository
import io.github.thomaszimmer13.xfiles.data.prefs.RemoteFavorite
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.vault.Vaults
import io.github.thomaszimmer13.xfiles.domain.FileSorter
import io.github.thomaszimmer13.xfiles.domain.NameMatcher
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import io.github.thomaszimmer13.xfiles.ui.explorer.label
import io.github.thomaszimmer13.xfiles.ui.explorer.orderLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.neighborFocus
import io.github.thomaszimmer13.xfiles.data.transfer.ClipItem
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class RemoteFolderUiState(
    val server: RemoteServer? = null,
    val path: String = "/",
    val entries: List<RemoteEntry> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    /** Clé SFTP à accepter (première connexion) ou changée (danger). */
    val hostKey: HostKeyException? = null,
    /** Fichier téléchargé dans le cache, à ouvrir. */
    val opened: File? = null,
    /** Coffre fermé : mot de passe (ou empreinte) à donner. */
    val locked: Boolean = false,
    val unlocking: Boolean = false,
    /** Coffre tout juste ouvert : sceller son mot de passe par l'empreinte (fenêtre à afficher). */
    val sealRequest: Boolean = false,
    /** Où placer le focus TalkBack après une création, un renommage ou une suppression (audit M-06). */
    val focusRequest: FocusRequest? = null,
    /** Mode sélection : un appui double coche ou décoche (lot B). */
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    /** Fichier copié dans le cache, à proposer à « Ouvrir avec ». */
    val openingWith: File? = null,
    /** Fichiers de la sélection copiés dans le cache, à partager ensemble. */
    val sharingMany: List<File>? = null,
    /** Fichier téléchargé dans le cache, à partager. */
    val sharing: File? = null,
    /** Tri de ce dossier. */
    val folderSort: FolderSort = FolderSort(SortOptions(), own = false, general = SortOptions()),
    /** Ce dossier est dans les Favoris. */
    val isFavorite: Boolean = false,
    /** Écran de recherche : [entries] contient les résultats ; null dans un dossier. */
    val search: RemoteSearch? = null,
) {
    /** Un coffre ne laisse aucun nom de dossier dans les réglages : ni favori, ni tri à lui. */
    val canRemember: Boolean get() = server != null && server.protocol != Protocol.VAULT
}

/** Recherche dans un dossier distant et ses sous-dossiers. */
data class RemoteSearch(
    val query: String = "",
    val running: Boolean = false,
    /** Une recherche est arrivée au bout, ou a été arrêtée. */
    val finished: Boolean = false,
    val folders: Int = 0,
    val truncated: Boolean = false,
    /** Sous-dossiers que le serveur a refusé de montrer. */
    val unreadable: Int = 0,
)

class RemoteFolderViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val sessions = container.remote
    private val store = container.servers
    private val _state = MutableStateFlow(RemoteFolderUiState())
    val state: StateFlow<RemoteFolderUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)
    private val transfers = container.transfers


    private fun text(id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)

    private val vaults = container.vaults
    private var pendingSeal: String? = null

    init {
        // Coffre refermé (délai, verrouillage) pendant que l'écran est ouvert.
        viewModelScope.launch {
            container.vaultKeys.open.collect { open ->
                val server = _state.value.server ?: return@collect
                if (server.protocol == Protocol.VAULT && server.id !in open && !_state.value.locked && !_state.value.unlocking) {
                    stopOwnTransfer()
                    _state.update { it.copy(locked = true, entries = emptyList(), loading = false, error = null) }
                }
            }
        }
    }

    /** @param search écran de recherche sous [path] : rien n'est demandé au serveur avant [startSearch]. */
    fun load(serverId: String, path: String, search: Boolean = false) {
        viewModelScope.launch {
            if (search) _state.update { it.copy(search = RemoteSearch()) }
            if (store.servers.value.isEmpty()) store.load()
            val server = store.get(serverId)
            if (server == null) {
                _state.update { it.copy(loading = false, error = text(R.string.remote_server_missing)) }
                return@launch
            }
            _state.update { it.copy(server = server, path = path) }
            viewModelScope.launch { followPreferences(server.id, path) }
            if (server.protocol == Protocol.VAULT && !vaults.isOpen(server.id)) {
                _state.update { it.copy(locked = true, loading = false) }
                return@launch
            }
            refresh()
        }
    }

    /** Tri et favori de ce dossier, suivis tant que l'écran existe. */
    private suspend fun followPreferences(serverId: String, path: String) = kotlinx.coroutines.coroutineScope {
        launch {
            container.preferences.remoteFavorites.collect { list ->
                _state.update { it.copy(isFavorite = RemoteFavorite(serverId, path) in list) }
            }
        }
        launch {
            container.preferences.sortFor(sortKey(_state.value)).collect { sort ->
                val previous = _state.value.folderSort
                _state.update { it.copy(folderSort = sort, entries = if (sort.options == previous.options || it.search != null) it.entries else sortEntries(it.entries, sort.options)) }
                if (previous.options.showHidden != sort.options.showHidden) refreshQuietly()
            }
        }
    }

    /** Un coffre suit toujours le tri général : cette clé n'existe jamais dans les réglages. */
    private fun sortKey(s: RemoteFolderUiState): String =
        if (s.canRemember) PreferencesRepository.remoteFolder(s.server!!.id, s.path) else ""

    private fun sortEntries(entries: List<RemoteEntry>, options: SortOptions): List<RemoteEntry> {
        val byPath = entries.associateBy { it.path }
        return FileSorter.sort(entries.map { it.asItem() }, options).mapNotNull { byPath[it.path] }
    }

    fun applySort(options: SortOptions, onlyHere: Boolean) {
        viewModelScope.launch {
            container.preferences.setSortFor(sortKey(_state.value), options, onlyHere && _state.value.canRemember)
            announcer.announce(
                listOfNotNull(
                    text(R.string.sort_applied, text(options.key.label()).lowercase(), text(orderLabel(options)).replaceFirstChar { it.lowercase() }),
                    if (onlyHere) text(R.string.sort_applied_here) else null,
                ).joinToString(" "),
            )
        }
    }

    /** Ajoute ou retire des Favoris le dossier [path] (celui affiché, ou une ligne). */
    fun toggleFavorite(path: String) {
        val s = _state.value
        val server = s.server ?: return
        if (!s.canRemember) return
        viewModelScope.launch {
            val added = container.preferences.toggleRemoteFavorite(RemoteFavorite(server.id, path))
            val name = if (path == "/") server.name else RemoteClient.nameOf(path)
            announcer.announce(text(if (added) R.string.favorite_added else R.string.favorite_removed, name))
        }
    }

    // --- Recherche ---

    private var searchJob: kotlinx.coroutines.Job? = null

    fun setQuery(query: String) = _state.update { it.copy(search = it.search?.copy(query = query)) }

    /**
     * Cherche dans ce dossier et ses sous-dossiers, un dossier à la fois : la connexion reste disponible entre deux,
     * et on peut arrêter à tout moment. Les résultats apparaissent au fur et à mesure ; seul le bilan est annoncé.
     */
    fun startSearch() {
        val server = _state.value.server ?: return
        val query = _state.value.search?.query.orEmpty()
        val matcher = NameMatcher(query)
        if (matcher.isEmpty) return
        searchJob?.cancel()
        _state.update { it.copy(entries = emptyList(), error = null, selecting = false, selected = emptySet(), search = RemoteSearch(query, running = true)) }
        searchJob = viewModelScope.launch {
            val showHidden = container.preferences.sortOptions.first().showHidden
            val folders = ArrayDeque(listOf(_state.value.path))
            var visited = 0
            var unreadable = 0
            var truncated = false
            try {
                while (folders.isNotEmpty() && !truncated) {
                    val folder = folders.removeFirst()
                    val children = try {
                        sessions.use(server) { it.list(folder) }
                    } catch (e: RemoteException) {
                        // Un sous-dossier interdit n'arrête pas la recherche ; un serveur perdu, si.
                        if (visited == 0 || e.reason !in setOf(RemoteException.Reason.DENIED, RemoteException.Reason.NOT_FOUND)) throw e
                        unreadable++
                        emptyList()
                    }.filter { (showHidden || !it.name.startsWith(".")) && it.name != Vaults.WITNESS_NAME }
                    visited++
                    folders += children.filter { it.isDirectory }.map { it.path }
                    val found = children.filter { matcher.matches(it.name) }
                    _state.update { s ->
                        val all = s.entries + found
                        truncated = all.size > MAX_RESULTS
                        s.copy(entries = all.take(MAX_RESULTS), search = s.search?.copy(folders = visited, truncated = truncated, unreadable = unreadable))
                    }
                }
                finishSearch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = errorText(e)
                _state.update { it.copy(error = message, search = it.search?.copy(running = false, finished = true)) }
                announcer.announce(message)
            }
        }
    }

    /** Arrête la recherche ; les résultats déjà trouvés restent. [quiet] : on a quitté l'écran, rien à annoncer. */
    fun stopSearch(quiet: Boolean = false) {
        if (_state.value.search?.running != true) return
        searchJob?.cancel()
        finishSearch(quiet)
    }

    private fun finishSearch(quiet: Boolean = false) {
        _state.update { it.copy(search = it.search?.copy(running = false, finished = true)) }
        if (quiet) return
        val s = _state.value
        val res = getApplication<Application>().resources
        announcer.announce(
            listOfNotNull(
                when {
                    s.search?.truncated == true -> text(R.string.search_truncated, MAX_RESULTS)
                    s.entries.isEmpty() -> text(R.string.search_none)
                    else -> res.getQuantityString(R.plurals.search_count, s.entries.size, s.entries.size)
                },
                s.search?.unreadable?.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.remote_search_unreadable, it, it) },
            ).joinToString(" "),
        )
    }

    /** Après un changement : le dossier est relu ; des résultats de recherche sont seulement corrigés par [patch]. */
    private suspend fun afterChange(patch: (List<RemoteEntry>) -> List<RemoteEntry>): Boolean {
        if (_state.value.search == null) return reload()
        _state.update { it.copy(entries = patch(it.entries)) }
        return true
    }

    /** Ouvre le coffre ; [rememberBio] : proposer ensuite l'empreinte pour la prochaine fois. */
    fun unlock(password: String, rememberBio: Boolean) {
        val server = _state.value.server ?: return
        if (password.isEmpty() || _state.value.unlocking) return
        _state.update { it.copy(unlocking = true) }
        announcer.announce(text(R.string.vault_unlocking))
        viewModelScope.launch {
            try {
                if (vaults.unlock(server, password)) {
                    container.feedback.success()
                    _state.update { it.copy(locked = false, unlocking = false) }
                    announcer.announce(text(R.string.vault_unlocked, server.name))
                    if (rememberBio) {
                        pendingSeal = password
                        _state.update { it.copy(sealRequest = true) }
                    }
                    refresh()
                } else {
                    container.feedback.failure()
                    _state.update { it.copy(unlocking = false) }
                    announcer.announce(text(R.string.vault_wrong_password))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                container.feedback.failure()
                _state.update { it.copy(unlocking = false) }
                announcer.announce(errorText(e))
            }
        }
    }

    /** Empreinte acceptée : le mot de passe scellé est relu, puis le coffre ouvert. */
    fun unlockWithBio(cipher: javax.crypto.Cipher) {
        val server = _state.value.server ?: return
        val password = vaults.openSeal(server, cipher) ?: return announcer.announce(text(R.string.vault_bio_lost))
        unlock(password, false)
    }

    /** Empreintes du téléphone changées : le mot de passe scellé est perdu, on l'oublie. */
    fun bioInvalidated() {
        val server = _state.value.server ?: return
        viewModelScope.launch {
            val updated = vaults.forgetSeal(server)
            _state.update { it.copy(server = updated) }
            announcer.announce(text(R.string.vault_bio_lost))
        }
    }

    fun sealCipher(): javax.crypto.Cipher? = _state.value.server?.let { runCatching { vaults.sealCipher(it.id) }.getOrNull() }

    fun saveSeal(cipher: javax.crypto.Cipher?) {
        val server = _state.value.server
        val password = pendingSeal
        pendingSeal = null
        _state.update { it.copy(sealRequest = false) }
        if (server == null || password == null || cipher == null) return
        viewModelScope.launch {
            runCatching { vaults.saveSeal(server, cipher, password) }
                .onSuccess { updated ->
                    _state.update { it.copy(server = updated) }
                    announcer.announce(text(R.string.vault_bio_on))
                }
                .onFailure { announcer.announce(text(R.string.vault_bio_failed)) }
        }
    }

    fun lockVault() {
        val server = _state.value.server ?: return
        stopOwnTransfer()
        viewModelScope.launch {
            // Fichiers modifiés dans une autre app : renvoyés dans le coffre avant que leurs copies soient effacées.
            if (!container.saveVaultEdits(server.id)) return@launch announcer.announce(text(R.string.vault_edits_unsaved, server.name))
            vaults.lock(server.id)
            _state.update { it.copy(locked = true, entries = emptyList()) }
            announcer.announce(text(R.string.vault_locked_now, server.name))
        }
    }

    fun refresh() {
        if (_state.value.search != null) {
            _state.update { it.copy(loading = false) }
            return startSearch()
        }
        viewModelScope.launch { reload() }
    }

    /** Retour sur un dossier déjà affiché : relu en silence, sans perdre le focus ni annoncer une panne. */
    fun refreshQuietly() {
        val s = _state.value
        if (s.locked || s.loading || s.server == null || s.search != null) return
        viewModelScope.launch { reload(quiet = true) }
    }

    /** Relit le dossier ; vrai si la liste a pu être chargée. */
    private suspend fun reload(quiet: Boolean = false): Boolean {
        val server = _state.value.server ?: return false
        val path = _state.value.path
        if (!quiet) _state.update { it.copy(loading = true, error = null) }
        return run {
            try {
                // Même réglage « fichiers cachés » que dans l'Explorer ; le témoin d'un coffre reste caché.
                val sort = container.preferences.sortFor(sortKey(_state.value)).first()
                val entries = sessions.use(server) { it.list(path) }
                    .filter { (sort.options.showHidden || !it.name.startsWith(".")) && it.name != Vaults.WITNESS_NAME }
                val sorted = withContext(Dispatchers.Default) { sortEntries(entries, sort.options) }
                _state.update { it.copy(loading = false, entries = sorted, folderSort = sort) }
                true
            } catch (e: HostKeyException) {
                _state.update { it.copy(loading = false, hostKey = e) }
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (quiet) return false
                val message = errorText(e)
                _state.update { it.copy(loading = false, error = message) }
                announcer.announce(message)
                false
            }
        }
    }

    fun consumeFocusRequest() = _state.update { it.copy(focusRequest = null) }

    /** Clé SFTP acceptée : enregistrée avec le serveur, puis connexion. */
    fun trustHostKey() {
        val key = _state.value.hostKey ?: return
        val server = _state.value.server ?: return
        viewModelScope.launch {
            val updated = server.copy(hostKey = key.fingerprint)
            store.save(updated)
            sessions.forget(server.id)
            _state.update { it.copy(server = updated, hostKey = null) }
            refresh()
        }
    }

    fun rejectHostKey() = _state.update { it.copy(hostKey = null, loading = false, error = text(R.string.remote_host_key_rejected)) }

    private enum class Use { OPEN, SHARE, OPEN_WITH }

    /** Fichier : copié dans le cache (réutilisé s'il n'a pas changé), puis ouvert. */
    fun open(entry: RemoteEntry) = cached(entry, Use.OPEN)

    /** Fichier : copié dans le cache, puis proposé au menu Partager d'Android. */
    fun share(entry: RemoteEntry) = cached(entry, Use.SHARE)

    /** Fichier : copié dans le cache, puis proposé au choix « Ouvrir avec » (lot B). */
    fun openWith(entry: RemoteEntry) = cached(entry, Use.OPEN_WITH)

    /** Copie locale de [entry] dans le cache de ce serveur, ou null si son nom est piégé (C-01). */
    private fun cacheFile(server: RemoteServer, entry: RemoteEntry): File? {
        val root = File(getApplication<Application>().cacheDir, "remote/${server.id}")
        val target = File(root, entry.path.trimStart('/'))
        return target.takeIf { RemoteClient.inside(root, it) && it != root }
    }

    private fun upToDate(target: File, entry: RemoteEntry) =
        target.exists() && target.length() == entry.size && (entry.lastModified == 0L || target.lastModified() == entry.lastModified)

    private fun fetchToCache(c: RemoteClient, entry: RemoteEntry, target: File, onProgress: (Long, Long) -> Unit) {
        target.parentFile?.mkdirs()
        val tmp = File(target.path + ".part")
        try {
            c.downloadFile(entry.path, tmp) { done, total -> onProgress(done, if (total > 0) total else entry.size) }
            if (!tmp.renameTo(target)) throw RemoteException(RemoteException.Reason.DENIED, target.path)
        } finally {
            tmp.delete()
        }
        if (entry.lastModified > 0) target.setLastModified(entry.lastModified)
    }

    private fun cached(entry: RemoteEntry, use: Use) {
        val server = _state.value.server ?: return
        if (entry.isDirectory) return
        val ready: (File) -> Unit = { f ->
            _state.update {
                when (use) {
                    Use.OPEN -> it.copy(opened = f)
                    Use.SHARE -> it.copy(sharing = f)
                    Use.OPEN_WITH -> it.copy(openingWith = f)
                }
            }
        }
        val target = cacheFile(server, entry) ?: return announcer.announce(text(R.string.remote_error_protocol))
        // Copie modifiée ailleurs et pas encore renvoyée : c'est elle qu'on rouvre, sans l'écraser.
        if (container.edited.isChanged(target)) {
            ready(target)
            return
        }
        // Une autre app peut la modifier : surveillée pour proposer de la renvoyer.
        val watched: (File) -> Unit = { f ->
            if (use != Use.SHARE) container.edited.watch(f, server.id, entry)
            ready(f)
        }
        if (upToDate(target, entry)) {
            watched(target)
            return
        }
        transfer(text(R.string.remote_opening, entry.name), listOf(use, server.id, entry.path)) { onProgress ->
            sessions.use(server) { c -> fetchToCache(c, entry, target, onProgress) }
            watched(target)
            null
        }
    }

    fun consumeOpened() = _state.update { it.copy(opened = null) }

    fun consumeSharing() = _state.update { it.copy(sharing = null) }

    fun consumeOpeningWith() = _state.update { it.copy(openingWith = null) }

    fun consumeSharingMany() = _state.update { it.copy(sharingMany = null) }

    // --- Sélection multiple (lot B) ---

    /** @param first élément coché d'emblée (action « Sélectionner ») ; null depuis la barre du haut. */
    fun startSelection(first: RemoteEntry? = null) {
        _state.update {
            it.copy(selecting = true, selected = setOfNotNull(first?.path), focusRequest = if (first == null) FocusRequest.Title else it.focusRequest)
        }
        if (first != null) announcer.announce(text(R.string.selection_started_with, io.github.thomaszimmer13.xfiles.a11y.FileDescriptions.selectedCount(1)))
    }

    fun endSelection(moveFocusToTitle: Boolean) {
        if (!_state.value.selecting) return
        _state.update { it.copy(selecting = false, selected = emptySet(), focusRequest = if (moveFocusToTitle) FocusRequest.Title else it.focusRequest) }
        announcer.announce(text(R.string.selection_ended))
    }

    fun toggleSelection(entry: RemoteEntry) {
        _state.update { it.copy(selected = if (entry.path in it.selected) it.selected - entry.path else it.selected + entry.path) }
        announceCount()
    }

    fun toggleSelectAll() {
        _state.update {
            val all = it.entries.mapTo(HashSet()) { e -> e.path }
            it.copy(selected = if (it.selected.containsAll(all)) emptySet() else all)
        }
        announceCount()
    }

    private fun announceCount() =
        announcer.announce(io.github.thomaszimmer13.xfiles.a11y.FileDescriptions.selectedCount(_state.value.selected.size).replaceFirstChar { it.uppercase() } + ".")

    fun selectedEntries(): List<RemoteEntry> = _state.value.let { s -> s.entries.filter { it.path in s.selected } }

    /** Télécharge toute la sélection dans Téléchargements, en une seule opération annulable. */
    fun downloadSelection() {
        val server = _state.value.server ?: return
        val targets = selectedEntries()
        if (targets.isEmpty()) return
        _state.update { it.copy(selecting = false, selected = emptySet()) }
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val res = getApplication<Application>().resources
        transfer(res.getQuantityString(R.plurals.remote_downloading_many, targets.size, targets.size), listOf("telecharger", server.id, targets.map { it.path })) { onProgress ->
            // Un élément à la fois : une coupure ne fait reprendre que celui en cours, sans doublon des autres.
            for (entry in targets) container.copier.download(server, entry, downloads, onProgress)
            res.getQuantityString(R.plurals.remote_downloaded_many, targets.size, targets.size)
        }
    }

    /** Partage les fichiers cochés (copiés d'abord dans le cache) ; les dossiers ne se partagent pas. */
    fun shareSelection() {
        val server = _state.value.server ?: return
        val targets = selectedEntries()
        if (targets.isEmpty()) return
        if (targets.any { it.isDirectory }) return announcer.announce(text(R.string.selection_share_folders))
        val files = targets.map { cacheFile(server, it) ?: return announcer.announce(text(R.string.remote_error_protocol)) }
        val res = getApplication<Application>().resources
        transfer(res.getQuantityString(R.plurals.remote_preparing_many, targets.size, targets.size), listOf("partager", server.id, targets.map { it.path })) { onProgress ->
            targets.zip(files).forEach { (entry, file) ->
                if (!upToDate(file, entry) && !container.edited.isChanged(file)) sessions.use(server) { c -> fetchToCache(c, entry, file, onProgress) }
            }
            _state.update { it.copy(selecting = false, selected = emptySet(), sharingMany = files) }
            null
        }
    }

    /** Supprime du serveur tous les éléments cochés ; bilan en une phrase, focus sur le voisin. */
    fun deleteSelection() {
        val server = _state.value.server ?: return
        val targets = selectedEntries()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val before = _state.value.entries.map { it.path }
            val done = mutableSetOf<String>()
            for (entry in targets) {
                try {
                    sessions.use(server) { c -> c.delete(entry.path, entry.isDirectory) }
                    done += entry.path
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Compté dans le bilan ; on continue avec les autres.
                }
            }
            afterChange { list -> list.filterNot { e -> done.any { e.path == it || e.path.startsWith("$it/") } } }
            _state.update {
                it.copy(selecting = false, selected = emptySet(), focusRequest = io.github.thomaszimmer13.xfiles.ui.explorer.focusAfterRemoval(before, done))
            }
            val failed = targets.size - done.size
            if (failed == 0) container.feedback.success() else container.feedback.failure()
            val res = getApplication<Application>().resources
            announcer.announce(
                buildList {
                    if (done.isNotEmpty()) add(res.getQuantityString(R.plurals.remote_deleted_many, done.size, done.size))
                    if (failed > 0) add(res.getQuantityString(R.plurals.op_failures, failed, failed))
                }.joinToString(" "),
            )
        }
    }

    /** Chemin lisible d'un élément : « Mon NAS : /Documents/rapport.pdf ». */
    fun displayPath(entry: RemoteEntry): String = "${_state.value.server?.name.orEmpty()} : ${entry.path}"

    /** Copie dans Téléchargements (dossier entier compris). */
    fun download(entry: RemoteEntry) {
        val server = _state.value.server ?: return
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        transfer(text(R.string.remote_downloading, entry.name), listOf("telecharger", server.id, listOf(entry.path))) { onProgress ->
            text(R.string.remote_downloaded, File(container.copier.download(server, entry, downloads, onProgress).path).name)
        }
    }

    /** Colle ici le presse-papiers d'XFiles : éléments du téléphone, d'un autre serveur ou de celui-ci. */
    fun paste() {
        val server = _state.value.server ?: return
        val clip = container.clipboard.content.value ?: return announcer.announce(text(R.string.remote_clipboard_empty))
        val path = _state.value.path
        val folder = if (path == "/") server.name else RemoteClient.nameOf(path)
        if (!RemotePaste(getApplication(), container).toServer(clip, server, path, folder, done = ::refreshQuietly)) announcer.announce(text(R.string.transfer_busy))
    }

    fun clearClipboard() {
        container.clipboard.clear()
        announcer.announce(text(R.string.clipboard_cleared))
    }

    /** Met [entries] dans le presse-papiers, pour les coller dans un dossier du téléphone ou d'un serveur. */
    fun putInClipboard(entries: List<RemoteEntry>, mode: TransferMode) {
        val server = _state.value.server ?: return
        if (entries.isEmpty()) return
        container.clipboard.set(entries.map { ClipItem(it.path, it.name, it.isDirectory) }, mode, server.id)
        _state.update { it.copy(selecting = false, selected = emptySet()) }
        val plural = if (mode == TransferMode.COPY) R.plurals.clipboard_copy_ready else R.plurals.clipboard_move_ready
        announcer.announce(getApplication<Application>().resources.getQuantityString(plural, entries.size, entries.size, entries.first().name))
    }

    fun putSelectionInClipboard(mode: TransferMode) = putInClipboard(selectedEntries(), mode)

    fun mkdir(name: String) {
        val created = RemoteClient.child(_state.value.path, name)
        simple(text(R.string.folder_created, name), FocusRequest.Item(created)) { c -> c.mkdir(created) }
    }

    fun rename(entry: RemoteEntry, newName: String) {
        val renamed = RemoteClient.child(RemoteClient.parent(entry.path), newName)
        simple(
            text(R.string.renamed, newName),
            FocusRequest.Item(renamed),
            patch = { list -> list.map { if (it.path == entry.path) it.copy(name = newName, path = renamed) else it.copy(path = if (it.path.startsWith(entry.path + "/")) renamed + it.path.removePrefix(entry.path) else it.path) } },
            then = { server -> if (entry.isDirectory) container.preferences.onRemotePathRenamed(server.id, entry.path, renamed) },
        ) { c -> c.rename(entry.path, renamed) }
    }

    /** Après la suppression, le focus va au voisin (suivant, sinon précédent, sinon titre). */
    fun delete(entry: RemoteEntry) =
        simple(
            text(R.string.remote_deleted, entry.name),
            neighborFocus(_state.value.entries, entry.path) { it.path },
            patch = { list -> list.filterNot { it.path == entry.path || it.path.startsWith(entry.path + "/") } },
        ) { c -> c.delete(entry.path, entry.isDirectory) }

    fun names(): List<String> = _state.value.entries.map { it.name }

    private fun simple(
        done: String,
        focus: FocusRequest? = null,
        /** Même changement sur des résultats de recherche. */
        patch: (List<RemoteEntry>) -> List<RemoteEntry> = { it },
        then: suspend (RemoteServer) -> Unit = {},
        block: (RemoteClient) -> Unit,
    ) {
        val server = _state.value.server ?: return
        viewModelScope.launch {
            try {
                sessions.use(server, block)
                then(server)
                container.feedback.success()
                announcer.announce(done)
                if (afterChange(patch) && focus != null) {
                    // L'élément visé doit exister dans la nouvelle liste ; sinon, le titre.
                    val target = (focus as? FocusRequest.Item)?.takeIf { f -> _state.value.entries.any { it.path == f.path } }
                    _state.update { it.copy(focusRequest = target ?: FocusRequest.Title) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                container.feedback.failure()
                announcer.announce(errorText(e))
            }
        }
    }

    /**
     * Transfert long, annulable, avec avancement ; [block] renvoie le message de fin (ou null). Il passe par le
     * gestionnaire commun : il continue si l'on quitte ce dossier ou l'app (audit A-11).
     */
    private fun transfer(label: String, key: Any, block: suspend ((Long, Long) -> Unit) -> String?) {
        val started = transfers.launchRemote(label, ::errorText, owners = setOfNotNull(_state.value.server?.id), key = key, block = block)
        if (!started) announcer.announce(text(R.string.transfer_busy))
    }

    private fun stopOwnTransfer() {
        _state.value.server?.let { transfers.cancelOwned(it.id) }
    }

    private companion object {
        const val MAX_RESULTS = 500
    }

    fun errorText(e: Throwable): String = transferErrorText(getApplication(), container, e, _state.value.server?.protocol?.cloud == true)
}

internal fun RemoteEntry.asItem() = FileItem(path, name, isDirectory, size, lastModified, null)

/** Message d'erreur annoncé pour une opération distante. */
fun remoteErrorText(app: Application, e: Throwable, cloud: Boolean = false): String = when (e) {
    is HostKeyException -> app.getString(R.string.remote_host_key_changed)
    is RemoteException -> app.getString(
        when (e.reason) {
            RemoteException.Reason.UNREACHABLE -> R.string.remote_error_unreachable
            RemoteException.Reason.AUTH -> if (cloud) R.string.remote_error_auth_cloud else R.string.remote_error_auth
            RemoteException.Reason.NOT_FOUND -> R.string.remote_error_not_found
            RemoteException.Reason.DENIED -> R.string.remote_error_denied
            RemoteException.Reason.EXISTS -> R.string.remote_error_exists
            RemoteException.Reason.TLS -> R.string.remote_error_tls
            RemoteException.Reason.PROTOCOL -> R.string.remote_error_protocol
            RemoteException.Reason.CLEARTEXT -> R.string.remote_error_cleartext
            RemoteException.Reason.KEY -> R.string.remote_error_key
        },
    )
    else -> app.getString(R.string.remote_error_protocol)
}
