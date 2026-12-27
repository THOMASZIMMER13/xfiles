package io.github.thomaszimmer13.xfiles.ui.update

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.SizeFormatter
import io.github.thomaszimmer13.xfiles.data.open.FileOpener
import io.github.thomaszimmer13.xfiles.data.update.Release
import io.github.thomaszimmer13.xfiles.data.update.UpdateException
import io.github.thomaszimmer13.xfiles.ui.settings.SwitchRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Où en est la mise à jour ; gardé tant que l'app vit, quel que soit l'écran. */
data class UpdateState(
    val checking: Boolean = false,
    val release: Release? = null,
    /** APK téléchargé et contrôlé. */
    val ready: Boolean = false,
    /** Question à l'écran : nouveautés et téléchargement, ou installation. */
    val asking: Boolean = false,
    /** Résultat de la dernière recherche de cette session, sans version plus récente. */
    val upToDate: Boolean = false,
)

class UpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val updater = container.updater
    private val _state = container.updateState
    val state = _state
    val automatic = container.preferences.autoUpdateCheck.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setAutomatic(value: Boolean) {
        viewModelScope.launch { container.preferences.setAutoUpdateCheck(value) }
    }

    /** Bouton des réglages : le résultat est toujours annoncé. */
    fun check() {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            try {
                container.transfers.say(text(R.string.update_checking))
                if (!search(ask = true)) container.transfers.say(text(R.string.update_none))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                container.transfers.say(message(e))
            } finally {
                _state.update { it.copy(checking = false) }
            }
        }
    }

    /** À l'ouverture de l'app, si l'option est activée : une fois par jour au plus, et une simple annonce. */
    fun checkDaily() {
        viewModelScope.launch {
            val preferences = container.preferences
            if (!preferences.autoUpdateCheck.first() || _state.value.checking || _state.value.release != null) return@launch
            // Horloge reculée : la date enregistrée est dans le futur, on ne l'attend pas.
            if (System.currentTimeMillis() - preferences.lastUpdateCheck.first() in 0 until DAY_MS) return@launch
            try {
                if (search(ask = false)) container.transfers.say(text(R.string.update_found_auto, _state.value.release!!.version))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Pas de réseau, par exemple : on réessaiera à la prochaine ouverture, sans déranger.
            }
        }
    }

    private suspend fun search(ask: Boolean): Boolean {
        val release = updater.check()
        val ready = release != null && updater.isReady(release)
        container.preferences.setLastUpdateCheck(System.currentTimeMillis())
        _state.update { it.copy(release = release, ready = ready, asking = ask && release != null, upToDate = release == null) }
        return release != null
    }

    /** Téléchargement dans le bandeau commun : il continue hors de l'app, avec sa progression et « Annuler ». */
    fun download() {
        val release = _state.value.release ?: return
        later()
        val started = container.transfers.launchRemote(text(R.string.update_downloading, release.version), onError = ::message) { report ->
            updater.download(release, report)
            _state.update { it.copy(ready = true, asking = true) }
            null
        }
        if (!started) container.transfers.say(text(R.string.remote_busy))
    }

    fun later() = _state.update { it.copy(asking = false) }

    /** Ouvre l'installeur d'Android, qui demande l'accord de l'utilisateur. */
    fun install(context: Context) {
        later()
        viewModelScope.launch {
            // Contrôlé de nouveau juste avant : Android a pu vider le cache depuis le téléchargement.
            val problem = withContext(Dispatchers.IO) {
                try {
                    updater.verify(updater.apk)
                    null
                } catch (e: UpdateException) {
                    e
                }
            }
            if (problem != null) {
                _state.update { it.copy(ready = false) }
                return@launch container.transfers.say(message(problem))
            }
            val uri = FileOpener.uriFor(context, updater.apk.path)
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val opened = uri != null && runCatching { context.startActivity(intent) }.isSuccess
            if (!opened) container.transfers.say(text(R.string.update_no_installer))
        }
    }

    fun refused() = container.transfers.say(text(R.string.update_not_allowed))

    private fun message(e: Throwable): String = text(
        when ((e as? UpdateException)?.reason) {
            UpdateException.Reason.OFFLINE -> R.string.update_error_offline
            UpdateException.Reason.LIMITED -> R.string.update_error_limited
            UpdateException.Reason.NO_FILE -> R.string.update_error_no_file
            UpdateException.Reason.NO_SPACE -> R.string.remote_error_no_space
            UpdateException.Reason.CORRUPT -> R.string.update_error_corrupt
            UpdateException.Reason.NOT_OURS -> R.string.update_error_not_ours
            UpdateException.Reason.NOT_NEWER -> R.string.update_none
            UpdateException.Reason.BAD_ANSWER, null -> R.string.update_error_answer
        },
    )

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}

/** Paramètres, « À propos » : recherche et vérification quotidienne. */
@Composable
fun UpdateSettings(viewModel: UpdateViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val automatic by viewModel.automatic.collectAsStateWithLifecycle()
    val label = stringResource(R.string.update_check)
    val release = state.release
    val value = when {
        state.checking -> stringResource(R.string.update_checking)
        release != null && state.ready -> stringResource(R.string.update_ready_value, release.version)
        release != null -> stringResource(R.string.update_available_value, release.version)
        state.upToDate -> stringResource(R.string.update_none)
        else -> null
    }
    val action = stringResource(R.string.update_check_action)
    Column(
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = viewModel::check)
            .clearAndSetSemantics {
                contentDescription = listOfNotNull(label, value).joinToString(", ")
                onClick(label = action) { viewModel.check(); true }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SwitchRow(
        label = stringResource(R.string.update_auto),
        detail = stringResource(R.string.update_auto_detail),
        checked = automatic,
        onChange = viewModel::setAutomatic,
    )
}

/** Questions de la mise à jour, où que l'on soit dans l'app : nouveautés, puis installation. */
@Composable
fun UpdateDialogs(viewModel: UpdateViewModel = viewModel()) {
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.checkDaily() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var explain by remember { mutableStateOf(false) }
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) viewModel.install(context) else viewModel.refused()
    }
    if (explain) {
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text(stringResource(R.string.update_allow_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.update_allow_message)) },
            confirmButton = {
                TextButton(onClick = {
                    explain = false
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                    // Réglage absent sur ce téléphone : l'installeur posera lui-même la question.
                    runCatching { allow.launch(intent) }.onFailure { viewModel.install(context) }
                }) { Text(stringResource(R.string.update_allow_open)) }
            },
            dismissButton = { TextButton(onClick = { explain = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
        return
    }
    val release = state.release
    if (!state.asking || release == null) return
    if (state.ready) {
        AlertDialog(
            onDismissRequest = viewModel::later,
            title = { Text(stringResource(R.string.update_ready_title, release.version), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.update_ready_message)) },
            confirmButton = {
                TextButton(onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) {
                        viewModel.install(context)
                    } else {
                        viewModel.later()
                        explain = true
                    }
                }) { Text(stringResource(R.string.update_install)) }
            },
            dismissButton = { TextButton(onClick = viewModel::later) { Text(stringResource(R.string.edited_later)) } },
        )
    } else {
        AlertDialog(
            onDismissRequest = viewModel::later,
            title = { Text(stringResource(R.string.update_available_title, release.version), modifier = Modifier.semantics { heading() }) },
            text = {
                // Un élément TalkBack par ligne, et les titres se parcourent.
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.update_size, SizeFormatter.spoken(release.size)))
                    release.notes.forEach { line ->
                        if (line.heading) Text(line.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                        else Text(line.text)
                    }
                }
            },
            confirmButton = { TextButton(onClick = viewModel::download) { Text(stringResource(R.string.update_download)) } },
            dismissButton = { TextButton(onClick = viewModel::later) { Text(stringResource(R.string.edited_later)) } },
        )
    }
}
