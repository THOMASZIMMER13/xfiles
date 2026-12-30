package io.github.thomaszimmer13.xfiles.ui.incoming

import android.app.Application
import android.net.Uri
import android.os.Environment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.FileTypeDescriber
import io.github.thomaszimmer13.xfiles.data.incoming.OpenedFiles
import io.github.thomaszimmer13.xfiles.data.permission.StorageAccess
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.ClipContent
import io.github.thomaszimmer13.xfiles.data.transfer.ClipItem
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.ui.browser.BrowserStack
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.player.MiniPlayer
import io.github.thomaszimmer13.xfiles.ui.player.PlayerScreen
import io.github.thomaszimmer13.xfiles.ui.player.rememberPlayerHub
import io.github.thomaszimmer13.xfiles.ui.transfer.TransferPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OpenedFileState(
    val file: OpenedFiles.Opened? = null,
    /** Ce qui empêche d'ouvrir le fichier ; null pendant la réception ou quand tout va bien. */
    val problem: Int? = null,
) {
    val kind: OpenedFiles.Kind? get() = file?.let { OpenedFiles.kindOf(it.file.name) }
}

class OpenedFileViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val _state = MutableStateFlow(OpenedFileState())
    val state: StateFlow<OpenedFileState> = _state.asStateFlow()
    private var started = false

    fun open(uri: Uri?, mime: String?) {
        if (started) return
        started = true
        if (uri == null) {
            _state.value = OpenedFileState(problem = R.string.received_unreadable)
            return
        }
        viewModelScope.launch {
            _state.value = try {
                OpenedFileState(container.openedFiles.receive(uri, mime))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val noSpace = (e as? FileOperationException)?.reason == FileOperationException.Reason.NO_SPACE ||
                    DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE
                OpenedFileState(problem = if (noSpace) R.string.remote_error_no_space else R.string.received_unreadable)
            }
        }
    }

    /** Copie le fichier reçu dans Téléchargements (question habituelle si le nom existe déjà). */
    fun save() {
        val file = _state.value.file?.file ?: return
        val app = getApplication<Application>()
        if (!StorageAccess.isGranted()) return container.transfers.say(app.getString(R.string.received_no_access))
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val clip = ClipContent(listOf(ClipItem(file.path, file.name, false)), TransferMode.COPY)
        if (!container.transfers.paste(clip, downloads.path, app.getString(R.string.category_downloads), focusResult = false)) {
            container.transfers.say(app.getString(R.string.transfer_busy))
        }
    }

    override fun onCleared() {
        val opened = _state.value.file ?: return
        // Encore écouté, ou en cours d'enregistrement : la copie est effacée plus tard (au plus tard au prochain démarrage).
        if (!container.player.uses(opened.file.path) && !container.transfers.isBusy) {
            Thread { runCatching { container.openedFiles.forget(opened) } }.start()
        }
    }
}

/**
 * Un fichier ouvert depuis une autre app : son contenu directement (archive, document ou lecteur), et en bas
 * « Enregistrer une copie » et « Fermer ». Retour depuis le contenu ferme la fenêtre et rend la main à l'autre app.
 */
@Composable
fun OpenedFileApp(uri: Uri?, mime: String?, onClose: () -> Unit, viewModel: OpenedFileViewModel = viewModel()) {
    LaunchedEffect(uri) { viewModel.open(uri, mime) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hub = rememberPlayerHub()
    val playerOpen by hub.screenOpen.collectAsStateWithLifecycle()
    val playerMessage by hub.announcer.message.collectAsStateWithLifecycle()
    // Contenu déjà montré : revenir à la page d'accueil de cette fenêtre veut dire qu'on en a fini.
    var shown by rememberSaveable { mutableStateOf(false) }
    var playing by rememberSaveable { mutableStateOf(false) }
    var request by remember { mutableStateOf<String?>(null) }
    val file = state.file?.file

    LaunchedEffect(file) {
        if (file == null || shown || playing) return@LaunchedEffect
        when (state.kind) {
            OpenedFiles.Kind.ARCHIVE -> request = Routes.zip(file.path)
            OpenedFiles.Kind.DOCUMENT -> request = Routes.document(file.path)
            OpenedFiles.Kind.MEDIA -> hub.openFile(file.path)
            OpenedFiles.Kind.PLAYLIST -> hub.openPlaylist(file.path)
            null -> Unit
        }
    }
    LaunchedEffect(playerOpen) {
        if (playerOpen) playing = true else if (playing && !shown) onClose()
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = if (playerOpen) Modifier.clearAndSetSemantics { } else Modifier,
            bottomBar = {
                Column {
                    MiniPlayer(hub)
                    TransferPanel()
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                        if (state.file?.copied == true) TextButton(onClick = viewModel::save) { Text(stringResource(R.string.received_save)) }
                        TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                BrowserStack(
                    resetSignal = 0,
                    rootLabel = stringResource(R.string.received_title),
                    openRequest = request,
                    onOpenRequestHandled = { request = null },
                    onCurrentChange = { current -> if (current != null) shown = true else if (shown) onClose() },
                ) { _, _, _ -> ReceivedPage(state) }
            }
        }
        if (playerOpen) Surface(Modifier.fillMaxSize()) { PlayerScreen(hub) }
        StatusMessage(playerMessage, Modifier.size(1.dp))
    }
}

/** Avant l'ouverture, ou quand elle n'est pas possible : le nom du fichier et la raison. */
@Composable
private fun ReceivedPage(state: OpenedFileState) {
    val titleFocus = remember { FocusRequester() }
    val file = state.file?.file
    val failed = state.problem != null || (file != null && state.kind == null)
    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(title = file?.name ?: stringResource(R.string.received_title), titleFocus = titleFocus)
        FocusOnceEffect(ready = failed) { titleFocus.requestFocus() }
        val text = when {
            state.problem != null -> stringResource(state.problem)
            file == null -> stringResource(R.string.received_loading)
            state.kind == null -> stringResource(R.string.received_unsupported, FileTypeDescriber.describe(file.name, false))
            else -> stringResource(R.string.received_loading)
        }
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(16.dp))
    }
}
