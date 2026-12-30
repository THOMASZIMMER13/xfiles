package io.github.thomaszimmer13.xfiles.ui.sync

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.sync.SyncDirection
import io.github.thomaszimmer13.xfiles.data.sync.SyncEvery
import io.github.thomaszimmer13.xfiles.data.sync.SyncTask
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.ConfirmDialog
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.rememberNotificationPermission
import io.github.thomaszimmer13.xfiles.ui.explorer.CheckRow
import io.github.thomaszimmer13.xfiles.ui.explorer.DialogSubtitle
import io.github.thomaszimmer13.xfiles.ui.explorer.LocalPaneActions
import io.github.thomaszimmer13.xfiles.ui.explorer.RadioRow
import io.github.thomaszimmer13.xfiles.ui.remote.transferErrorText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Endroit du formulaire où poser le focus. */
enum class SyncField { TITLE, LOCAL, REMOTE }

data class SyncEditState(
    val task: SyncTask,
    val original: SyncTask,
    val isNew: Boolean,
    /** Nom proposé d'après le dossier, tant que l'utilisateur n'en a pas tapé un. */
    val autoName: Boolean,
    val picking: SyncField? = null,
    val focus: SyncField? = SyncField.TITLE,
    val saved: Boolean = false,
) {
    val changed: Boolean get() = task != original
}

class SyncEditViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val _state = MutableStateFlow<SyncEditState?>(null)
    val state: StateFlow<SyncEditState?> = _state.asStateFlow()
    val servers = container.servers.servers
    val announcer = Announcer(viewModelScope)

    private val phone = FolderPickerModel(PhoneFolders(container.volumeRepository::volumeRoots), viewModelScope) { _, creating ->
        text(if (creating) R.string.picker_create_failed else R.string.picker_failed)
    }
    private val remote = FolderPickerModel(ServerFolders({ servers.value }, container.remote), viewModelScope) { e, _ ->
        transferErrorText(getApplication(), container, e, cloud = false)
    }

    fun load(id: Int?) {
        if (_state.value != null) return
        val task = id?.let(container.sync.store::get) ?: SyncTask(0, "", "", "", "")
        _state.value = SyncEditState(task, task, isNew = task.id == 0, autoName = task.id == 0)
        if (servers.value.isEmpty()) viewModelScope.launch { container.servers.load() }
    }

    fun change(block: (SyncTask) -> SyncTask) = _state.update { it?.copy(task = block(it.task)) }

    fun setName(name: String) = _state.update { it?.copy(task = it.task.copy(name = name), autoName = name.isEmpty()) }

    fun picker(field: SyncField) = if (field == SyncField.LOCAL) phone else remote

    /** Ouvre le choix du dossier, là où il était déjà choisi. */
    fun pick(field: SyncField) {
        val task = _state.value?.task ?: return
        if (field == SyncField.LOCAL) {
            val dir = File(task.localDir)
            phone.open(if (task.localDir.isEmpty() || !dir.isDirectory) null else FolderPlace(dir.path, folderName(task.localDir)))
        } else {
            remote.open(if (task.serverId.isEmpty()) null else FolderPlace(ServerFolders.key(task.serverId, task.remoteDir), remoteName(task)))
        }
        _state.update { it?.copy(picking = field) }
    }

    fun picked(place: FolderPlace?) = _state.update { s ->
        val field = s?.picking ?: return@update s
        val task = when {
            place == null -> s.task
            field == SyncField.LOCAL -> s.task.copy(localDir = place.key, name = if (s.autoName) place.name else s.task.name)
            else -> s.task.copy(serverId = ServerFolders.serverOf(place.key), remoteDir = ServerFolders.pathOf(place.key))
        }
        s.copy(task = task, picking = null, focus = field)
    }

    fun consumeFocus() = _state.update { it?.copy(focus = null) }

    /** Nom d'un dossier du téléphone, ou de son stockage. */
    fun folderName(path: String): String = container.volumeRepository.volumeRoots().firstOrNull { it.second == path }?.first ?: File(path).name

    private fun remoteName(task: SyncTask) =
        if (task.remoteDir == "/") servers.value.firstOrNull { it.id == task.serverId }?.name.orEmpty() else RemoteClient.nameOf(task.remoteDir)

    /** « Internal/DCIM » : « Mémoire interne, DCIM ». */
    fun localText(path: String): String {
        val root = container.volumeRepository.volumeRoots().firstOrNull { path == it.second || path.startsWith(it.second + "/") } ?: return path
        return (listOf(root.first) + path.removePrefix(root.second).split('/').filter { it.isNotEmpty() }).joinToString(", ")
    }

    fun remoteText(task: SyncTask): String {
        val server = servers.value.firstOrNull { it.id == task.serverId }?.name ?: text(R.string.sync_unknown_server)
        return (listOf(server) + task.remoteDir.split('/').filter { it.isNotEmpty() }).joinToString(", ")
    }

    /** Ce qui manque est dit, et le focus y va. */
    fun save() {
        val s = _state.value ?: return
        val task = s.task
        val missing = when {
            task.localDir.isEmpty() -> SyncField.LOCAL to R.string.sync_need_local
            task.serverId.isEmpty() || servers.value.isNotEmpty() && servers.value.none { it.id == task.serverId } -> SyncField.REMOTE to R.string.sync_need_remote
            else -> null
        }
        if (missing != null) {
            announcer.announce(text(missing.second))
            _state.update { it?.copy(focus = missing.first) }
            return
        }
        val sync = container.sync
        val name = task.name.trim().ifEmpty { folderName(task.localDir) }
        // Le bilan a pu changer pendant la modification (passage automatique).
        val current = sync.store.get(task.id)
        sync.save(task.copy(id = if (s.isNew) sync.store.nextId() else task.id, name = name, last = current?.last ?: task.last))
        _state.update { it?.copy(saved = true) }
    }

    private fun text(id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)
}

/**
 * Création ou modification d'une tâche. Ordre de balayage : Retour → titre → dossier du téléphone → dossier du serveur →
 * nom → sens → suppressions → quand → Wi-Fi, charge → Enregistrer.
 */
@Composable
fun SyncEditScreen(taskId: Int?, onBack: () -> Unit, viewModel: SyncEditViewModel = viewModel(key = "sync-edit:$taskId")) {
    LaunchedEffect(taskId) { viewModel.load(taskId) }
    val loaded by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val state = loaded ?: return
    val picking = state.picking
    // Double panneau : le geste Retour n'agit que dans le panneau actif.
    val active = LocalPaneActions.current.isActive
    if (picking != null) {
        val model = viewModel.picker(picking)
        val place by model.state.collectAsStateWithLifecycle()
        BackHandler(enabled = active) { if (!model.up()) viewModel.picked(null) }
        FolderPicker(model, place, announcement, viewModel.announcer::announce, onPick = viewModel::picked, onCancel = { viewModel.picked(null) })
        return
    }

    var leaving by remember { mutableStateOf(false) }
    fun leave() { if (state.changed && !state.saved) leaving = true else onBack() }
    BackHandler(enabled = active && state.changed && !state.saved) { leaving = true }
    LaunchedEffect(state.saved) { if (state.saved) onBack() }
    val withNotifications = rememberNotificationPermission()
    val focus = remember { SyncField.entries.associateWith { FocusRequester() } }
    LaunchedEffect(state.focus) {
        val field = state.focus ?: return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        runCatching { focus.getValue(field).requestFocus() }
        viewModel.consumeFocus()
    }
    val task = state.task
    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(title = stringResource(if (state.isNew) R.string.sync_new else R.string.sync_edit), onBack = ::leave, titleFocus = focus.getValue(SyncField.TITLE))
        StatusMessage(announcement)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val choose = stringResource(R.string.sync_choose)
            ChoiceRow(stringResource(R.string.sync_local), if (task.localDir.isEmpty()) choose else viewModel.localText(task.localDir), focus.getValue(SyncField.LOCAL)) { viewModel.pick(SyncField.LOCAL) }
            // « servers » est lu ici pour que le nom se mette à jour une fois la liste chargée.
            ChoiceRow(stringResource(R.string.sync_remote), if (task.serverId.isEmpty()) choose else servers.let { viewModel.remoteText(task) }, focus.getValue(SyncField.REMOTE)) { viewModel.pick(SyncField.REMOTE) }
            OutlinedTextField(
                value = task.name,
                onValueChange = viewModel::setName,
                label = { Text(stringResource(R.string.sync_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            DialogSubtitle(stringResource(R.string.sync_direction))
            Column(Modifier.selectableGroup()) {
                RadioRow(stringResource(R.string.sync_backup), task.direction == SyncDirection.BACKUP) { viewModel.change { it.copy(direction = SyncDirection.BACKUP) } }
                RadioRow(stringResource(R.string.sync_fetch), task.direction == SyncDirection.FETCH) { viewModel.change { it.copy(direction = SyncDirection.FETCH) } }
                RadioRow(stringResource(R.string.sync_both), task.direction == SyncDirection.BOTH) { viewModel.change { it.copy(direction = SyncDirection.BOTH) } }
            }
            CheckRow(stringResource(R.string.sync_deletes), task.deletes) { on -> viewModel.change { it.copy(deletes = on) } }
            Text(stringResource(R.string.sync_deletes_help), style = MaterialTheme.typography.bodyMedium)
            DialogSubtitle(stringResource(R.string.sync_when))
            Column(Modifier.selectableGroup()) {
                SyncEvery.entries.forEach { every -> RadioRow(stringResource(every.label()), task.every == every) { viewModel.change { it.copy(every = every) } } }
            }
            if (task.every != SyncEvery.MANUAL) {
                CheckRow(stringResource(R.string.sync_wifi), task.wifiOnly) { on -> viewModel.change { it.copy(wifiOnly = on) } }
                CheckRow(stringResource(R.string.sync_charging), task.chargingOnly) { on -> viewModel.change { it.copy(chargingOnly = on) } }
                Text(stringResource(R.string.sync_when_help), style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = { if (task.every == SyncEvery.MANUAL) viewModel.save() else withNotifications(viewModel::save) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 56.dp),
            ) { Text(stringResource(R.string.action_save)) }
        }
    }
    if (leaving) {
        ConfirmDialog(
            title = stringResource(R.string.sync_discard_title),
            message = stringResource(R.string.sync_discard_message),
            confirmLabel = stringResource(R.string.sync_discard),
            onConfirm = { leaving = false; onBack() },
            onDismiss = { leaving = false },
        )
    }
}

/** « Dossier du téléphone, Mémoire interne, DCIM, bouton ». */
@Composable
private fun ChoiceRow(label: String, value: String, focusRequester: FocusRequester, onClick: () -> Unit) {
    val action = stringResource(R.string.sync_choose_action)
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).focusRequester(focusRequester).focusable().clearAndSetSemantics {
            contentDescription = "$label, $value"
            role = Role.Button
            onClick(label = action) { onClick(); true }
        }.clickable(onClick = onClick).padding(vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
