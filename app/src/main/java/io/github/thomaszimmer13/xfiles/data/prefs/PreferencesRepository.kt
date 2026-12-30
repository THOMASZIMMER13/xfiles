package io.github.thomaszimmer13.xfiles.data.prefs

import io.github.thomaszimmer13.xfiles.data.fs.Ephemeral
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.thomaszimmer13.xfiles.domain.SortKey
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Fichier abîmé (coupure de courant) : réglages par défaut, plutôt qu'un plantage à chaque démarrage.
private val Context.dataStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { androidx.datastore.preferences.core.emptyPreferences() },
)

/** Tri appliqué à un dossier ; [own] : c'est le sien, et non le tri [general]. */
data class FolderSort(val options: SortOptions, val own: Boolean, val general: SortOptions)

/** Dossier [path] favori sur le serveur ou compte [serverId]. */
data class RemoteFavorite(val serverId: String, val path: String)

/** Réglages persistants : tri, fichiers cachés, favoris (dossiers et fichiers), fichiers ouverts récemment. */
class PreferencesRepository(private val context: Context) {

    private object Keys {
        val SORT_KEY = stringPreferencesKey("sort_key")
        val SORT_DESCENDING = booleanPreferencesKey("sort_descending")
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden")
        /** Tri propre à un dossier : lignes « dossier\tcritère\tsens », le plus récent d'abord. */
        val FOLDER_SORTS = stringPreferencesKey("folder_sorts")
        /** Dossiers favoris sur les serveurs : lignes « serveur\tchemin ». */
        val REMOTE_FAVORITES = stringPreferencesKey("remote_favorites")
        /** Chemins séparés par des retours à la ligne, dans l'ordre d'ajout. */
        val FAVORITE_FOLDERS = stringPreferencesKey("favorite_folders")
        /** Fichiers ouverts depuis XFiles : « chemin<TAB>date » par ligne, le plus récent d'abord. */
        val RECENT_FILES = stringPreferencesKey("recent_files")
        val CONFIRM_TRASH = booleanPreferencesKey("confirm_trash")
        /** Dossiers parcourus : même format que [RECENT_FILES]. */
        val RECENT_FOLDERS = stringPreferencesKey("recent_folders")
        val ANNOUNCE_POSITION = booleanPreferencesKey("announce_position")
        val FEEDBACK_SOUNDS = booleanPreferencesKey("feedback_sounds")
        val BUILTIN_PLAYER = booleanPreferencesKey("builtin_player")
        val SKIP_BACK = intPreferencesKey("skip_back_seconds")
        val SKIP_FORWARD = intPreferencesKey("skip_forward_seconds")
        val READ_SUBTITLES = booleanPreferencesKey("read_subtitles")
        /** Positions de reprise : lignes « chemin\tposition ». */
        val RESUME_POSITIONS = stringPreferencesKey("resume_positions")
        val AUTO_UPDATE_CHECK = booleanPreferencesKey("auto_update_check")
        val LAST_UPDATE_CHECK = longPreferencesKey("last_update_check")
        val BUILTIN_DOCUMENTS = booleanPreferencesKey("builtin_documents")
        val DOC_TEXT_SCALE = stringPreferencesKey("doc_text_scale")
        /** Position de lecture des documents : lignes « chemin\tbloc ». */
        val DOC_POSITIONS = stringPreferencesKey("doc_positions")
        val EXPLORER_TABS = booleanPreferencesKey("explorer_tabs")
        val DUAL_PANE = booleanPreferencesKey("dual_pane")
        val WEB_CAN_WRITE = booleanPreferencesKey("web_can_write")
        val SHIZUKU_IN_EXPLORER = booleanPreferencesKey("shizuku_in_explorer")
    }

    /** Accès depuis un ordinateur : il peut aussi ajouter, renommer et mettre à la corbeille (activé par défaut). */
    val webCanWrite: Flow<Boolean> = context.dataStore.data.map { it[Keys.WEB_CAN_WRITE] ?: true }.distinctUntilChanged()

    suspend fun setWebCanWrite(value: Boolean) {
        context.dataStore.edit { it[Keys.WEB_CAN_WRITE] = value }
    }

    /** « Données des applications » (Shizuku) dans la racine de l'Explorer (désactivé par défaut). */
    val shizukuInExplorer: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHIZUKU_IN_EXPLORER] ?: false }.distinctUntilChanged()

    suspend fun setShizukuInExplorer(value: Boolean) {
        context.dataStore.edit { it[Keys.SHIZUKU_IN_EXPLORER] = value }
    }

    /** Onglets dans l'Explorer, comme dans un navigateur (désactivé par défaut). */
    val explorerTabs: Flow<Boolean> = context.dataStore.data.map { it[Keys.EXPLORER_TABS] ?: false }.distinctUntilChanged()

    suspend fun setExplorerTabs(value: Boolean) {
        context.dataStore.edit { it[Keys.EXPLORER_TABS] = value }
    }

    /** Deux dossiers affichés ensemble dans l'Explorer (désactivé par défaut). */
    val dualPane: Flow<Boolean> = context.dataStore.data.map { it[Keys.DUAL_PANE] ?: false }.distinctUntilChanged()

    suspend fun setDualPane(value: Boolean) {
        context.dataStore.edit { it[Keys.DUAL_PANE] = value }
    }

    /** Ouvrir les documents (txt, PDF, Word…) dans le lecteur intégré (activé par défaut). */
    /** Chercher une mise à jour d'XFiles une fois par jour, à l'ouverture (désactivé au départ). */
    val autoUpdateCheck: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_UPDATE_CHECK] ?: false }.distinctUntilChanged()

    suspend fun setAutoUpdateCheck(value: Boolean) = context.dataStore.edit { it[Keys.AUTO_UPDATE_CHECK] = value }.let { }

    val lastUpdateCheck: Flow<Long> = context.dataStore.data.map { it[Keys.LAST_UPDATE_CHECK] ?: 0L }.distinctUntilChanged()

    suspend fun setLastUpdateCheck(value: Long) = context.dataStore.edit { it[Keys.LAST_UPDATE_CHECK] = value }.let { }

    val builtinDocuments: Flow<Boolean> = context.dataStore.data.map { it[Keys.BUILTIN_DOCUMENTS] ?: true }.distinctUntilChanged()

    suspend fun setBuiltinDocuments(value: Boolean) = context.dataStore.edit { it[Keys.BUILTIN_DOCUMENTS] = value }.let { }

    /** Taille du texte des documents : 1, 1,3 ou 1,6 fois. */
    val docTextScale: Flow<Float> = context.dataStore.data.map { it[Keys.DOC_TEXT_SCALE]?.toFloatOrNull() ?: 1f }.distinctUntilChanged()

    suspend fun setDocTextScale(value: Float) = context.dataStore.edit { it[Keys.DOC_TEXT_SCALE] = value.toString() }.let { }

    val docPositions: Flow<Map<String, Int>> = context.dataStore.data.map { prefs ->
        prefs[Keys.DOC_POSITIONS].orEmpty().lines().mapNotNull { line ->
            val path = line.substringBefore('\t', "")
            val index = line.substringAfter('\t', "").toIntOrNull()
            if (path.isEmpty() || index == null) null else path to index
        }.toMap()
    }.distinctUntilChanged()

    /** Mémorise le bloc où reprendre la lecture de [path] (0 ou null : oublier). */
    suspend fun setDocPosition(path: String, index: Int?) {
        if (ephemeral(path)) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.DOC_POSITIONS].orEmpty().lines().filter { it.isNotEmpty() && it.substringBefore('\t') != path }
            val updated = (if (index != null && index > 0) listOf("$path\t$index") else emptyList()) + current
            prefs[Keys.DOC_POSITIONS] = updated.take(MAX_RESUME).joinToString("\n")
        }
    }

    /** Réglages du lecteur intégré. */
    data class PlayerSettings(
        val builtin: Boolean = true,
        val skipBackSeconds: Int = 10,
        val skipForwardSeconds: Int = 30,
        val readSubtitles: Boolean = false,
    )

    val playerSettings: Flow<PlayerSettings> = context.dataStore.data.map {
        PlayerSettings(
            builtin = it[Keys.BUILTIN_PLAYER] ?: true,
            skipBackSeconds = it[Keys.SKIP_BACK] ?: 10,
            skipForwardSeconds = it[Keys.SKIP_FORWARD] ?: 30,
            readSubtitles = it[Keys.READ_SUBTITLES] ?: false,
        )
    }.distinctUntilChanged()

    suspend fun setBuiltinPlayer(value: Boolean) = context.dataStore.edit { it[Keys.BUILTIN_PLAYER] = value }.let { }
    suspend fun setSkipBack(seconds: Int) = context.dataStore.edit { it[Keys.SKIP_BACK] = seconds }.let { }
    suspend fun setSkipForward(seconds: Int) = context.dataStore.edit { it[Keys.SKIP_FORWARD] = seconds }.let { }
    suspend fun setReadSubtitles(value: Boolean) = context.dataStore.edit { it[Keys.READ_SUBTITLES] = value }.let { }

    /** Position où reprendre [path] (millisecondes), ou null. */
    val resumePositions: Flow<Map<String, Long>> = context.dataStore.data.map { prefs ->
        prefs[Keys.RESUME_POSITIONS].orEmpty().lines().mapNotNull { line ->
            val path = line.substringBefore('\t', "")
            val pos = line.substringAfter('\t', "").toLongOrNull()
            if (path.isEmpty() || pos == null) null else path to pos
        }.toMap()
    }.distinctUntilChanged()

    /** Mémorise (ou oublie, si [positionMs] est null) la position de reprise de [path]. */
    suspend fun setResumePosition(path: String, positionMs: Long?) {
        if (ephemeral(path)) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.RESUME_POSITIONS].orEmpty().lines().filter { it.isNotEmpty() && it.substringBefore('\t') != path }
            val updated = (if (positionMs != null) listOf("$path\t$positionMs") else emptyList()) + current
            prefs[Keys.RESUME_POSITIONS] = updated.take(MAX_RESUME).joinToString("\n")
        }
    }

    /** Ajouter « 3 sur 12 » à la lecture de chaque élément de liste (activé par défaut). */
    val announcePosition: Flow<Boolean> = context.dataStore.data.map { it[Keys.ANNOUNCE_POSITION] ?: true }.distinctUntilChanged()

    suspend fun setAnnouncePosition(value: Boolean) {
        context.dataStore.edit { it[Keys.ANNOUNCE_POSITION] = value }
    }

    /** Petits sons à la fin des opérations : réussite, échec (activé par défaut). */
    val feedbackSounds: Flow<Boolean> = context.dataStore.data.map { it[Keys.FEEDBACK_SOUNDS] ?: true }.distinctUntilChanged()

    suspend fun setFeedbackSounds(value: Boolean) {
        context.dataStore.edit { it[Keys.FEEDBACK_SOUNDS] = value }
    }

    /** Dossiers ouverts récemment, le plus récent d'abord. */
    val recentFolders: Flow<List<RecentEntry>> = context.dataStore.data.map { prefs ->
        parseRecents(prefs[Keys.RECENT_FOLDERS])
    }.distinctUntilChanged()

    suspend fun recordFolder(path: String, now: Long = System.currentTimeMillis()) {
        context.dataStore.edit { prefs ->
            val list = listOf(RecentEntry(path, now)) + parseRecents(prefs[Keys.RECENT_FOLDERS]).filter { it.path != path }
            prefs[Keys.RECENT_FOLDERS] = formatRecents(list.take(MAX_RECENT_FOLDERS))
        }
    }

    suspend fun removeRecentFolder(path: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.RECENT_FOLDERS] = formatRecents(parseRecents(prefs[Keys.RECENT_FOLDERS]).filter { it.path != path })
        }
    }

    /** Demander confirmation avant de mettre à la corbeille (activé par défaut). */
    val confirmTrash: Flow<Boolean> = context.dataStore.data.map { it[Keys.CONFIRM_TRASH] ?: true }.distinctUntilChanged()

    suspend fun setConfirmTrash(value: Boolean) {
        context.dataStore.edit { it[Keys.CONFIRM_TRASH] = value }
    }

    suspend fun setShowHidden(value: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_HIDDEN] = value }
    }

    /** Fichier ouvert récemment depuis XFiles. */
    data class RecentEntry(val path: String, val openedAt: Long)

    val recentFiles: Flow<List<RecentEntry>> = context.dataStore.data.map { prefs ->
        parseRecents(prefs[Keys.RECENT_FILES])
    }.distinctUntilChanged()

    suspend fun recordOpened(path: String, now: Long = System.currentTimeMillis()) {
        // Copie de passage (coffre, serveur, aperçu) : son nom ne doit pas survivre à la fermeture (N-05).
        if (ephemeral(path)) return
        context.dataStore.edit { prefs ->
            val list = listOf(RecentEntry(path, now)) + parseRecents(prefs[Keys.RECENT_FILES]).filter { it.path != path }
            prefs[Keys.RECENT_FILES] = formatRecents(list.take(MAX_RECENTS))
        }
    }

    private fun ephemeral(path: String) = Ephemeral.isEphemeral(path, context.cacheDir)

    /**
     * Oublie tout ce qui désigne une copie de passage (Récents, positions de lecture) : entrées écrites
     * avant le correctif N-05, ou par une ancienne version. Appelé au démarrage et à la fermeture des coffres.
     */
    suspend fun forgetEphemeral() {
        context.dataStore.edit { prefs ->
            for (key in listOf(Keys.RECENT_FILES, Keys.RECENT_FOLDERS)) {
                prefs[key]?.let { raw -> prefs[key] = formatRecents(parseRecents(raw).filter { !ephemeral(it.path) }) }
            }
            for (key in listOf(Keys.DOC_POSITIONS, Keys.RESUME_POSITIONS)) {
                prefs[key]?.let { raw ->
                    prefs[key] = raw.lines().filter { it.isNotEmpty() && !ephemeral(it.substringBefore('\t')) }.joinToString("\n")
                }
            }
        }
    }

    suspend fun removeRecent(path: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.RECENT_FILES] = formatRecents(parseRecents(prefs[Keys.RECENT_FILES]).filter { it.path != path })
        }
    }

    suspend fun clearRecents() {
        context.dataStore.edit {
            it.remove(Keys.RECENT_FILES)
            it.remove(Keys.RECENT_FOLDERS)
        }
    }

    private fun parseRecents(raw: String?): List<RecentEntry> = raw.orEmpty().split('\n').mapNotNull { line ->
        val tab = line.lastIndexOf('\t')
        if (tab <= 0) null else line.substring(tab + 1).toLongOrNull()?.let { RecentEntry(line.substring(0, tab), it) }
    }

    private fun formatRecents(list: List<RecentEntry>) = list.joinToString("\n") { "${it.path}\t${it.openedAt}" }

    /** Tri général, celui des dossiers qui n'ont pas le leur ([sortFor]). */
    val sortOptions: Flow<SortOptions> = context.dataStore.data.map(::sortOf).distinctUntilChanged()

    private fun sortOf(prefs: androidx.datastore.preferences.core.Preferences) = SortOptions(
        key = prefs[Keys.SORT_KEY]?.let { runCatching { SortKey.valueOf(it) }.getOrNull() } ?: SortKey.NAME,
        descending = prefs[Keys.SORT_DESCENDING] ?: false,
        showHidden = prefs[Keys.SHOW_HIDDEN] ?: false,
    )

    suspend fun setSortOptions(options: SortOptions) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SORT_KEY] = options.key.name
            prefs[Keys.SORT_DESCENDING] = options.descending
            prefs[Keys.SHOW_HIDDEN] = options.showHidden
        }
    }

    /**
     * Tri du dossier [folder] (chemin local, ou [remoteFolder]) : le sien s'il en a un, sinon le tri général.
     * « Fichiers cachés » reste commun à tous les dossiers.
     */
    fun sortFor(folder: String): Flow<FolderSort> = context.dataStore.data.map { prefs ->
        val general = sortOf(prefs)
        val own = parseSorts(prefs[Keys.FOLDER_SORTS])[folder]
        FolderSort(own?.copy(showHidden = general.showHidden) ?: general, own = own != null, general = general)
    }.distinctUntilChanged()

    /** Applique [options] : à [folder] seulement si [onlyHere], sinon au tri général ([folder] perd alors le sien). */
    suspend fun setSortFor(folder: String, options: SortOptions, onlyHere: Boolean) {
        context.dataStore.edit { prefs ->
            val sorts = parseSorts(prefs[Keys.FOLDER_SORTS])
            sorts.remove(folder)
            prefs[Keys.SHOW_HIDDEN] = options.showHidden
            if (onlyHere) {
                prefs[Keys.FOLDER_SORTS] = formatSorts(mapOf(folder to options) + sorts)
            } else {
                prefs[Keys.FOLDER_SORTS] = formatSorts(sorts)
                prefs[Keys.SORT_KEY] = options.key.name
                prefs[Keys.SORT_DESCENDING] = options.descending
            }
        }
    }

    private fun parseSorts(raw: String?): LinkedHashMap<String, SortOptions> {
        val sorts = LinkedHashMap<String, SortOptions>()
        raw.orEmpty().split('\n').forEach { line ->
            val parts = line.split('\t')
            if (parts.size != 3) return@forEach
            val key = runCatching { SortKey.valueOf(parts[1]) }.getOrNull() ?: return@forEach
            sorts[unescape(parts[0])] = SortOptions(key, parts[2] == "1")
        }
        return sorts
    }

    /** Un nom peut contenir un retour à la ligne ou une tabulation, qui séparent ici les lignes et les champs. */
    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    private fun unescape(s: String) = Regex("""\\(.)""").replace(s) { m -> when (m.groupValues[1]) { "n" -> "\n"; "t" -> "\t"; else -> m.groupValues[1] } }

    private fun formatSorts(sorts: Map<String, SortOptions>) = sorts.entries.take(MAX_FOLDER_SORTS)
        .joinToString("\n") { (folder, o) -> "${escape(folder)}\t${o.key.name}\t${if (o.descending) 1 else 0}" }

    /** Dossiers favoris sur les serveurs et comptes en ligne, dans l'ordre d'ajout. */
    val remoteFavorites: Flow<List<RemoteFavorite>> = context.dataStore.data.map { parseRemoteFavorites(it[Keys.REMOTE_FAVORITES]) }.distinctUntilChanged()

    private fun parseRemoteFavorites(raw: String?) = raw.orEmpty().split('\n').mapNotNull { line ->
        val tab = line.indexOf('\t')
        if (tab <= 0) null else RemoteFavorite(line.substring(0, tab), unescape(line.substring(tab + 1)))
    }

    /** Ajoute ou retire ; renvoie vrai si le dossier est désormais favori. */
    suspend fun toggleRemoteFavorite(favorite: RemoteFavorite): Boolean {
        var added = false
        editRemoteFavorites { list -> if (favorite in list) list - favorite else (list + favorite).also { added = true } }
        return added
    }

    suspend fun removeRemoteFavorite(favorite: RemoteFavorite) = editRemoteFavorites { it - favorite }

    /** Dossier renommé ou déplacé sur un serveur : favoris et tris suivent. */
    suspend fun onRemotePathRenamed(serverId: String, oldPath: String, newPath: String) {
        fun follow(path: String) = if (path == oldPath || path.startsWith("$oldPath/")) newPath + path.removePrefix(oldPath) else path
        editRemoteFavorites { list -> list.map { if (it.serverId == serverId) it.copy(path = follow(it.path)) else it } }
        val prefix = remoteFolder(serverId, "")
        context.dataStore.edit { prefs ->
            val raw = prefs[Keys.FOLDER_SORTS] ?: return@edit
            prefs[Keys.FOLDER_SORTS] = formatSorts(parseSorts(raw).mapKeys { (k, _) -> if (k.startsWith(prefix)) prefix + follow(k.removePrefix(prefix)) else k })
        }
    }

    /** Serveur supprimé : plus rien ne le mentionne. */
    suspend fun forgetServer(serverId: String) {
        editRemoteFavorites { list -> list.filterNot { it.serverId == serverId } }
        val prefix = remoteFolder(serverId, "")
        context.dataStore.edit { prefs ->
            prefs[Keys.FOLDER_SORTS]?.let { raw -> prefs[Keys.FOLDER_SORTS] = formatSorts(parseSorts(raw).filterKeys { !it.startsWith(prefix) }) }
        }
    }

    private suspend fun editRemoteFavorites(change: (List<RemoteFavorite>) -> List<RemoteFavorite>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.REMOTE_FAVORITES] = change(parseRemoteFavorites(prefs[Keys.REMOTE_FAVORITES]))
                .distinct().joinToString("\n") { "${it.serverId}\t${escape(it.path)}" }
        }
    }

    val favoriteFolders: Flow<List<String>> = context.dataStore.data.map { prefs ->
        prefs[Keys.FAVORITE_FOLDERS].orEmpty().split('\n').filter { it.isNotEmpty() }
    }.distinctUntilChanged()

    /** Ajoute ou retire un dossier des favoris ; renvoie true s'il est désormais favori. */
    suspend fun toggleFavorite(path: String): Boolean {
        var nowFavorite = false
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_FOLDERS].orEmpty().split('\n').filter { it.isNotEmpty() }
            val updated = if (path in current) {
                current - path
            } else {
                nowFavorite = true
                current + path
            }
            prefs[Keys.FAVORITE_FOLDERS] = updated.joinToString("\n")
        }
        return nowFavorite
    }

    /** Retire [path] des favoris s'il y est (sans jamais l'ajouter, contrairement à [toggleFavorite]). */
    suspend fun removeFavorite(path: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_FOLDERS].orEmpty().split('\n').filter { it.isNotEmpty() }
            if (path in current) prefs[Keys.FAVORITE_FOLDERS] = (current - path).joinToString("\n")
        }
    }

    /**
     * Monte ([up]) ou descend un favori d'une place parmi ceux du même genre (dossiers entre eux, fichiers entre eux).
     * @return nouvelle position (0 = premier) parmi ce genre, ou null s'il ne peut pas bouger.
     */
    suspend fun moveFavorite(path: String, up: Boolean, isDirectory: (String) -> Boolean): Int? {
        var result: Int? = null
        context.dataStore.edit { prefs ->
            val list = prefs[Keys.FAVORITE_FOLDERS].orEmpty().split('\n').filter { it.isNotEmpty() }.toMutableList()
            val index = list.indexOf(path)
            if (index < 0) return@edit
            val kind = isDirectory(path)
            val sameKind = list.indices.filter { isDirectory(list[it]) == kind }
            val position = sameKind.indexOf(index)
            val target = sameKind.getOrNull(if (up) position - 1 else position + 1) ?: return@edit
            list[index] = list[target]
            list[target] = path
            prefs[Keys.FAVORITE_FOLDERS] = list.joinToString("\n")
            result = if (up) position - 1 else position + 1
        }
        return result
    }

    /**
     * Après un renommage ou un déplacement (fichier ou dossier) : favoris, récents, positions de lecture et
     * de reprise situés à [oldPath] ou en dessous suivent.
     */
    suspend fun onPathRenamed(oldPath: String, newPath: String) = onPathsRenamed(listOf(oldPath to newPath))

    /** Lot de renommages « ancien → nouveau », appliqués ensemble (a → b et b → a compris). */
    suspend fun onPathsRenamed(moves: List<Pair<String, String>>) {
        if (moves.isEmpty()) return
        val exact = moves.toMap()
        fun follow(path: String): String {
            exact[path]?.let { return it }
            val (old, new) = moves.firstOrNull { path.startsWith("${it.first}/") } ?: return path
            return new + path.removePrefix(old)
        }
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_FOLDERS].orEmpty().split('\n').filter { it.isNotEmpty() }
            prefs[Keys.FAVORITE_FOLDERS] = current.joinToString("\n") { follow(it) }
            prefs[Keys.RECENT_FILES] = formatRecents(parseRecents(prefs[Keys.RECENT_FILES]).map { it.copy(path = follow(it.path)) })
            prefs[Keys.RECENT_FOLDERS] = formatRecents(parseRecents(prefs[Keys.RECENT_FOLDERS]).map { it.copy(path = follow(it.path)) })
            prefs[Keys.FOLDER_SORTS]?.let { raw -> prefs[Keys.FOLDER_SORTS] = formatSorts(parseSorts(raw).mapKeys { follow(it.key) }) }
            for (key in listOf(Keys.DOC_POSITIONS, Keys.RESUME_POSITIONS)) {
                prefs[key]?.let { raw ->
                    prefs[key] = raw.lines().filter { it.isNotEmpty() }
                        .joinToString("\n") { line -> follow(line.substringBefore('\t')) + "\t" + line.substringAfter('\t', "") }
                }
            }
        }
    }

    companion object {
        /** Nom d'un dossier de serveur dans les réglages par dossier. */
        fun remoteFolder(serverId: String, path: String) = "serveur:$serverId:$path"

        private const val MAX_FOLDER_SORTS = 300
        private const val MAX_RECENTS = 50
        private const val MAX_RECENT_FOLDERS = 20
        private const val MAX_RESUME = 100
    }
}
