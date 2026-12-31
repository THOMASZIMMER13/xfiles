package io.github.thomaszimmer13.xfiles.ui.apps

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.SizeFormatter
import io.github.thomaszimmer13.xfiles.data.apps.OtherApp
import io.github.thomaszimmer13.xfiles.data.apps.OtherAppState
import io.github.thomaszimmer13.xfiles.data.update.UpdateException
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.SectionHeader
import io.github.thomaszimmer13.xfiles.ui.update.rememberInstallPermission
import kotlinx.coroutines.launch

class OtherAppsViewModel(application: Application) : AndroidViewModel(application) {
    private val apps = (application as XFilesApplication).container.otherApps
    private val announcer = Announcer(viewModelScope)

    /** À faire lire par l'écran des paramètres, et nulle part ailleurs. */
    val message = announcer.message
    val states = apps.states

    init {
        viewModelScope.launch {
            var before = states.value
            states.collect { now ->
                OtherApp.entries.forEach { app -> news(app, before.getValue(app), now.getValue(app))?.let(announcer::announce) }
                before = now
            }
        }
    }

    fun refresh() = apps.refresh()

    fun look(app: OtherApp) = apps.look(app)

    fun giveUp(app: OtherApp) = apps.giveUp(app)

    fun install(app: OtherApp) = apps.install(app)

    fun cancel() = apps.cancel()

    fun refused() = announcer.announce(text(R.string.other_app_not_allowed))

    fun open(app: OtherApp, context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent == null || runCatching { context.startActivity(intent) }.isFailure) refresh()
    }

    fun openPage(app: OtherApp, context: Context) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, app.page.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { announcer.announce(text(R.string.other_app_no_browser)) }
    }

    /** Ce qui mérite d'être dit entre deux états : chaque étape, et la progression par quarts. */
    private fun news(app: OtherApp, before: OtherAppState, now: OtherAppState): String? = when (now) {
        before -> null
        is OtherAppState.Found -> null
        is OtherAppState.Downloading ->
            if (before is OtherAppState.Downloading && quarter(before.percent) == quarter(now.percent)) null else status(app, now)
        OtherAppState.Installed -> if (before == OtherAppState.Installing) text(R.string.other_app_done, app.label) else null
        OtherAppState.Absent -> if (before.busy || before == OtherAppState.Installing) text(R.string.other_app_cancelled) else null
        OtherAppState.Looking, OtherAppState.Installing, is OtherAppState.Failed -> status(app, now)
    }

    fun status(app: OtherApp, state: OtherAppState): String = when (state) {
        OtherAppState.Absent, is OtherAppState.Found -> text(R.string.other_app_absent)
        OtherAppState.Installed -> text(R.string.other_app_installed)
        OtherAppState.Looking -> text(R.string.other_app_looking, app.label)
        is OtherAppState.Downloading -> text(R.string.other_app_downloading, app.label, quarter(state.percent))
        OtherAppState.Installing -> text(R.string.other_app_confirm, app.label)
        is OtherAppState.Failed -> text(R.string.other_app_failed, app.label, text(reason(state.reason)))
    }

    private fun reason(reason: UpdateException.Reason): Int = when (reason) {
        UpdateException.Reason.OFFLINE -> R.string.update_error_offline
        UpdateException.Reason.LIMITED -> R.string.other_app_error_limited
        UpdateException.Reason.NOT_FOUND, UpdateException.Reason.NO_FILE -> R.string.other_app_error_missing
        UpdateException.Reason.BAD_ANSWER -> R.string.other_app_error_answer
        UpdateException.Reason.NO_SPACE -> R.string.remote_error_no_space
        UpdateException.Reason.CORRUPT -> R.string.other_app_error_size
        UpdateException.Reason.WRONG_PACKAGE -> R.string.other_app_error_package
        UpdateException.Reason.NOT_OURS -> R.string.other_app_error_signature
        UpdateException.Reason.CONFLICT -> R.string.other_app_error_conflict
        UpdateException.Reason.REFUSED, UpdateException.Reason.NOT_NEWER -> R.string.other_app_error_refused
    }

    private fun quarter(percent: Int) = percent / QUARTER * QUARTER

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val QUARTER = 25
    }
}

/**
 * Paramètres, « À propos » : mes autres applications. Deux arrêts TalkBack chacune : nom, description et état
 * ensemble, puis le bouton (« Installer, Lisio »). La page GitHub ne s'ajoute qu'après un échec.
 */
@Composable
fun OtherAppsSection(viewModel: OtherAppsViewModel) {
    val states by viewModel.states.collectAsStateWithLifecycle()
    // Retour de l'application installée, ou des réglages d'Android.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    val busy = states.values.any { it.busy }

    SectionHeader(stringResource(R.string.other_apps_section))
    Text(
        stringResource(R.string.other_apps_detail),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
    OtherApp.entries.forEach { app -> OtherAppRow(app, states.getValue(app), busy, viewModel) }
}

@Composable
private fun OtherAppRow(app: OtherApp, state: OtherAppState, busy: Boolean, viewModel: OtherAppsViewModel) {
    val context = LocalContext.current
    val whenAllowed = rememberInstallPermission(onRefused = viewModel::refused)

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }) {
            Text(app.label, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(app.description), style = MaterialTheme.typography.bodyMedium)
            Text(
                viewModel.status(app, state),
                style = MaterialTheme.typography.bodyMedium,
                color = if (state is OtherAppState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Un seul bouton, qui change de nom : le focus de TalkBack reste dessus d'une étape à l'autre.
        val (label, action) = when {
            state.busy -> R.string.action_cancel to { viewModel.cancel() }
            state == OtherAppState.Installed -> R.string.other_app_open to { viewModel.open(app, context) }
            else -> R.string.other_app_install to { viewModel.look(app) }
        }
        AppButton(stringResource(label), app, enabled = !busy || state.busy || state == OtherAppState.Installed, action)
        if (state is OtherAppState.Failed) AppButton(stringResource(R.string.other_app_page), app) { viewModel.openPage(app, context) }
    }

    if (state is OtherAppState.Found) {
        AlertDialog(
            onDismissRequest = { viewModel.giveUp(app) },
            title = { Text(stringResource(R.string.other_app_question, app.label), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.other_app_size, SizeFormatter.spoken(state.apk.size))) },
            confirmButton = {
                TextButton(onClick = { whenAllowed { viewModel.install(app) } }) { Text(stringResource(R.string.other_app_install)) }
            },
            dismissButton = { TextButton(onClick = { viewModel.giveUp(app) }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun AppButton(label: String, app: OtherApp, enabled: Boolean = true, onClick: () -> Unit) {
    val spoken = "$label, ${app.label}"
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken },
    ) { Text(label) }
}
