package io.github.thomaszimmer13.xfiles.ui.transfer

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import io.github.thomaszimmer13.xfiles.data.transfer.QueuedOperation
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.transfer.ConflictAnswer
import io.github.thomaszimmer13.xfiles.data.transfer.TransferProgress
import io.github.thomaszimmer13.xfiles.data.transfer.TransferService
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.explorer.ConflictDialog
import kotlinx.coroutines.launch

class TransferViewModel(application: Application) : AndroidViewModel(application) {
    private val manager = (application as XFilesApplication).container.transfers
    val progress = manager.progress
    val conflict = manager.conflict
    val large = manager.large
    val announcer = Announcer(viewModelScope)

    init {
        viewModelScope.launch {
            manager.messages.collect {
                announcer.announce(it)
                // Opérations courtes qui s'enchaînent : chaque bilan reste assez longtemps pour que TalkBack le lise.
                delay(MESSAGE_GAP_MS)
            }
        }
    }

    val queue = manager.queue

    fun cancel(id: Long) = manager.cancel(id)
    fun cancelAll() = manager.cancelAll()

    fun remove(operation: QueuedOperation) {
        if (manager.remove(operation.id)) announcer.announce(getApplication<Application>().getString(R.string.queue_removed, title(operation)))
    }

    fun moveFirst(operation: QueuedOperation) {
        if (manager.moveFirst(operation.id)) announcer.announce(getApplication<Application>().getString(R.string.queue_moved_first, title(operation)))
    }

    private fun title(operation: QueuedOperation) = TransferService.titleOf(getApplication(), operation.progress)
    fun answerConflict(answer: ConflictAnswer) = manager.answerConflict(answer)
    fun answerLarge(extract: Boolean) = manager.answerLarge(extract)

    private companion object {
        const val MESSAGE_GAP_MS = 1500L
    }
}

/**
 * Bandeau commun à tous les onglets, juste au-dessus de la barre d'onglets :
 * opération en cours (« Copie de 3 éléments vers Documents, 45 %, Facture.pdf ») et bouton « Annuler »,
 * annonces de début et de bilan, et question en cas de conflit de nom.
 *
 * La progression n'est pas lue toute seule (pas de bavardage) : on la consulte en y plaçant le focus.
 */
@Composable
fun TransferPanel(viewModel: TransferViewModel = viewModel()) {
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val conflict by viewModel.conflict.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()

    val queue by viewModel.queue.collectAsStateWithLifecycle()
    var showQueue by remember { mutableStateOf(false) }

    progress?.let { p -> ProgressBanner(p, queue.size, onCancel = { viewModel.cancel(p.id) }, onQueue = { showQueue = true }) }
    if (showQueue) {
        QueueDialog(
            queue = queue,
            onRemove = viewModel::remove,
            onFirst = viewModel::moveFirst,
            onCancelAll = { showQueue = false; viewModel.cancelAll() },
            onDismiss = { showQueue = false },
        )
    }
    StatusMessage(announcement)
    conflict?.let { ConflictDialog(it, onAnswer = viewModel::answerConflict) }
    val large by viewModel.large.collectAsStateWithLifecycle()
    large?.let { LargeExtractDialog(it, onAnswer = viewModel::answerLarge) }
}

/** Archive qui se décompresse en une taille démesurée (F-02) : « Extraire quand même » ou « Annuler ». */
@Composable
private fun LargeExtractDialog(prompt: io.github.thomaszimmer13.xfiles.data.transfer.LargePrompt, onAnswer: (Boolean) -> Unit) {
    val declared = io.github.thomaszimmer13.xfiles.a11y.SizeFormatter.spoken(prompt.declaredBytes)
    val archive = io.github.thomaszimmer13.xfiles.a11y.SizeFormatter.spoken(prompt.archiveBytes)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = {
            androidx.compose.material3.Text(
                androidx.compose.ui.res.stringResource(R.string.extract_large_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.extract_large_message, prompt.name, declared, archive)) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { onAnswer(true) }) {
                androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.extract_large_confirm))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { onAnswer(false) }) {
                androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun ProgressBanner(progress: TransferProgress, waiting: Int, onCancel: () -> Unit, onQueue: () -> Unit) {
    val title = TransferService.titleOf(androidx.compose.ui.platform.LocalContext.current, progress)
    val percent = stringResource(R.string.progress_percent, progress.percent)
    // Audit M-07 : TalkBack lit l'avancement par paliers de 10 % ; la barre garde la valeur exacte.
    val spokenPercent = stringResource(R.string.progress_percent, io.github.thomaszimmer13.xfiles.a11y.ProgressSpeech.tenths(progress.percent))
    val known = progress.totalBytes > 0
    val spoken = listOfNotNull(title, if (known) spokenPercent else null, progress.currentName.ifEmpty { null }).joinToString(", ")
    Column(Modifier.background(MaterialTheme.colorScheme.secondaryContainer)) {
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp)) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .clearAndSetSemantics {
                        contentDescription = spoken
                        if (known) progressBarRangeInfo = ProgressBarRangeInfo(progress.percent / 100f, 0f..1f)
                    },
            ) {
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (known) {
                    LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                }
                Text(
                    listOfNotNull(if (known) percent else null, progress.currentName.ifEmpty { null }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        }
        // Hors du bandeau précédent : un arrêt de plus seulement quand d'autres opérations attendent.
        if (waiting > 0) {
            TextButton(onClick = onQueue, modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(pluralStringResource(R.plurals.queue_waiting, waiting, waiting))
            }
        }
    }
}

/**
 * Opérations en attente : une ligne par opération, avec « Faire passer en premier » et « Retirer de la file ».
 * Après un retrait, le focus va au voisin, sinon au titre.
 */
@Composable
internal fun QueueDialog(
    queue: List<QueuedOperation>,
    onRemove: (QueuedOperation) -> Unit,
    onFirst: (QueuedOperation) -> Unit,
    onCancelAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    var focusedId by remember { mutableStateOf<Long?>(null) }
    var moveFocus by remember { mutableIntStateOf(0) }
    LaunchedEffect(moveFocus) {
        if (moveFocus == 0) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        if (focusedId == null || runCatching { rowFocus.requestFocus() }.isFailure) runCatching { titleFocus.requestFocus() }
    }
    val removeLabel = stringResource(R.string.queue_remove)
    val firstLabel = stringResource(R.string.queue_first)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.queue_title), modifier = Modifier.focusRequester(titleFocus).focusable().semantics { heading() })
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (queue.isEmpty()) Text(stringResource(R.string.queue_empty))
                queue.forEachIndexed { index, operation ->
                    key(operation.id) {
                        val title = TransferService.titleOf(context, operation.progress)
                        ItemRow(
                            icon = R.drawable.ic_copy,
                            title = title,
                            detail = null,
                            spoken = positioned(title, index, queue.size),
                            clickLabel = null,
                            onClick = null,
                            actions = buildList {
                                if (index > 0) add(RowAction(firstLabel) { focusedId = operation.id; onFirst(operation); moveFocus++ })
                                add(
                                    RowAction(removeLabel) {
                                        focusedId = (queue.getOrNull(index + 1) ?: queue.getOrNull(index - 1))?.id
                                        onRemove(operation)
                                        moveFocus++
                                    },
                                )
                            },
                            focusRequester = if (operation.id == focusedId) rowFocus else null,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        dismissButton = { TextButton(onClick = onCancelAll) { Text(stringResource(R.string.queue_cancel_all)) } },
    )
}
