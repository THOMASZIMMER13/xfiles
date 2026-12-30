package io.github.thomaszimmer13.xfiles.ui.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinksOrThrow
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.remote.RemoteSessions
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import io.github.thomaszimmer13.xfiles.ui.explorer.NameDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Collator

/** Un dossier où l'on peut entrer. */
data class FolderPlace(val key: String, val name: String)

/** D'où viennent les dossiers proposés : le téléphone, ou les serveurs. Une place nulle est la liste de départ. */
interface FolderTree {
    val rootTitle: Int
    suspend fun children(place: FolderPlace?): List<FolderPlace>
    fun parent(place: FolderPlace): FolderPlace?
    suspend fun create(parent: FolderPlace, name: String): FolderPlace
}

private fun sorted(list: List<FolderPlace>): List<FolderPlace> = Collator.getInstance().let { c -> list.sortedWith { a, b -> c.compare(a.name, b.name) } }

class PhoneFolders(private val volumes: () -> List<Pair<String, String>>) : FolderTree {
    override val rootTitle = R.string.picker_phone

    override suspend fun children(place: FolderPlace?) = withContext(Dispatchers.IO) {
        if (place == null) volumes().map { (name, path) -> FolderPlace(path, name) }
        else sorted(File(place.key).childrenNoLinksOrThrow().filter { it.isDirectory && !it.name.startsWith(".") }.map { FolderPlace(it.path, it.name) })
    }

    override fun parent(place: FolderPlace): FolderPlace? {
        val roots = volumes()
        if (roots.any { it.second == place.key }) return null
        val parent = File(place.key).parentFile ?: return null
        return FolderPlace(parent.path, roots.firstOrNull { it.second == parent.path }?.first ?: parent.name)
    }

    override suspend fun create(parent: FolderPlace, name: String) = withContext(Dispatchers.IO) {
        val dir = File(parent.key, name)
        if (!dir.mkdir()) throw FileOperationException(FileOperationException.Reason.DENIED, dir.path)
        FolderPlace(dir.path, name)
    }
}

/** Clé : « identifiant du serveur », caractère nul, chemin. */
class ServerFolders(private val servers: () -> List<RemoteServer>, private val sessions: RemoteSessions) : FolderTree {
    override val rootTitle = R.string.picker_servers

    override suspend fun children(place: FolderPlace?): List<FolderPlace> {
        if (place == null) return usable(servers()).map { FolderPlace(key(it.id, "/"), it.name) }
        val (server, path) = split(place)
        return sorted(
            sessions.use(server) { it.list(path) }.filter { it.isDirectory && !it.name.startsWith(".") && RemoteClient.safeName(it.name) != null }
                .map { FolderPlace(key(server.id, it.path), it.name) },
        )
    }

    override fun parent(place: FolderPlace): FolderPlace? {
        val path = pathOf(place.key)
        if (path == "/") return null
        val up = RemoteClient.parent(path)
        val id = serverOf(place.key)
        return FolderPlace(key(id, up), if (up == "/") servers().firstOrNull { it.id == id }?.name.orEmpty() else RemoteClient.nameOf(up))
    }

    override suspend fun create(parent: FolderPlace, name: String): FolderPlace {
        val (server, path) = split(parent)
        val fresh = RemoteClient.child(path, name)
        sessions.use(server) { it.mkdir(fresh) }
        return FolderPlace(key(server.id, fresh), name)
    }

    private fun split(place: FolderPlace): Pair<RemoteServer, String> =
        (servers().firstOrNull { it.id == serverOf(place.key) } ?: throw RemoteException(RemoteException.Reason.NOT_FOUND, "serveur")) to pathOf(place.key)

    companion object {
        fun key(serverId: String, path: String) = serverId + '\u0000' + path
        fun serverOf(key: String) = key.substringBefore('\u0000')
        fun pathOf(key: String) = key.substringAfter('\u0000')

        /** Un coffre se referme tout seul, et les dossiers d'Android passent par Shizuku : ni l'un ni l'autre ne se synchronise. */
        fun usable(servers: List<RemoteServer>) = servers.filter { it.protocol != Protocol.VAULT && it.protocol != Protocol.SHIZUKU }
    }
}

data class PickerState(
    val place: FolderPlace? = null,
    /** null : lecture en cours, ou échec ([error]). */
    val folders: List<FolderPlace>? = null,
    val error: String? = null,
    /** Dossier d'où l'on remonte, ou qu'on vient de créer : le focus y va ; sinon, au titre. */
    val focus: String? = null,
)

/** Navigation dans [tree] pour choisir un dossier. */
class FolderPickerModel(val tree: FolderTree, private val scope: CoroutineScope, private val describe: (Exception, creating: Boolean) -> String) {
    private val _state = MutableStateFlow(PickerState())
    val state: StateFlow<PickerState> = _state.asStateFlow()
    private var job: Job? = null

    fun open(place: FolderPlace?, focus: String? = null) {
        job?.cancel()
        _state.value = PickerState(place, focus = focus)
        job = scope.launch {
            _state.value = try {
                PickerState(place, tree.children(place), focus = focus)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PickerState(place, error = describe(e, false))
            }
        }
    }

    /** @return faux si l'on est déjà à la liste de départ. */
    fun up(): Boolean {
        val place = _state.value.place ?: return false
        open(tree.parent(place), focus = place.key)
        return true
    }

    fun create(name: String, failed: (String) -> Unit) {
        val place = _state.value.place ?: return
        scope.launch {
            try {
                open(tree.create(place, name))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(describe(e, true))
            }
        }
    }
}

/**
 * Choix d'un dossier. Ordre de balayage : Retour (dossier parent) → titre (« Photos, 12 dossiers ») → Choisir ce
 * dossier → Nouveau dossier → dossiers. Un dossier créé s'ouvre aussitôt : il n'y a plus qu'à le choisir.
 */
@Composable
fun FolderPicker(model: FolderPickerModel, state: PickerState, announcement: String?, onAnnounce: (String) -> Unit, onPick: (FolderPlace) -> Unit, onCancel: () -> Unit) {
    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val list = rememberLazyListState()
    var creating by remember { mutableStateOf(false) }
    val folders = state.folders
    val title = state.place?.name ?: stringResource(model.tree.rootTitle)
    LaunchedEffect(state) {
        if (folders == null && state.error == null) return@LaunchedEffect
        val index = folders?.indexOfFirst { it.key == state.focus } ?: -1
        if (index >= 0) list.scrollToItem(index)
        withFrameNanos { }
        withFrameNanos { }
        runCatching { (if (index >= 0) rowFocus else titleFocus).requestFocus() }
    }
    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(
            title = title,
            spokenTitle = if (folders == null) title else pluralStringResource(R.plurals.picker_count, folders.size, title, folders.size),
            onBack = { if (!model.up()) onCancel() },
            titleFocus = titleFocus,
        )
        StatusMessage(state.error ?: announcement)
        val place = state.place
        if (place != null && folders != null) {
            Button(onClick = { onPick(place) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).heightIn(min = 56.dp)) { Text(stringResource(R.string.picker_choose)) }
            OutlinedButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.new_folder_title)) }
        }
        when {
            state.error != null -> OutlinedButton(onClick = { model.open(place) }, modifier = Modifier.padding(16.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.picker_retry)) }
            folders == null -> Text(stringResource(R.string.picker_loading), modifier = Modifier.padding(16.dp))
            folders.isEmpty() -> Text(stringResource(if (place == null) R.string.sync_no_server else R.string.picker_empty), modifier = Modifier.padding(16.dp))
            else -> LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth()) {
                itemsIndexed(folders, key = { _, f -> f.key }) { index, folder ->
                    ItemRow(
                        icon = if (place == null && model.tree is ServerFolders) R.drawable.ic_server else R.drawable.ic_tab_explorer,
                        title = folder.name,
                        detail = null,
                        spoken = positioned(folder.name, index, folders.size),
                        clickLabel = stringResource(R.string.action_open),
                        onClick = { model.open(folder) },
                        focusRequester = if (folder.key == state.focus) rowFocus else null,
                    )
                }
            }
        }
    }
    if (creating) {
        NameDialog(
            title = stringResource(R.string.new_folder_title),
            confirmLabel = stringResource(R.string.action_create),
            initialName = stringResource(R.string.new_folder_default),
            keepExtension = false,
            check = { NameValidator.check(it, folders.orEmpty().map { f -> f.name }) },
            onConfirm = { creating = false; model.create(it, onAnnounce) },
            onDismiss = { creating = false },
        )
    }
}
