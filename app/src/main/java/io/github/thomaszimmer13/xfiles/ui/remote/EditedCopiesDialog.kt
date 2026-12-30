package io.github.thomaszimmer13.xfiles.ui.remote

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.EditedCopies
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fichier modifié dans une autre app, et le nom du serveur ou du coffre d'où il vient. */
data class EditedFile(val copy: EditedCopies.Copy, val serverName: String)

class EditedCopiesViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val found = MutableStateFlow<List<EditedFile>>(emptyList())

    /** Premier fichier à proposer ; rien tant que l'identité demandée pour les serveurs n'est pas confirmée. */
    val current: StateFlow<EditedFile?> = combine(found, container.appLock.protectServers, container.appLock.serversConfirmed) { files, protect, confirmed ->
        files.firstOrNull { it.copy.inVault || !protect || confirmed }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val notice: StateFlow<String?> = container.editNotice

    /** Retour dans l'app : une copie ouverte ailleurs a-t-elle été modifiée ? */
    fun check() {
        viewModelScope.launch {
            val changed = withContext(Dispatchers.IO) { container.edited.changed() }
            if (changed.isEmpty()) return@launch found.update { emptyList() }
            if (container.servers.servers.value.isEmpty()) container.servers.load()
            found.value = changed.mapNotNull { copy -> container.servers.get(copy.serverId)?.let { EditedFile(copy, it.name) } }
        }
    }

    fun save(file: EditedFile) {
        val app = getApplication<Application>()
        val copy = file.copy
        val server = container.servers.get(copy.serverId) ?: return later(file)
        val started = container.transfers.launchRemote(app.getString(R.string.edited_saving, copy.name), onError = { e ->
            val reason = if (DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE) app.getString(R.string.remote_error_no_space)
            else remoteErrorText(app, e, server.protocol.cloud)
            app.getString(R.string.edited_failed, copy.name, reason)
        }) { report ->
            val name = container.remote.use(server) { c -> container.edited.save(c, copy, container::besideName) { done, total -> report(done, total) } }
            if (name == copy.name) app.getString(R.string.edited_saved, name, server.name) else app.getString(R.string.edited_saved_beside, name)
        }
        if (!started) container.transfers.say(app.getString(R.string.transfer_busy))
        later(file)
    }

    fun discard(file: EditedFile) {
        later(file)
        viewModelScope.launch(Dispatchers.IO) { container.edited.discard(file.copy) }
    }

    /** Reproposé au prochain retour dans l'app. */
    fun later(file: EditedFile) = found.update { it - file }

    fun noticeRead() {
        container.editNotice.value = null
    }
}

/** « Enregistrer les modifications ? » : posé au retour dans XFiles, où que l'on soit. */
@Composable
fun EditedCopiesDialog(viewModel: EditedCopiesViewModel = viewModel()) {
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.check() }
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val file by viewModel.current.collectAsStateWithLifecycle()
    notice?.let { text ->
        AlertDialog(
            onDismissRequest = viewModel::noticeRead,
            title = { Text(stringResource(R.string.vault_edits_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = viewModel::noticeRead) { Text(stringResource(R.string.action_close)) } },
        )
        return
    }
    file?.let { f ->
        AlertDialog(
            onDismissRequest = { viewModel.later(f) },
            title = { Text(stringResource(R.string.edited_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.edited_message, f.copy.name, f.serverName)) },
            confirmButton = { TextButton(onClick = { viewModel.save(f) }) { Text(stringResource(R.string.action_save)) } },
            dismissButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { viewModel.later(f) }) { Text(stringResource(R.string.edited_later)) }
                    TextButton(onClick = { viewModel.discard(f) }) { Text(stringResource(R.string.edited_discard)) }
                }
            },
        )
    }
}
