package io.github.thomaszimmer13.xfiles.ui.sync

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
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
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.DateFormatter
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.sync.SyncDirection
import io.github.thomaszimmer13.xfiles.data.sync.SyncEvery
import io.github.thomaszimmer13.xfiles.data.sync.SyncTask
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.ConfirmDialog
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import io.github.thomaszimmer13.xfiles.ui.components.rememberNotificationPermission
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.focusAfterRemoval
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SyncViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    val sync = container.sync
    val tasks: StateFlow<List<SyncTask>> = sync.store.tasks
    val servers: StateFlow<List<RemoteServer>> = container.servers.servers
    val announcer = Announcer(viewModelScope)
    private val _focus = MutableStateFlow<FocusRequest?>(null)
    val focus: StateFlow<FocusRequest?> = _focus.asStateFlow()

    init {
        if (servers.value.isEmpty()) viewModelScope.launch { container.servers.load() }
    }

    /** À l'arrivée : la tâche qu'on vient d'enregistrer ou de quitter, sinon le titre. */
    fun arrive(cameFrom: String?) {
        val saved = sync.justSaved
        sync.justSaved = null
        val id = saved ?: (cameFrom?.let(Routes::parse) as? Routes.Route.SyncEdit)?.id
        _focus.value = if (id != null && sync.store.get(id) != null) FocusRequest.Item(id.toString()) else FocusRequest.Title
        if (saved != null) sync.store.get(saved)?.let { announcer.announce(text(R.string.sync_saved, it.name)) }
    }

    fun consumeFocus() { _focus.value = null }

    fun run(task: SyncTask, allowDeletes: Boolean = false) {
        if (!sync.run(task.id, manual = true, allowDeletes = allowDeletes)) announcer.announce(text(R.string.transfer_busy))
    }

    fun setPaused(task: SyncTask, paused: Boolean) {
        sync.save(task.copy(paused = paused))
        sync.justSaved = null
        announcer.announce(text(if (paused) R.string.sync_paused_done else R.string.sync_resumed_done, task.name))
    }

    fun delete(task: SyncTask) {
        _focus.value = focusAfterRemoval(tasks.value.map { it.id.toString() }, setOf(task.id.toString()))
        sync.delete(task.id)
        announcer.announce(text(R.string.sync_deleted_task, task.name))
    }

    private fun text(id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)
}

internal fun SyncEvery.label() = when (this) {
    SyncEvery.MANUAL -> R.string.sync_manual
    SyncEvery.SIX_HOURS -> R.string.sync_six_hours
    SyncEvery.DAY -> R.string.sync_day
    SyncEvery.WEEK -> R.string.sync_week
}

/**
 * « Sauvegarde et synchronisation », ouverte depuis Outils. Ordre de balayage : Retour → titre (« …, 2 tâches ») →
 * Nouvelle tâche → tâches. Une tâche se lit : nom, sens et serveur, fréquence, dernier passage et son bilan.
 * Appui double : modifier. Actions : Lancer maintenant, Confirmer les suppressions, Suspendre ou Reprendre, Supprimer.
 */
@Composable
fun SyncScreen(cameFrom: String?, onOpen: (String) -> Unit, onBack: () -> Unit, viewModel: SyncViewModel = viewModel()) {
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val running by viewModel.sync.running.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val request by viewModel.focus.collectAsStateWithLifecycle()
    val withNotifications = rememberNotificationPermission()
    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val list = rememberLazyListState()
    var focused by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    var confirming by remember { mutableStateOf<SyncTask?>(null) }
    LaunchedEffect(Unit) { viewModel.arrive(cameFrom) }
    LaunchedEffect(request) {
        val wanted = request ?: return@LaunchedEffect
        val index = (wanted as? FocusRequest.Item)?.let { r -> tasks.indexOfFirst { it.id.toString() == r.path } } ?: -1
        if (index >= 0) {
            focused = tasks[index].id
            list.scrollToItem(index)
        }
        withFrameNanos { }
        withFrameNanos { }
        runCatching { (if (index >= 0) rowFocus else titleFocus).requestFocus() }
        viewModel.consumeFocus()
    }

    val title = stringResource(R.string.sync_title)
    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(
            title = title,
            spokenTitle = if (tasks.isEmpty()) title else "$title, " + pluralStringResource(R.plurals.sync_count, tasks.size, tasks.size),
            onBack = onBack,
            titleFocus = titleFocus,
        )
        StatusMessage(announcement)
        Button(onClick = { onOpen(Routes.syncEdit(null)) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.sync_new))
        }
        if (tasks.isEmpty()) Text(stringResource(R.string.sync_help), modifier = Modifier.padding(16.dp))
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(tasks, key = { _, t -> t.id }) { index, task ->
                TaskRow(
                    task, servers.firstOrNull { it.id == task.serverId }?.name, running == task.id, index, tasks.size,
                    if (task.id == focused) rowFocus else null,
                    onEdit = { onOpen(Routes.syncEdit(task.id)) },
                    onRun = { withNotifications { viewModel.run(task) } },
                    onConfirm = { confirming = task },
                    onPause = { viewModel.setPaused(task, !task.paused) },
                    onDelete = { deleting = task },
                )
            }
        }
    }
    deleting?.let { task ->
        ConfirmDialog(
            title = stringResource(R.string.sync_delete_title, task.name),
            message = stringResource(R.string.sync_delete_message),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = { deleting = null; viewModel.delete(task) },
            onDismiss = { deleting = null },
        )
    }
    confirming?.let { task ->
        val held = task.last?.held ?: 0
        ConfirmDialog(
            title = pluralStringResource(R.plurals.sync_confirm_deletes_title, held, held),
            message = stringResource(R.string.sync_confirm_deletes_message),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = { confirming = null; viewModel.run(task, allowDeletes = true) },
            onDismiss = { confirming = null },
        )
    }
}

@Composable
private fun TaskRow(
    task: SyncTask,
    server: String?,
    running: Boolean,
    index: Int,
    count: Int,
    focusRequester: FocusRequester?,
    onEdit: () -> Unit,
    onRun: () -> Unit,
    onConfirm: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
) {
    val what = stringResource(
        when (task.direction) {
            SyncDirection.BACKUP -> R.string.sync_backup_short
            SyncDirection.FETCH -> R.string.sync_fetch_short
            SyncDirection.BOTH -> R.string.sync_both_short
        },
        server ?: stringResource(R.string.sync_unknown_server),
    )
    val every = stringResource(task.every.label()).replaceFirstChar { it.lowercase() }
    val automatic = task.every != SyncEvery.MANUAL
    val last = task.last
    val state = when {
        running -> stringResource(R.string.sync_running)
        last == null -> stringResource(R.string.sync_never)
        else -> DateFormatter.spoken(last.time, verb = stringResource(R.string.sync_last_verb)) + " : " + last.message.trimEnd('.')
    }
    val parts = listOfNotNull(what, every, if (automatic && task.paused) stringResource(R.string.sync_paused) else null, state)
    ItemRow(
        icon = R.drawable.ic_copy,
        title = task.name,
        detail = parts.joinToString(" · "),
        spoken = positioned((listOf(task.name) + parts).joinToString(", "), index, count),
        clickLabel = stringResource(R.string.sync_edit_action),
        onClick = onEdit,
        actions = listOfNotNull(
            RowAction(stringResource(R.string.sync_run), onRun),
            if ((last?.held ?: 0) > 0) RowAction(stringResource(R.string.sync_confirm_deletes), onConfirm) else null,
            if (automatic) RowAction(stringResource(if (task.paused) R.string.sync_resume else R.string.sync_pause), onPause) else null,
            RowAction(stringResource(R.string.action_delete), onDelete),
        ),
        focusRequester = focusRequester,
    )
}
