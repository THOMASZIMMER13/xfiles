package io.github.thomaszimmer13.xfiles.ui.tags

import android.app.Application
import android.media.MediaScannerConnection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.media.Id3Fields
import io.github.thomaszimmer13.xfiles.data.media.Id3Tags
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.ui.components.Announcer
import io.github.thomaszimmer13.xfiles.ui.components.FocusOnceEffect
import io.github.thomaszimmer13.xfiles.ui.components.StatusMessage
import io.github.thomaszimmer13.xfiles.ui.components.XFilesTopBar
import io.github.thomaszimmer13.xfiles.ui.explorer.CheckRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.InterruptedIOException

/** Fichiers dont on va modifier les informations, posés avant d'ouvrir l'écran ; un numéro par demande. */
class PendingTags {
    @Volatile var paths: List<String> = emptyList()
        private set

    @Volatile private var generation = 0

    @Synchronized fun set(items: List<String>): Int {
        paths = items
        return ++generation
    }

    companion object {
        /** Seuls les MP3 : les autres formats rangent leurs informations autrement. */
        fun canEdit(name: String): Boolean = name.endsWith(".mp3", ignoreCase = true)
    }
}

/** Un champ du formulaire : comment le lire et l'écrire dans [Id3Fields]. */
enum class TagField(val label: Int, val get: (Id3Fields) -> String, val set: (Id3Fields, String) -> Id3Fields, val numeric: Boolean = false) {
    TITLE(R.string.tag_title, Id3Fields::title, { f, v -> f.copy(title = v) }),
    ARTIST(R.string.tag_artist, Id3Fields::artist, { f, v -> f.copy(artist = v) }),
    ALBUM(R.string.tag_album, Id3Fields::album, { f, v -> f.copy(album = v) }),
    ALBUM_ARTIST(R.string.tag_album_artist, Id3Fields::albumArtist, { f, v -> f.copy(albumArtist = v) }),
    TRACK(R.string.tag_track, Id3Fields::track, { f, v -> f.copy(track = v) }),
    DISC(R.string.tag_disc, Id3Fields::disc, { f, v -> f.copy(disc = v) }),
    YEAR(R.string.tag_year, Id3Fields::year, { f, v -> f.copy(year = v) }, numeric = true),
    GENRE(R.string.tag_genre, Id3Fields::genre, { f, v -> f.copy(genre = v) }),
    COMPOSER(R.string.tag_composer, Id3Fields::composer, { f, v -> f.copy(composer = v) }),
    COMMENT(R.string.tag_comment, Id3Fields::comment, { f, v -> f.copy(comment = v) }),
}

data class TagsUiState(
    val loading: Boolean = true,
    /** Fichiers lisibles, avec leurs informations actuelles. */
    val files: List<Pair<String, Id3Fields>> = emptyList(),
    /** Fichiers qui ne sont pas de vrais MP3, ou abîmés : laissés tranquilles. */
    val unreadable: Int = 0,
    /** Valeurs tapées ; un champ absent n'est pas modifié. */
    val typed: Map<TagField, String> = emptyMap(),
    /** Plusieurs fichiers : piste 1, 2, 3… dans l'ordre de la liste. */
    val number: Boolean = false,
    val done: Boolean = false,
) {
    /** Valeur commune à tous les fichiers, ou null si elles diffèrent. */
    fun common(field: TagField): String? = files.map { field.get(it.second) }.distinct().singleOrNull()

    fun value(field: TagField): String = typed[field] ?: common(field).orEmpty()

    /** Informations à écrire dans le fichier numéro [index]. */
    fun result(index: Int): Id3Fields {
        val written = typed.entries.fold(files[index].second) { fields, (field, value) -> field.set(fields, value.trim()) }
        return if (number) written.copy(track = "${index + 1}/${files.size}") else written
    }
}

class TagsViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as XFilesApplication).container
    private val _state = MutableStateFlow(TagsUiState())
    val state: StateFlow<TagsUiState> = _state.asStateFlow()
    val announcer = Announcer(viewModelScope)
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        val paths = container.pendingTags.paths
        viewModelScope.launch {
            val read = runInterruptible(Dispatchers.IO) {
                paths.mapNotNull { path -> runCatching { path to Id3Tags.read(File(path)) }.getOrNull() }
            }
            _state.update { it.copy(loading = false, files = read, unreadable = paths.size - read.size) }
        }
    }

    fun type(field: TagField, value: String) = _state.update {
        // Retour à la valeur d'origine : le champ n'est plus « modifié ».
        it.copy(typed = if (value == it.common(field) || (value.isEmpty() && it.common(field) == null)) it.typed - field else it.typed + (field to value))
    }

    fun setNumber(value: Boolean) = _state.update { it.copy(number = value) }

    /** Écrit les fichiers modifiés, un par un, dans la file commune ; l'écran se ferme tout de suite. */
    fun save() {
        val s = _state.value
        val app = getApplication<Application>()
        val work = s.files.mapIndexedNotNull { i, (path, old) -> s.result(i).takeIf { it != old }?.let { File(path) to it } }
        if (work.isEmpty()) return announcer.announce(app.getString(R.string.tags_unchanged))
        val res = app.resources
        val label = if (work.size == 1) app.getString(R.string.tags_saving, work[0].first.name) else res.getQuantityString(R.plurals.tags_saving_many, work.size, work.size)
        val started = container.transfers.launchRemote(
            label,
            onError = { e -> app.getString(if (isFull(e)) R.string.remote_error_no_space else R.string.tags_failed, work[0].first.name) },
            key = listOf("etiquettes", work.map { it.first.path }),
        ) { report ->
            val total = work.sumOf { it.first.length() }
            var before = 0L
            var failed = 0
            for ((file, fields) in work) {
                val size = file.length()
                try {
                    runInterruptible(Dispatchers.IO) {
                        if (size + DiskLimits.MARGIN > file.parentFile!!.usableSpace) throw FileOperationException(FileOperationException.Reason.NO_SPACE, file.path)
                        container.transfer.writeSafely(file) { tmp -> Id3Tags.write(file, fields, tmp) { done, _ -> report(before + done, total) } }
                    }
                    MediaScannerConnection.scanFile(app, arrayOf(file.path), null, null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InterruptedIOException) {
                    throw e
                } catch (e: Exception) {
                    // Un seul fichier, ou plus de place : la raison est dite. Sinon, compté dans le bilan.
                    if (work.size == 1 || isFull(e)) throw e
                    failed++
                }
                before += size
            }
            val saved = work.size - failed
            listOfNotNull(
                when {
                    saved == 0 -> null
                    work.size == 1 -> app.getString(R.string.tags_saved, work[0].first.name)
                    else -> res.getQuantityString(R.plurals.tags_saved_many, saved, saved)
                },
                if (failed > 0) res.getQuantityString(R.plurals.op_failures, failed, failed) else null,
            ).joinToString(" ")
        }
        if (started) _state.update { it.copy(done = true) } else announcer.announce(app.getString(R.string.transfer_busy))
    }

    private fun isFull(e: Throwable) = (e as? FileOperationException)?.reason == FileOperationException.Reason.NO_SPACE || DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE
}

/**
 * Informations d'un ou de plusieurs MP3. Ordre de balayage : Retour → titre → champs → Enregistrer.
 * Pour plusieurs fichiers, un champ dont les valeurs diffèrent le dit dans son libellé et reste vide : il n'est changé
 * que si l'on y écrit quelque chose.
 */
@Composable
fun TagsScreen(generation: Int, onBack: () -> Unit, viewModel: TagsViewModel = viewModel(key = "etiquettes:$generation")) {
    LaunchedEffect(Unit) { viewModel.load() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val announcement by viewModel.announcer.message.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) { if (state.done) onBack() }
    val titleFocus = remember { FocusRequester() }
    FocusOnceEffect(ready = !state.loading) { titleFocus.requestFocus() }
    val count = state.files.size
    val spoken = when (count) {
        0 -> stringResource(R.string.tags_screen)
        1 -> stringResource(R.string.tags_screen_one, File(state.files[0].first).name)
        else -> pluralStringResource(R.plurals.tags_screen_many, count, count)
    }
    Column(Modifier.fillMaxSize()) {
        XFilesTopBar(title = stringResource(R.string.tags_screen), spokenTitle = spoken, onBack = onBack, titleFocus = titleFocus)
        StatusMessage(announcement)
        if (state.loading) {
            Text(stringResource(R.string.tags_loading), modifier = Modifier.padding(16.dp))
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (state.unreadable > 0) Text(pluralStringResource(R.plurals.tags_unreadable, state.unreadable, state.unreadable), modifier = Modifier.padding(bottom = 8.dp))
            if (count == 0) return@Column
            if (count > 1) {
                Text(stringResource(R.string.tags_many_help), modifier = Modifier.padding(bottom = 8.dp))
                CheckRow(stringResource(R.string.tags_number), state.number, viewModel::setNumber)
            }
            TagField.entries.forEach { field ->
                if (field == TagField.TRACK && state.number) return@forEach
                val label = stringResource(field.label)
                OutlinedTextField(
                    value = state.value(field),
                    onValueChange = { viewModel.type(field, it) },
                    label = { Text(if (state.common(field) == null) stringResource(R.string.tags_differ, label) else label) },
                    singleLine = field != TagField.COMMENT,
                    keyboardOptions = if (field.numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
            Button(onClick = viewModel::save, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 56.dp)) { Text(stringResource(R.string.action_save)) }
        }
    }
}
