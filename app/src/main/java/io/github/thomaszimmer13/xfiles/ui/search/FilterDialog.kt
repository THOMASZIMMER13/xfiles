package io.github.thomaszimmer13.xfiles.ui.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.domain.SearchFilters
import io.github.thomaszimmer13.xfiles.domain.SearchKind
import io.github.thomaszimmer13.xfiles.domain.SearchPeriod
import io.github.thomaszimmer13.xfiles.domain.SearchSize
import io.github.thomaszimmer13.xfiles.ui.explorer.CheckRow
import io.github.thomaszimmer13.xfiles.ui.explorer.DialogSubtitle
import io.github.thomaszimmer13.xfiles.ui.explorer.RadioRow

/**
 * Filtres de la recherche. D'abord « Chercher aussi dans le texte des fichiers », puis trois groupes de choix, chacun
 * sous un titre : on passe de l'un à l'autre par les titres, sans parcourir tous les choix.
 */
@Composable
fun FilterDialog(initial: SearchFilters, onApply: (SearchFilters) -> Unit, onDismiss: () -> Unit) {
    var filters by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filters_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CheckRow(stringResource(R.string.filters_content), filters.content) { filters = filters.copy(content = it) }
                Choices(R.string.filters_kind, SearchKind.entries, filters.kind, SearchKind::label) { filters = filters.copy(kind = it) }
                Choices(R.string.filters_period, SearchPeriod.entries, filters.period, SearchPeriod::label) { filters = filters.copy(period = it) }
                Choices(R.string.filters_size, SearchSize.entries, filters.size, SearchSize::label) { filters = filters.copy(size = it) }
                if (initial != SearchFilters()) {
                    TextButton(onClick = { onApply(SearchFilters()) }) { Text(stringResource(R.string.filters_clear)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(filters) }) { Text(stringResource(R.string.action_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun <T> Choices(title: Int, values: List<T>, selected: T, label: (T) -> Int, onSelect: (T) -> Unit) {
    DialogSubtitle(stringResource(title))
    Column(Modifier.selectableGroup()) {
        values.forEach { value -> RadioRow(stringResource(label(value)), value == selected) { onSelect(value) } }
    }
}

/** « Filtres : images, 7 derniers jours », ou « Filtres : aucun ». */
@Composable
fun filterSummary(filters: SearchFilters): String {
    val parts = buildList {
        if (filters.kind != SearchKind.ALL) add(stringResource(filters.kind.label()))
        if (filters.period != SearchPeriod.ANY) add(stringResource(filters.period.label()))
        if (filters.size != SearchSize.ANY) add(stringResource(filters.size.label()))
        if (filters.content) add(stringResource(R.string.filters_content_short))
    }.map { it.replaceFirstChar { c -> c.lowercase() } }
    return stringResource(R.string.filters_summary, parts.joinToString(", ").ifEmpty { stringResource(R.string.filters_none) })
}

private fun SearchKind.label(): Int = when (this) {
    SearchKind.ALL -> R.string.filter_kind_all
    SearchKind.FOLDERS -> R.string.section_folders
    SearchKind.DOCUMENTS -> R.string.category_documents
    SearchKind.IMAGES -> R.string.category_images
    SearchKind.VIDEOS -> R.string.category_videos
    SearchKind.AUDIO -> R.string.category_audio
    SearchKind.ARCHIVES -> R.string.category_archives
    SearchKind.APPS -> R.string.category_apk
}

private fun SearchPeriod.label(): Int = when (this) {
    SearchPeriod.ANY -> R.string.filter_period_any
    SearchPeriod.TODAY -> R.string.filter_period_today
    SearchPeriod.WEEK -> R.string.filter_period_week
    SearchPeriod.MONTH -> R.string.filter_period_month
    SearchPeriod.YEAR -> R.string.filter_period_year
    SearchPeriod.OLDER -> R.string.filter_period_older
}

private fun SearchSize.label(): Int = when (this) {
    SearchSize.ANY -> R.string.filter_size_any
    SearchSize.SMALL -> R.string.filter_size_small
    SearchSize.MEDIUM -> R.string.filter_size_medium
    SearchSize.LARGE -> R.string.filter_size_large
    SearchSize.HUGE -> R.string.filter_size_huge
}
