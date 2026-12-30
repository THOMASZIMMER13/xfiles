package io.github.thomaszimmer13.xfiles.ui.web

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.open.FileOpener
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.rememberNotificationPermission
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailLine
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow

class WebShareViewModel(application: Application) : AndroidViewModel(application) {
    val share = (application as XFilesApplication).container.webShare
    val announcer = Announcer(viewModelScope)
}

/**
 * « Accès depuis un ordinateur ». Ordre de balayage : Retour → titre → explication → (Adresse → Code →
 * ordinateurs connectés) → interrupteur → Démarrer ou Arrêter → précautions.
 * L'adresse et le code sont annoncés au démarrage, puis se relisent et se copient d'un appui double.
 */
@Composable
fun WebShareScreen(onBack: () -> Unit, viewModel: WebShareViewModel = viewModel()) {
    val state by viewModel.share.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val withNotifications = rememberNotificationPermission()
    val titleFocus = remember { FocusRequester() }
    FocusOnceEffect(ready = true) { titleFocus.requestFocus() }

    val spokenCode = state.code.toList().joinToString(" ")
    val spokenAddress = spokenAddress(state.address)
    val startedText = stringResource(R.string.web_started, spokenAddress, spokenCode)
    val stoppedText = stringResource(R.string.web_stopped)
    val notice = state.notice?.let { stringResource(it) }
    // Dit au moment du changement, pas en ouvrant l'écran.
    var known by remember { mutableStateOf(state.running to state.notice) }
    LaunchedEffect(state.running, state.notice) {
        val current = state.running to state.notice
        if (current == known) return@LaunchedEffect
        val wasRunning = known.first
        known = current
        viewModel.announcer.announce(if (state.running) startedText else notice ?: if (wasRunning) stoppedText else return@LaunchedEffect)
    }

    val copyLabel = stringResource(R.string.web_copy)
    val copied = stringResource(R.string.web_copied)
    fun copy(label: String, text: String) {
        FileOpener.copyToClipboard(context, label, text)
        viewModel.announcer.announce(copied)
    }

    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(title = stringResource(R.string.web_title), onBack = onBack, titleFocus = titleFocus)
        StatusMessage(announcement)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.running) {
                val addressLabel = stringResource(R.string.web_address)
                val codeLabel = stringResource(R.string.web_code)
                Text(stringResource(R.string.web_running_help), style = MaterialTheme.typography.bodyLarge)
                DetailLine(DetailRow(addressLabel, state.address, spokenAddress), copyLabel) { copy(addressLabel, state.address) }
                DetailLine(DetailRow(codeLabel, state.code.chunked(3).joinToString(" "), spokenCode), copyLabel) { copy(codeLabel, state.code) }
                Text(
                    if (state.clients == 0) stringResource(R.string.web_no_client) else pluralStringResource(R.plurals.web_clients, state.clients, state.clients),
                    style = MaterialTheme.typography.bodyLarge,
                )
            } else {
                Text(notice ?: stringResource(R.string.web_help), style = MaterialTheme.typography.bodyLarge)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = state.canWrite, role = Role.Switch, onValueChange = viewModel.share::setCanWrite),
            ) {
                Text(stringResource(R.string.web_can_write), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = state.canWrite, onCheckedChange = null)
            }
            if (state.running) {
                OutlinedButton(onClick = { viewModel.share.stop() }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.web_stop)) }
            } else {
                Button(onClick = { withNotifications { viewModel.share.start() } }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.web_start)) }
            }
            Text(stringResource(R.string.web_warning), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** « http://192.168.1.36:8080 » se lit mal d'un bloc : « 192 point 168 point 1 point 36, deux-points, 8080 ». */
internal fun spokenAddress(address: String): String = address.removePrefix("http://").replace(".", " point ").replace(":", ", deux-points, ")
