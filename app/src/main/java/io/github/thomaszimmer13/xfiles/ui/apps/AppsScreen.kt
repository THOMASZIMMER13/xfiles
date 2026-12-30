package io.github.thomaszimmer13.xfiles.ui.apps

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.a11y.DateFormatter
import io.github.thomaszimmer13.xfiles.a11y.SizeFormatter
import io.github.thomaszimmer13.xfiles.data.apps.AppScope
import io.github.thomaszimmer13.xfiles.data.apps.AppSort
import io.github.thomaszimmer13.xfiles.data.apps.InstalledApp
import io.github.thomaszimmer13.xfiles.data.apps.InstalledApps
import io.github.thomaszimmer13.xfiles.data.open.FileOpener
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.RowAction
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailLine
import io.github.thomaszimmer13.xfiles.ui.explorer.DetailRow
import io.github.thomaszimmer13.xfiles.ui.explorer.DialogSubtitle
import io.github.thomaszimmer13.xfiles.ui.explorer.FocusRequest
import io.github.thomaszimmer13.xfiles.ui.explorer.RadioRow
import io.github.thomaszimmer13.xfiles.ui.explorer.focusAfterRemoval
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File

data class AppsUiState(
    /** null tant que la première lecture n'est pas finie. */
    val all: List<InstalledApp>? = null,
    val shown: List<InstalledApp> = emptyList(),
    val query: String = "",
    val scope: AppScope = AppScope.MINE,
    val sort: AppSort = AppSort.NAME,
    val failed: Boolean = false,
    val focusRequest: FocusRequest? = null,
    /** APK prêt à partager. */
    val sharing: File? = null,
)

class AppsViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    val apps = container.installedApps
    private val _state = MutableStateFlow(AppsUiState())
    val state: StateFlow<AppsUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)
    private var loading: kotlinx.coroutines.Job? = null

    /**
     * Relit la liste, à l'ouverture et à chaque retour dans l'app : une désinstallation faite par Android se voit alors.
     * L'application disparue est annoncée, et le focus va à sa voisine.
     */
    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            val list = try {
                withContext(Dispatchers.IO) { apps.list() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(failed = it.all == null) }
                return@launch
            }
            val before = _state.value
            val gone = before.all.orEmpty().filter { old -> list.none { it.packageName == old.packageName } }
            _state.update { s ->
                s.copy(
                    all = list,
                    failed = false,
                    shown = InstalledApps.arrange(list, s.scope, s.sort, s.query),
                    focusRequest = if (gone.isEmpty()) s.focusRequest else focusAfterRemoval(before.shown.map { it.packageName }, gone.map { it.packageName }.toSet()),
                )
            }
            if (gone.size == 1) announcer.announce(text(R.string.app_uninstalled, gone.single().label))
        }
    }

    fun setQuery(query: String) = arrange { it.copy(query = query) }

    fun setDisplay(scope: AppScope, sort: AppSort) = arrange { it.copy(scope = scope, sort = sort) }

    private fun arrange(change: (AppsUiState) -> AppsUiState) = _state.update {
        val s = change(it)
        s.copy(shown = InstalledApps.arrange(s.all.orEmpty(), s.scope, s.sort, s.query))
    }

    fun consumeFocusRequest() = _state.update { it.copy(focusRequest = null) }

    fun open(context: Context, app: InstalledApp) = start(context, apps.launchIntent(app.packageName))

    fun openSettings(context: Context, app: InstalledApp) = start(context, apps.settingsIntent(app.packageName))

    fun uninstall(context: Context, app: InstalledApp) = start(context, apps.uninstallIntent(app.packageName))

    private fun start(context: Context, intent: Intent?) {
        if (intent == null || runCatching { context.startActivity(intent) }.isFailure) announcer.announce(text(R.string.app_cannot_open))
    }

    /** Enregistre l'APK dans Téléchargements. */
    fun save(app: InstalledApp) {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        export(app, "enregistrer", dir) { file -> text(R.string.app_saved, file.name) }
    }

    /** Prépare l'APK puis ouvre le partage d'Android. */
    fun share(app: InstalledApp) = export(app, "partager", File(apps.shareDir, app.packageName)) { file ->
        _state.update { it.copy(sharing = file) }
        null
    }

    fun consumeSharing() = _state.update { it.copy(sharing = null) }

    private fun export(app: InstalledApp, what: String, dir: File, done: (File) -> String?) {
        val started = container.transfers.launchRemote(
            text(R.string.app_exporting, app.label),
            onError = { e ->
                val full = (e as? FileOperationException)?.reason == FileOperationException.Reason.NO_SPACE || DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE
                if (full) text(R.string.remote_error_no_space) else text(R.string.app_export_failed, app.label)
            },
            key = listOf(what, app.packageName),
        ) { report ->
            done(
                runInterruptible(Dispatchers.IO) {
                    // Copies partagées plus tôt : une seule à la fois suffit.
                    if (dir.parentFile == apps.shareDir) io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow(dir)
                    apps.export(app, dir, report)
                },
            )
        }
        if (!started) announcer.announce(text(R.string.transfer_busy))
    }

    private fun text(id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)
}

/**
 * « Gestion des applications », ouverte depuis Outils. Ordre de balayage : Retour → titre (« …, 84 applications ») →
 * champ de recherche → « Affichage : vos applications, par nom » → applications.
 * Appui double : ouvrir. Actions : Enregistrer l'APK, Partager l'APK, Détails, Réglages Android, et en dernier Désinstaller.
 */
@Composable
fun AppsScreen(onBack: () -> Unit, viewModel: AppsViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var focused by remember { mutableStateOf<String?>(null) }
    FocusOnceEffect(ready = true) { titleFocus.requestFocus() }
    val request = state.focusRequest
    LaunchedEffect(request, state.shown) {
        if (request == null) return@LaunchedEffect
        val index = (request as? FocusRequest.Item)?.let { r -> state.shown.indexOfFirst { it.packageName == r.path } } ?: -1
        if (index >= 0) {
            focused = state.shown[index].packageName
            listState.scrollToItem(index)
            withFrameNanos { }
            withFrameNanos { }
            runCatching { rowFocus.requestFocus() }
        } else {
            withFrameNanos { }
            runCatching { titleFocus.requestFocus() }
        }
        viewModel.consumeFocusRequest()
    }

    val shareTitle = stringResource(R.string.chooser_share)
    val cannotShare = stringResource(R.string.open_failed)
    LaunchedEffect(state.sharing) {
        state.sharing?.let {
            viewModel.consumeSharing()
            if (FileOpener.share(context, it.path, it.name, shareTitle) != FileOpener.Result.OK) viewModel.announcer.announce(cannotShare)
        }
    }
    var details by remember { mutableStateOf<InstalledApp?>(null) }
    var showDisplay by remember { mutableStateOf(false) }

    val title = stringResource(R.string.apps_title)
    val count = pluralStringResource(R.plurals.apps_count, state.shown.size, state.shown.size)
    val display = stringResource(R.string.apps_display, stringResource(state.scope.label()).lowercaseFirst(), stringResource(state.sort.label()).lowercaseFirst())
    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(title = title, spokenTitle = if (state.all == null) title else "$title, $count", onBack = onBack, titleFocus = titleFocus)
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            label = { Text(stringResource(R.string.apps_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        TextButton(onClick = { showDisplay = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(display) }
        StatusMessage(announcement)
        when {
            state.failed -> Text(stringResource(R.string.apps_failed), modifier = Modifier.padding(16.dp))
            state.all == null -> Text(stringResource(R.string.apps_loading), modifier = Modifier.padding(16.dp))
            state.shown.isEmpty() -> Text(stringResource(R.string.apps_none), modifier = Modifier.padding(16.dp))
            else -> LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                itemsIndexed(state.shown, key = { _, app -> app.packageName }) { index, app ->
                    AppRow(app, index, state.shown.size, if (app.packageName == focused) rowFocus else null, viewModel, context) { details = app }
                }
            }
        }
    }

    if (showDisplay) {
        DisplayDialog(state.scope, state.sort, onApply = { scope, sort -> showDisplay = false; viewModel.setDisplay(scope, sort) }, onDismiss = { showDisplay = false })
    }
    details?.let { app -> AppDetailsDialog(app, viewModel) { details = null } }
}

@Composable
private fun AppRow(app: InstalledApp, index: Int, count: Int, focusRequester: FocusRequester?, viewModel: AppsViewModel, context: Context, onDetails: () -> Unit) {
    val version = app.version.ifEmpty { null }?.let { stringResource(R.string.app_version, it) }
    val notes = listOfNotNull(
        if (app.system) stringResource(R.string.app_system) else null,
        if (!app.enabled) stringResource(R.string.app_disabled) else null,
    )
    val openLabel = stringResource(R.string.action_open)
    val detailsLabel = stringResource(R.string.action_details)
    val actions = listOfNotNull(
        RowAction(stringResource(R.string.app_save)) { viewModel.save(app) },
        RowAction(stringResource(R.string.app_share)) { viewModel.share(app) },
        if (app.launchable) RowAction(detailsLabel, onDetails) else null,
        RowAction(stringResource(R.string.app_settings)) { viewModel.openSettings(context, app) },
        if (!app.canUninstall || app.packageName == context.packageName) null
        else RowAction(stringResource(if (app.updatedSystem) R.string.app_uninstall_updates else R.string.app_uninstall)) { viewModel.uninstall(context, app) },
    )
    ItemRow(
        icon = R.drawable.ic_file,
        title = app.label,
        detail = (listOfNotNull(version, SizeFormatter.short(app.bytes)) + notes).joinToString(" · "),
        spoken = positioned((listOfNotNull(app.label, version, SizeFormatter.spoken(app.bytes)) + notes).joinToString(", "), index, count),
        // Sans écran à elle (service, clavier…), une application s'ouvre sur ses détails.
        clickLabel = if (app.launchable) openLabel else detailsLabel,
        onClick = { if (app.launchable) viewModel.open(context, app) else onDetails() },
        actions = actions,
        focusRequester = focusRequester,
        leading = { AppIcon(app, viewModel.apps) },
    )
}

/** Décorative : le nom suffit à TalkBack. Lue à part, pour ne pas retarder la liste. */
@Composable
private fun AppIcon(app: InstalledApp, apps: InstalledApps) {
    val pixels = with(LocalDensity.current) { 32.dp.roundToPx() }
    val image by produceState<ImageBitmap?>(null, app.packageName, app.updatedAt) {
        value = withContext(Dispatchers.IO) { apps.icon(app.packageName, pixels) }?.asImageBitmap()
    }
    val loaded = image
    if (loaded != null) Image(loaded, contentDescription = null, modifier = Modifier.size(32.dp))
    else Icon(painterResource(R.drawable.ic_file), contentDescription = null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
}

@Composable
private fun DisplayDialog(scope: AppScope, sort: AppSort, onApply: (AppScope, AppSort) -> Unit, onDismiss: () -> Unit) {
    var chosenScope by remember { mutableStateOf(scope) }
    var chosenSort by remember { mutableStateOf(sort) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.apps_display_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DialogSubtitle(stringResource(R.string.apps_display_which))
                Column(Modifier.selectableGroup()) {
                    AppScope.entries.forEach { RadioRow(stringResource(it.label()), it == chosenScope) { chosenScope = it } }
                }
                DialogSubtitle(stringResource(R.string.sort_by))
                Column(Modifier.selectableGroup()) {
                    AppSort.entries.forEach { RadioRow(stringResource(it.label()), it == chosenSort) { chosenSort = it } }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(chosenScope, chosenSort) }) { Text(stringResource(R.string.action_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun AppDetailsDialog(app: InstalledApp, viewModel: AppsViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val source by produceState<String?>(null, app.packageName) { value = withContext(Dispatchers.IO) { viewModel.apps.installedBy(app.packageName) } }
    val packageLabel = stringResource(R.string.app_package)
    val copied = stringResource(R.string.app_package_copied)
    val rows = buildList {
        add(DetailRow(stringResource(R.string.details_name), app.label))
        add(DetailRow(stringResource(R.string.app_detail_version), "${app.version} (${app.versionCode})", "${app.version}, numéro ${app.versionCode}"))
        add(DetailRow(stringResource(R.string.app_detail_size), SizeFormatter.short(app.bytes), SizeFormatter.spoken(app.bytes)))
        add(DetailRow(stringResource(R.string.app_detail_installed), DateFormatter.full(app.installedAt)))
        if (app.updatedAt != app.installedAt) add(DetailRow(stringResource(R.string.app_detail_updated), DateFormatter.full(app.updatedAt)))
        source?.let { add(DetailRow(stringResource(R.string.app_detail_source), it)) }
        add(DetailRow(stringResource(R.string.app_detail_parts), app.apks.size.toString()))
        add(DetailRow(stringResource(R.string.app_detail_target), app.targetSdk.toString()))
        add(DetailRow(packageLabel, app.packageName))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                rows.forEach { DetailLine(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        dismissButton = {
            TextButton(onClick = {
                FileOpener.copyToClipboard(context, packageLabel, app.packageName)
                onDismiss()
                viewModel.announcer.announce(copied)
            }) { Text(stringResource(R.string.app_copy_package)) }
        },
    )
}

private fun String.lowercaseFirst() = replaceFirstChar { it.lowercase() }

private fun AppScope.label(): Int = when (this) {
    AppScope.MINE -> R.string.apps_scope_mine
    AppScope.SYSTEM -> R.string.apps_scope_system
    AppScope.ALL -> R.string.apps_scope_all
}

private fun AppSort.label(): Int = when (this) {
    AppSort.NAME -> R.string.apps_sort_name
    AppSort.SIZE -> R.string.apps_sort_size
    AppSort.RECENT -> R.string.apps_sort_recent
}
