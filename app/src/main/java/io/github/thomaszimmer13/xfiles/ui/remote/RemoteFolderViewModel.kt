package io.github.thomaszimmer13.xfiles.ui.remote

import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinks
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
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
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.neighborFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.Collator
import java.util.Locale

/** Transfert en cours : libellé (« Téléchargement de rapport.pdf ») et avancement (null : inconnu). */
data class RemoteTransfer(val label: String, val fraction: Float?)

data class RemoteFolderUiState(
    val server: RemoteServer? = null,
    val path: String = "/",
    val entries: List<RemoteEntry> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val transfer: RemoteTransfer? = null,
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
)

class RemoteFolderViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val sessions = container.remote
    private val store = container.servers
    private val _state = MutableStateFlow(RemoteFolderUiState())
    val state: StateFlow<RemoteFolderUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)
    private var transferJob: Job? = null
    private val collator = Collator.getInstance(Locale.FRENCH).apply { strength = Collator.SECONDARY }

    private fun text(id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)

    private val vaults = container.vaults
    private var pendingSeal: String? = null

    init {
        // Coffre refermé (délai, verrouillage) pendant que l'écran est ouvert.
        viewModelScope.launch {
            container.vaultKeys.open.collect { open ->
                val server = _state.value.server ?: return@collect
                if (server.protocol == io.github.thomaszimmer13.xfiles.data.remote.Protocol.VAULT && server.id !in open && !_state.value.locked && !_state.value.unlocking) {
                    transferJob?.cancel()
                    _state.update { it.copy(locked = true, entries = emptyList(), loading = false, error = null) }
                }
            }
        }
    }

    fun load(serverId: String, path: String) {
        viewModelScope.launch {
            if (store.servers.value.isEmpty()) store.load()
            val server = store.get(serverId)
            if (server == null) {
                _state.update { it.copy(loading = false, error = text(R.string.remote_server_missing)) }
                return@launch
            }
            _state.update { it.copy(server = server, path = path) }
            if (server.protocol == io.github.thomaszimmer13.xfiles.data.remote.Protocol.VAULT && !vaults.isOpen(server.id)) {
                _state.update { it.copy(locked = true, loading = false) }
                return@launch
            }
            refresh()
        }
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
        transferJob?.cancel()
        vaults.lock(server.id)
        _state.update { it.copy(locked = true, entries = emptyList()) }
        announcer.announce(text(R.string.vault_locked_now, server.name))
    }

    fun refresh() {
        viewModelScope.launch { reload() }
    }

    /** Relit le dossier ; vrai si la liste a pu être chargée. */
    private suspend fun reload(): Boolean {
        val server = _state.value.server ?: return false
        val path = _state.value.path
        _state.update { it.copy(loading = true, error = null) }
        return run {
            try {
                val entries = sessions.use(server) { it.list(path) }
                    .filter { !it.name.startsWith(".") }
                    .sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenComparator { a, b -> collator.compare(a.name, b.name) })
                _state.update { it.copy(loading = false, entries = entries) }
                true
            } catch (e: HostKeyException) {
                _state.update { it.copy(loading = false, hostKey = e) }
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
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
        tmp.outputStream().use { out -> c.download(entry.path, out) { done, total -> onProgress(done, if (total > 0) total else entry.size) } }
        tmp.renameTo(target)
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
        if (upToDate(target, entry)) {
            ready(target)
            return
        }
        transfer(text(R.string.remote_opening, entry.name)) { onProgress ->
            sessions.use(server) { c -> fetchToCache(c, entry, target, onProgress) }
            ready(target)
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
        transfer(res.getQuantityString(R.plurals.remote_downloading_many, targets.size, targets.size)) { onProgress ->
            sessions.use(server) { c ->
                for (entry in targets) {
                    val dest = unique(File(downloads, entry.name))
                    if (!RemoteClient.inside(downloads, dest) || dest == downloads) throw RemoteException(RemoteException.Reason.PROTOCOL, entry.name)
                    fetch(c, entry, dest, onProgress)
                }
            }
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
        transfer(res.getQuantityString(R.plurals.remote_preparing_many, targets.size, targets.size)) { onProgress ->
            sessions.use(server) { c ->
                targets.zip(files).forEach { (entry, file) -> if (!upToDate(file, entry)) fetchToCache(c, entry, file, onProgress) }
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
            reload()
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
        transfer(text(R.string.remote_downloading, entry.name)) { onProgress ->
            val dest = unique(File(downloads, entry.name))
            if (!RemoteClient.inside(downloads, dest) || dest == downloads) throw RemoteException(RemoteException.Reason.PROTOCOL, entry.name)
            sessions.use(server) { c -> fetch(c, entry, dest, onProgress) }
            text(R.string.remote_downloaded, dest.name)
        }
    }

    private fun fetch(c: RemoteClient, entry: RemoteEntry, dest: File, onProgress: (Long, Long) -> Unit) {
        if (entry.isDirectory) {
            dest.mkdirs()
            for (child in c.list(entry.path)) {
                val next = File(dest, child.name)
                if (!RemoteClient.inside(dest, next) || next == dest) throw RemoteException(RemoteException.Reason.PROTOCOL, child.name)
                fetch(c, child, next, onProgress)
            }
        } else {
            val tmp = File(dest.path + ".part")
            tmp.outputStream().use { out -> c.download(entry.path, out) { done, total -> onProgress(done, if (total > 0) total else entry.size) } }
            if (!tmp.renameTo(dest)) throw RemoteException(RemoteException.Reason.DENIED, dest.path)
        }
    }

    /** Envoie ici les éléments du presse-papiers d'XFiles (fichiers et dossiers locaux). */
    fun uploadClipboard() {
        val server = _state.value.server ?: return
        val clip = container.clipboard.content.value
        val items = clip?.items.orEmpty()
        val moving = clip?.mode == io.github.thomaszimmer13.xfiles.data.transfer.TransferMode.MOVE
        if (items.isEmpty()) {
            announcer.announce(text(R.string.remote_clipboard_empty))
            return
        }
        val path = _state.value.path
        val label = if (items.size == 1) text(R.string.remote_uploading, items.first().name)
        else getApplication<Application>().resources.getQuantityString(R.plurals.remote_uploading_many, items.size, items.size)
        transfer(label) { onProgress ->
            val existing = sessions.use(server) { it.list(path) }.map { it.name }.toMutableList()
            sessions.use(server) { c ->
                for (item in items) {
                    val name = NameValidator.uniqueName(item.name, existing, keepExtension = !item.isDirectory)
                    existing += name
                    send(c, File(item.path), RemoteClient.child(path, name), onProgress)
                    // Déplacer : l'original n'est supprimé qu'une fois envoyé (coffre : il ne reste que la copie chiffrée).
                    if (moving) deleteRecursivelyNoFollow(File(item.path))
                }
            }
            container.clipboard.clear()
            refresh()
            if (items.size == 1) text(R.string.remote_uploaded, items.first().name)
            else getApplication<Application>().resources.getQuantityString(R.plurals.remote_uploaded_many, items.size, items.size)
        }
    }

    private fun send(c: RemoteClient, file: File, remotePath: String, onProgress: (Long, Long) -> Unit) {
        if (file.isDirectory) {
            c.mkdir(remotePath)
            file.childrenNoLinks().forEach { send(c, it, RemoteClient.child(remotePath, it.name), onProgress) }
        } else {
            file.inputStream().use { c.upload(it, file.length(), remotePath) { done, total -> onProgress(done, total) } }
        }
    }

    fun mkdir(name: String) {
        val created = RemoteClient.child(_state.value.path, name)
        simple(text(R.string.folder_created, name), FocusRequest.Item(created)) { c -> c.mkdir(created) }
    }

    fun rename(entry: RemoteEntry, newName: String) {
        val renamed = RemoteClient.child(RemoteClient.parent(entry.path), newName)
        simple(text(R.string.renamed, newName), FocusRequest.Item(renamed)) { c -> c.rename(entry.path, renamed) }
    }

    /** Après la suppression, le focus va au voisin (suivant, sinon précédent, sinon titre). */
    fun delete(entry: RemoteEntry) =
        simple(text(R.string.remote_deleted, entry.name), neighborFocus(_state.value.entries, entry.path) { it.path }) { c -> c.delete(entry.path, entry.isDirectory) }

    fun names(): List<String> = _state.value.entries.map { it.name }

    private fun simple(done: String, focus: FocusRequest? = null, block: (RemoteClient) -> Unit) {
        val server = _state.value.server ?: return
        viewModelScope.launch {
            try {
                sessions.use(server, block)
                container.feedback.success()
                announcer.announce(done)
                if (reload() && focus != null) {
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

    /** Transfert long, annulable, avec avancement ; [block] renvoie le message de fin (ou null). */
    private fun transfer(label: String, block: suspend ((Long, Long) -> Unit) -> String?) {
        if (transferJob?.isActive == true) {
            announcer.announce(text(R.string.remote_busy))
            return
        }
        _state.update { it.copy(transfer = RemoteTransfer(label, null)) }
        announcer.announce(label)
        transferJob = viewModelScope.launch {
            try {
                val message = block { done, total ->
                    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
                    _state.update { s -> s.copy(transfer = s.transfer?.copy(fraction = fraction)) }
                }
                _state.update { it.copy(transfer = null) }
                if (message != null) {
                    container.feedback.success()
                    announcer.announce(message)
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(transfer = null) }
                announcer.announce(text(R.string.remote_cancelled))
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(transfer = null) }
                container.feedback.failure()
                announcer.announce(errorText(e))
            }
        }
    }

    fun cancelTransfer() {
        transferJob?.cancel()
    }

    private fun unique(file: File): File {
        if (!file.exists()) return file
        val name = NameValidator.uniqueName(file.name, file.parentFile?.list()?.toList().orEmpty(), keepExtension = true)
        return File(file.parentFile, name)
    }

    fun errorText(e: Throwable): String {
        val cloud = _state.value.server?.protocol?.cloud == true
        // Comptes perdus parce que leur configuration était abîmée : on le dit plutôt qu'« accès refusé ».
        if (cloud && container.rclone.configWasReset && e is RemoteException && e.reason == RemoteException.Reason.AUTH) {
            return text(R.string.cloud_config_reset)
        }
        return remoteErrorText(getApplication(), e, cloud)
    }
}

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
        },
    )
    else -> app.getString(R.string.remote_error_protocol)
}
