package io.github.thomaszimmer13.xfiles.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import io.github.thomaszimmer13.xfiles.ui.components.positioned
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.a11y.FileDescriptions
import io.github.thomaszimmer13.xfiles.ui.components.ItemRow
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.components.itemIcon
import io.github.thomaszimmer13.xfiles.ui.components.rememberFileLauncher
import io.github.thomaszimmer13.xfiles.ui.files.FileActionsDialogs
import io.github.thomaszimmer13.xfiles.ui.files.FileFocusEffect
import io.github.thomaszimmer13.xfiles.ui.files.FileSelectionBar
import io.github.thomaszimmer13.xfiles.ui.files.SelectionTopBar
import io.github.thomaszimmer13.xfiles.ui.files.rememberFileRowContext
import java.io.File

/**
 * Recherche par nom. Ordre de balayage : Retour → titre (« Rechercher dans Documents ») → Sélectionner
 * → champ de recherche → nombre de résultats → résultats → message d'état.
 * Chaque résultat a les actions de l'Explorer ; en mode sélection, le champ est masqué et les résultats
 * deviennent des cases à cocher.
 * Le champ reçoit le focus à l'ouverture ; le résultat est annoncé après une pause de frappe.
 *
 * @param scope dossier où chercher (sous-dossiers compris) ; null = tous les emplacements.
 */
@Composable
fun SearchScreen(
    scope: String?,
    onOpen: (String) -> Unit,
    onReveal: (String) -> Unit,
    onBack: () -> Unit,
    viewModel: SearchViewModel = viewModel(),
) {
    LaunchedEffect(scope) { viewModel.setScope(scope) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    val launcher = rememberFileLauncher(onRoute = onOpen, onProblem = { viewModel.announcer.announce(it) })
    val keyboard = LocalSoftwareKeyboardController.current

    val title = stringResource(R.string.action_search)
    val spokenTitle = if (scope == null) stringResource(R.string.search_everywhere) else stringResource(R.string.search_in, File(scope).name)
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }

    val actions = viewModel.actions
    val actionsState by actions.state.collectAsStateWithLifecycle()
    val row = rememberFileRowContext(actions, launcher, onOpen, onReveal)
    BackHandler(enabled = actionsState.selecting) { actions.endSelection(moveFocusToTitle = false) }
    val titleFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var focusedPath by remember { mutableStateOf<String?>(null) }
    FileFocusEffect(
        actions, listState, titleFocus, rowFocus,
        indexOf = { p -> state.results.orEmpty().indexOfFirst { it.item.path == p } },
        onItem = { focusedPath = it },
        listKey = state.results,
    )
    val openLabel = stringResource(R.string.action_open)
    var showFilters by remember { mutableStateOf(false) }
    if (showFilters) {
        FilterDialog(state.filters, onApply = { showFilters = false; viewModel.setFilters(it) }, onDismiss = { showFilters = false })
    }

    Column(Modifier.fillMaxSize()) {
        if (actionsState.selecting) {
            SelectionTopBar(actions, state.results.orEmpty().size, titleFocus)
        } else {
            XFilesTopBar(
                title = title,
                spokenTitle = spokenTitle,
                onBack = onBack,
                titleFocus = titleFocus,
                actions = {
                    if (!state.results.isNullOrEmpty()) {
                        IconButton(onClick = { actions.startSelection() }) {
                            Icon(painterResource(R.drawable.ic_select), contentDescription = stringResource(R.string.action_select))
                        }
                    }
                },
            )
        }
        if (!actionsState.selecting) OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            label = { Text(stringResource(R.string.search_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .focusRequester(fieldFocus),
        )
        if (!actionsState.selecting) {
            TextButton(onClick = { showFilters = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(filterSummary(state.filters)) }
            // Chercher dans le texte peut durer : on peut s'arrêter à ce qui est déjà trouvé.
            if (state.searching && state.filters.content) {
                TextButton(onClick = viewModel::stop, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.remote_search_stop)) }
            }
        }
        val results = state.results
        val summary = when {
            state.searching -> stringResource(R.string.search_running)
            results == null -> null
            state.truncated -> stringResource(R.string.search_truncated, results.size)
            results.isEmpty() -> stringResource(R.string.search_none)
            else -> pluralStringResource(R.plurals.search_count, results.size, results.size)
        }
        if (summary != null && !actionsState.selecting) {
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        Box(Modifier.weight(1f)) {
            if (results.isNullOrEmpty()) {
                if (results == null && !state.searching) {
                    Text(
                        stringResource(R.string.search_hint),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxSize().padding(24.dp).align(Alignment.Center),
                    )
                }
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(results, key = { _, it -> it.item.path }) { index, result ->
                        val item = result.item
                        val where = result.parents.joinToString(", ")
                        val excerpt = result.excerpt?.let { stringResource(R.string.search_excerpt, it) }
                        ItemRow(
                            icon = itemIcon(item.name, item.isDirectory),
                            title = item.name,
                            detail = listOf(FileDescriptions.visibleDetail(item), result.parents.joinToString(" › ")).filter { it.isNotEmpty() }.joinToString(" · ") + excerpt?.let { "\n" + it }.orEmpty(),
                            spoken = positioned(
                                FileDescriptions.spoken(item) + (if (where.isNotEmpty()) ", " + stringResource(R.string.favorite_in, where) else "") + excerpt?.let { ", $it" }.orEmpty(),
                                index,
                                results.size,
                            ),
                            clickLabel = openLabel,
                            onClick = { launcher.open(item.path, item.name, item.isDirectory) },
                            actions = row.rowActions(item, actionsState.favorites),
                            focusRequester = if (item.path == focusedPath) rowFocus else null,
                            selecting = actionsState.selecting,
                            selected = item.path in actionsState.selected,
                            onToggle = { actions.toggleSelection(item) },
                        )
                    }
                }
            }
        }
        if (actionsState.selecting) FileSelectionBar(actions, row)
        StatusMessage(announcement)
    }

    FileActionsDialogs(actions)
}
