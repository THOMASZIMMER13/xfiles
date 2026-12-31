package io.github.thomaszimmer13.xfiles.ui.update

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.SystemClock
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlinx.coroutines.withTimeoutOrNull

/** Où en est la mise à jour ; gardé tant que l'app vit, quel que soit l'écran. */
data class UpdateState(
    val checking: Boolean = false,
    val release: Release? = null,
    /** APK téléchargé et contrôlé. */
    val ready: Boolean = false,
    /** Question à l'écran : nouveautés et téléchargement, ou installation. */
    val asking: Boolean = false,
    /** Téléchargement demandé et fini : l'installeur d'Android s'ouvre sans autre question. */
    val installNow: Boolean = false,
    /** Résultat de la dernière recherche de cette session, sans version plus récente. */
    val upToDate: Boolean = false,
)

class UpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val updater = container.updater
    private val _state = container.updateState
    val state = _state
    val automatic = container.preferences.autoUpdateCheck.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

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

    /** Moment où l'on a quitté XFiles ; null si l'app vient d'être lancée. */
    private var leftAt: Long? = null

    fun left() {
        leftAt = SystemClock.elapsedRealtime()
    }

    /**
     * À l'ouverture de l'app, une fois par jour au plus : le panneau des nouveautés s'ouvre tout seul s'il y a une
     * version plus récente. Jamais au milieu d'autre chose, ni au retour d'un partage ou d'un réglage. Hors réseau, silence.
     */
    fun checkDaily() {
        val away = leftAt?.let { SystemClock.elapsedRealtime() - it }
        if (away != null && away < SHORT_ABSENCE_MS) return
        viewModelScope.launch {
            val preferences = container.preferences
            if (!preferences.autoUpdateCheck.first() || _state.value.checking || _state.value.asking || !isCalm()) return@launch
            // Horloge reculée : la date enregistrée est dans le futur, on ne l'attend pas.
            if (System.currentTimeMillis() - preferences.lastUpdateCheck.first() in 0 until DAY_MS) return@launch
            val start = SystemClock.elapsedRealtime()
            try {
                if (!search(ask = false)) return@launch
                // Réponse tardive, ou autre chose commencé entre-temps : une phrase, sans prendre le focus.
                if (SystemClock.elapsedRealtime() - start < LATE_MS && isCalm()) _state.update { it.copy(asking = true) }
                else container.transfers.say(text(R.string.update_found_auto, _state.value.release!!.version))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Pas de réseau, par exemple : on réessaiera à la prochaine ouverture, sans déranger.
            }
        }
    }

    /** Rien en cours que le panneau, ou l'installation, viendrait interrompre. */
    private fun isCalm(ownDownload: Boolean = false): Boolean {
        val player = container.player
        return (if (ownDownload) container.transfers.queue.value.isEmpty() else !container.transfers.isBusy) &&
            !player.state.value.isPlaying && !player.screenOpen.value &&
            container.vaultKeys.open.value.isEmpty() &&
            container.incoming.current.value == null &&
            container.editNotice.value == null && container.edited.changed().isEmpty()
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
            // L'installation ferme XFiles : directe si rien d'autre n'est en cours, sinon la question reste posée.
            val direct = isCalm(ownDownload = true)
            _state.update { it.copy(ready = true, asking = !direct, installNow = direct) }
            null
        }
        if (!started) container.transfers.say(text(R.string.transfer_busy))
    }

    fun later() = _state.update { it.copy(asking = false, installNow = false) }

    /** On part dans le réglage d'Android, qui peut fermer XFiles : le panneau reviendra dès la prochaine ouverture. */
    fun leavingForPermission() {
        viewModelScope.launch { container.preferences.setLastUpdateCheck(0) }
    }

    fun permitted() {
        viewModelScope.launch { container.preferences.setLastUpdateCheck(System.currentTimeMillis()) }
    }

    /** Hors Wi-Fi, le téléchargement compte dans le forfait. */
    fun onMobileData(): Boolean =
        getApplication<Application>().getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

    /** Ouvre l'installeur d'Android, qui demande l'accord de l'utilisateur. */
    fun install(context: Context) {
        later()
        viewModelScope.launch {
            // L'installation ferme XFiles : elle couperait une copie en cours.
            if (container.transfers.isBusy) {
                // Le téléchargement lui-même est en train de se terminer : inutile d'en parler.
                if (withTimeoutOrNull(1_000) { container.transfers.awaitIdle() } == null) {
                    container.transfers.say(text(R.string.update_waiting))
                    container.transfers.awaitIdle()
                }
            }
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

    fun refused() {
        permitted()
        container.transfers.say(text(R.string.update_not_allowed))
    }

    private fun message(e: Throwable): String = text(
        when ((e as? UpdateException)?.reason) {
            UpdateException.Reason.OFFLINE -> R.string.update_error_offline
            UpdateException.Reason.LIMITED -> R.string.update_error_limited
            UpdateException.Reason.NO_FILE -> R.string.update_error_no_file
            UpdateException.Reason.NO_SPACE -> R.string.remote_error_no_space
            UpdateException.Reason.CORRUPT -> R.string.update_error_corrupt
            UpdateException.Reason.NOT_OURS -> R.string.update_error_not_ours
            UpdateException.Reason.NOT_NEWER -> R.string.update_none
            UpdateException.Reason.WRONG_PACKAGE, UpdateException.Reason.CONFLICT, UpdateException.Reason.REFUSED,
            UpdateException.Reason.NOT_FOUND, UpdateException.Reason.BAD_ANSWER, null -> R.string.update_error_answer
        },
    )

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000

        /** Revenir d'un partage, d'un réglage ou d'un appel n'est pas ouvrir XFiles. */
        const val SHORT_ABSENCE_MS = 5L * 60 * 1000

        /** Au-delà, l'utilisateur a déjà commencé autre chose. */
        const val LATE_MS = 8_000L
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

/**
 * Panneau de la mise à jour, où que l'on soit dans l'app. Ordre de balayage : titre → taille → nouveautés, une par ligne →
 * Plus tard → Mettre à jour. Le téléchargement fini, l'installeur d'Android s'ouvre.
 */
@Composable
fun UpdateDialogs(viewModel: UpdateViewModel = viewModel()) {
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.checkDaily() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.left() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val whenAllowed = rememberInstallPermission(onLeaving = viewModel::leavingForPermission, onRefused = viewModel::refused)
    // Seulement XFiles à l'écran : Android refuse d'ouvrir l'installeur depuis l'arrière-plan. Sinon, au retour.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    LaunchedEffect(state.installNow, lifecycle) {
        if (state.installNow && lifecycle == Lifecycle.State.RESUMED) {
            viewModel.later()
            whenAllowed { viewModel.install(context) }
        }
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
                    viewModel.later()
                    whenAllowed { viewModel.install(context) }
                }) { Text(stringResource(R.string.update_install)) }
            },
            dismissButton = { TextButton(onClick = viewModel::later) { Text(stringResource(R.string.edited_later)) } },
        )
    } else {
        val mobileData = remember(release) { viewModel.onMobileData() }
        AlertDialog(
            onDismissRequest = viewModel::later,
            title = { Text(stringResource(R.string.update_available_title, release.version), modifier = Modifier.semantics { heading() }) },
            text = {
                // Un élément TalkBack par ligne, et les titres se parcourent.
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (mobileData) R.string.update_size_mobile else R.string.update_size, SizeFormatter.spoken(release.size)))
                    release.notes.forEach { line ->
                        if (line.heading) Text(line.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                        else Text(line.text)
                    }
                }
            },
            confirmButton = {
                // L'autorisation d'Android d'abord : ensuite, tout s'enchaîne jusqu'à l'installeur.
                TextButton(onClick = {
                    viewModel.later()
                    whenAllowed {
                        viewModel.permitted()
                        viewModel.download()
                    }
                }) { Text(stringResource(R.string.update_download)) }
            },
            dismissButton = { TextButton(onClick = viewModel::later) { Text(stringResource(R.string.edited_later)) } },
        )
    }
}
