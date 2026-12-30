package io.github.thomaszimmer13.xfiles.data.transfer

import android.app.Application
import io.github.thomaszimmer13.xfiles.R
import android.net.Uri
import android.provider.OpenableColumns
import io.github.thomaszimmer13.xfiles.data.archive.Archives
import io.github.thomaszimmer13.xfiles.data.archive.CreateFormat
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import io.github.thomaszimmer13.xfiles.data.feedback.Feedback
import io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.ui.explorer.message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class TransferKind {
    COPY, MOVE, EXTRACT, COMPRESS, IMPORT,

    /** Échange avec un serveur, un compte ou un coffre : [TransferProgress.subject] est la phrase complète. */
    REMOTE,
}

/** Où en est l'opération en cours (affichée dans l'app et dans la notification). */
data class TransferProgress(
    val kind: TransferKind,
    /** « 3 éléments », « Photos.zip »… */
    val subject: String,
    /** Nom du dossier de destination. */
    val folder: String,
    val totalBytes: Long,
    val doneBytes: Long = 0,
    val currentName: String = "",
    /** Numéro de l'opération, pour n'annuler que celle qu'on voit. */
    val id: Long = 0,
) {
    val percent: Int get() = if (totalBytes <= 0) 0 else ((doneBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
}

/** Opération en attente de son tour. */
data class QueuedOperation(val id: Long, val progress: TransferProgress)

/** Fin d'une opération : message à annoncer, dossier concerné, élément sur lequel poser le focus. */
data class TransferOutcome(val message: String, val targetDir: String, val focusPath: String?, val failed: Boolean = false)

/** Archive qui se décompresse en une taille démesurée : confirmation demandée (bombe possible). */
data class LargePrompt(val name: String, val declaredBytes: Long, val archiveBytes: Long)

/** Question posée quand un nom existe déjà : [othersRemaining] conflits suivent celui-ci. */
data class ConflictPrompt(val name: String, val isDirectory: Boolean, val folder: String, val othersRemaining: Int)

data class ConflictAnswer(val choice: ConflictChoice?, val applyToAll: Boolean) {
    /** Annuler l'opération (choix nul). */
    val cancel: Boolean get() = choice == null
}

/**
 * Exécute les opérations longues (coller, extraire, compresser) hors des écrans : elles continuent quand on
 * change de dossier, d'onglet, ou qu'on quitte l'app ([TransferService] garde l'app en vie et affiche
 * la progression). Une seule à la fois : les suivantes attendent leur tour dans une file, dans l'ordre demandé.
 */
class TransferManager(
    private val app: Application,
    private val preferences: PreferencesRepository,
    private val clipboard: FileClipboard,
    private val transfer: LocalTransfer,
    private val feedback: Feedback? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _progress = MutableStateFlow<TransferProgress?>(null)
    val progress: StateFlow<TransferProgress?> = _progress.asStateFlow()

    private val _conflict = MutableStateFlow<ConflictPrompt?>(null)
    val conflict: StateFlow<ConflictPrompt?> = _conflict.asStateFlow()

    /** Messages à lire : début d'une opération qui dure, puis bilan. */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _outcomes = MutableSharedFlow<TransferOutcome>(extraBufferCapacity = 8)
    val outcomes: SharedFlow<TransferOutcome> = _outcomes.asSharedFlow()

    /** Bilans depuis que la file s'est mise en route, repris par la notification de fin quand l'app est en arrière-plan. */
    @Volatile var summary: String? = null
        private set

    @Volatile private var cancelRequested = false

    /** Annulée par Android et non par l'utilisateur : rien à dire. */
    @Volatile private var cancelQuietly = false
    @Volatile private var pendingConflict: CompletableDeferred<ConflictAnswer>? = null

    /** Échange distant en cours : interrompu par annulation de sa coroutine. */
    @Volatile private var remoteWork: Job? = null

    /**
     * Une opération demandée. [key] la reconnaît : la même, demandée deux fois (appui répété), n'est faite qu'une fois.
     * [owners] : serveurs ou coffres concernés, pour retirer leurs opérations quand l'un d'eux se ferme.
     */
    private class Operation(val progress: TransferProgress, val key: Any, val owners: Set<String>, val run: suspend CoroutineScope.() -> TransferOutcome?)

    private val lock = Any()
    private var nextId = 1L
    private var current: Operation? = null
    private val waiting = ArrayDeque<Operation>()

    private val _queue = MutableStateFlow<List<QueuedOperation>>(emptyList())

    /** Opérations en attente, la prochaine d'abord (celle en cours n'y est pas). */
    val queue: StateFlow<List<QueuedOperation>> = _queue.asStateFlow()

    val isBusy: Boolean get() = synchronized(lock) { current != null }

    private fun publishQueue() {
        _queue.value = waiting.map { QueuedOperation(it.progress.id, it.progress) }
    }

    /** Annule l'opération en cours ; si [id] est donné, seulement si c'est bien elle. Les suivantes continuent. */
    fun cancel(id: Long? = null) = synchronized(lock) {
        if (current == null || (id != null && current?.progress?.id != id)) return
        cancelRequested = true
        remoteWork?.cancel()
        pendingConflict?.complete(ConflictAnswer(null, false))
        pendingLarge?.complete(false)
        Unit
    }

    /** Annule l'opération en cours et vide la file. */
    fun cancelAll() = synchronized(lock) {
        waiting.clear()
        publishQueue()
        cancel()
    }

    /** Retire de la file une opération pas encore commencée. */
    fun remove(id: Long): Boolean = synchronized(lock) {
        waiting.removeAll { it.progress.id == id }.also { publishQueue() }
    }

    /** Fait passer [id] juste après l'opération en cours. */
    fun moveFirst(id: Long): Boolean = synchronized(lock) {
        val op = waiting.firstOrNull { it.progress.id == id } ?: return false
        waiting.remove(op)
        waiting.addFirst(op)
        publishQueue()
        true
    }

    /** Le serveur ou coffre [owner] se ferme : ses opérations en attente sont retirées, celle en cours est annulée. */
    fun cancelOwned(owner: String) = synchronized(lock) {
        waiting.removeAll { owner in it.owners }
        publishQueue()
        if (current?.owners.orEmpty().contains(owner)) cancel()
    }

    /** Vrai si l'opération [key] est en cours ou en attente. */
    fun holds(key: Any): Boolean = synchronized(lock) { current?.key == key || waiting.any { it.key == key } }

    /** Arrête ou retire de la file l'opération [key], sans rien annoncer. */
    fun stopQuietly(key: Any) = synchronized(lock) {
        waiting.removeAll { it.key == key }
        publishQueue()
        if (current?.key == key) {
            cancelQuietly = true
            cancel()
        }
    }

    /**
     * Lance l'opération, ou la met en attente si une autre est en cours (c'est alors annoncé).
     * @return faux si la même est déjà en cours ou en attente.
     */
    private fun submit(progress: TransferProgress, key: Any, owners: Set<String>, quiet: Boolean = false, run: suspend CoroutineScope.() -> TransferOutcome?): Boolean {
        val op: Operation
        val position: Int
        synchronized(lock) {
            if (current?.key == key || waiting.any { it.key == key }) return false
            op = Operation(progress.copy(id = nextId++), key, owners, run)
            position = if (current == null) 0 else waiting.size + 1
            if (position == 0) {
                summary = null
                begin(op)
            } else {
                waiting.addLast(op)
                publishQueue()
            }
        }
        if (position == 0) scope.launch { work(op) }
        else if (!quiet) _messages.tryEmit(app.resources.getQuantityString(R.plurals.queue_added, position, position, TransferService.titleOf(app, op.progress)))
        return true
    }

    /** À appeler sous [lock]. La progression passe d'une opération à l'autre sans interruption : le service reste en place. */
    private fun begin(op: Operation) {
        current = op
        cancelRequested = false
        cancelQuietly = false
        _progress.value = op.progress
    }

    private suspend fun work(first: Operation) {
        var op = first
        while (true) {
            val outcome = try {
                kotlinx.coroutines.coroutineScope { op.run(this) }
            } catch (e: CancellationException) {
                // La file elle-même s'arrête, ou seulement l'opération (elle s'est interrompue toute seule).
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                TransferOutcome(app.getString(R.string.operation_cancelled), "", null, failed = true)
            }
            pendingConflict = null
            _conflict.value = null
            val next = synchronized(lock) {
                if (outcome != null && outcome.message.isNotEmpty()) summary = listOfNotNull(summary, outcome.message).joinToString("\n")
                waiting.removeFirstOrNull().also {
                    publishQueue()
                    if (it == null) {
                        current = null
                        _progress.value = null
                    } else {
                        begin(it)
                    }
                }
            }
            if (outcome != null) {
                _messages.emit(outcome.message)
                // D'autres opérations suivent : le focus ne saute pas d'un résultat à l'autre.
                _outcomes.emit(if (next == null) outcome else outcome.copy(focusPath = null))
            }
            op = next ?: return
        }
    }

    fun answerConflict(answer: ConflictAnswer) {
        _conflict.value = null
        pendingConflict?.complete(answer)
        pendingConflict = null
    }

    /** Même système de fichiers (un déplacement n'y est qu'un renommage, sans place à trouver). */
    private fun sameVolume(a: File, b: File): Boolean = try {
        android.system.Os.stat(a.path).st_dev == android.system.Os.stat(b.path).st_dev
    } catch (_: Exception) {
        false
    }

    /**
     * Échange avec un serveur, un compte ou un coffre (audit A-11) : comme une copie locale, il continue quand
     * on quitte le dossier ou l'app, se voit et s'annule de partout. [block] reçoit de quoi signaler
     * l'avancement (fait, total) et renvoie le message de fin (null : rien à dire).
     * @param owners serveurs ou coffres concernés (voir [cancelOwned]).
     * @param key ce qui distingue cette opération d'une autre au même libellé (chemins concernés).
     * @param quiet lancée sans l'utilisateur (sauvegarde planifiée) : son début n'est pas annoncé.
     * @return faux si la même opération est déjà en cours ou en attente.
     */
    fun launchRemote(
        label: String,
        onError: (Throwable) -> String,
        owners: Set<String> = emptySet(),
        key: Any? = null,
        quiet: Boolean = false,
        /** Élément créé sur le téléphone (dossier, chemin), lu à la fin : le focus y va si son dossier est affiché. */
        created: () -> Pair<String, String>? = { null },
        block: suspend ((Long, Long) -> Unit) -> String?,
    ): Boolean {
        val start = TransferProgress(TransferKind.REMOTE, label, "", totalBytes = 0)
        return submit(start, key ?: listOf(owners, label), owners, quiet) {
            if (!quiet) _messages.emit(label)
            val slow = launch {
                delay(800)
                TransferService.start(app)
            }
            var lastPublish = 0L
            try {
                kotlinx.coroutines.supervisorScope {
                    val work = async {
                        block { done, total ->
                            val now = System.currentTimeMillis()
                            if (now - lastPublish >= 250) {
                                lastPublish = now
                                _progress.update { it?.copy(doneBytes = done, totalBytes = total.coerceAtLeast(0)) }
                            }
                        }
                    }
                    remoteWork = work
                    if (cancelRequested) work.cancel()
                    work.await()?.let { message -> created().let { TransferOutcome(message, it?.first.orEmpty(), it?.second) } }
                }.also { if (it != null) feedback?.success() }
            } catch (e: CancellationException) {
                if (!cancelRequested) throw e
                if (cancelQuietly) null else TransferOutcome(app.getString(R.string.remote_cancelled), "", null)
            } catch (e: Exception) {
                feedback?.failure()
                TransferOutcome(onError(e), "", null, failed = true)
            } finally {
                slow.cancel()
                remoteWork = null
            }
        }
    }

    /** Annonce [text] comme un message d'opération, où que l'on soit dans l'app. */
    fun say(text: String) {
        _messages.tryEmit(text)
    }

    /** Attend la fin de l'opération en cours et de celles qui la suivent. */
    suspend fun awaitIdle() {
        _progress.first { it == null }
    }

    /** Colle le presse-papiers dans [dir]. Renvoie faux si c'est déjà en cours ou en attente. */
    fun paste(clip: ClipContent, dir: String, folder: String, focusResult: Boolean = true): Boolean {
        val kind = if (clip.mode == TransferMode.COPY) TransferKind.COPY else TransferKind.MOVE
        val subject = subjectFor(clip.items.size, clip.items.first().name)
        return launchJob(kind, subject, folder, key = listOf(kind, clip.items.map { it.path }, dir), total = { clip.items.sumOf { sizeOf(File(it.path)) } }) { tracker ->
            // Vers l'autre panneau : le focus TalkBack reste là où l'on est.
            pasteItems(clip, dir, folder, tracker).let { if (focusResult) it else it.copy(focusPath = null) }
        }
    }

    /** Crée une copie de chaque élément dans son propre dossier (« Rapport 2.pdf »). */
    fun duplicate(items: List<ClipItem>, dir: String, folder: String): Boolean {
        val subject = subjectFor(items.size, items.first().name)
        return launchJob(TransferKind.COPY, subject, folder, key = listOf("double", items.map { it.path }, dir), total = { items.sumOf { sizeOf(File(it.path)) } }) { tracker ->
            val outcome = pasteItems(ClipContent(items, TransferMode.COPY), dir, folder, tracker)
            val made = outcome.focusPath
            if (made != null && items.size == 1) outcome.copy(message = app.getString(R.string.duplicated, File(made).name)) else outcome
        }
    }

    /** Extrait [prefix] (null = toute l'archive) de [archivePath] dans [targetDir]. */
    fun extract(archivePath: String, prefix: String?, targetDir: String, folder: String, password: String? = null): Boolean {
        val subject = prefix?.substringAfterLast('/') ?: File(archivePath).name
        return launchJob(TransferKind.EXTRACT, subject, folder, key = listOf(archivePath, prefix, targetDir), total = {
            Archives.uncompressedSize(Archives.list(archivePath, password), prefix)
        }) { tracker ->
            // F-02 : espace libre vérifié avant de commencer ; taille démesurée confirmée par l'utilisateur.
            val declared = runCatching { Archives.uncompressedSize(Archives.list(archivePath, password), prefix) }.getOrDefault(0L)
            val archiveSize = File(archivePath).length()
            val plan = io.github.thomaszimmer13.xfiles.data.archive.ExtractGuard.plan(declared, archiveSize, File(targetDir).usableSpace)
            if (plan.noSpace) throw FileOperationException(FileOperationException.Reason.NO_SPACE, targetDir)
            if (plan.suspicious && !askLarge(LargePrompt(subject, declared, archiveSize))) {
                return@launchJob TransferOutcome(app.getString(R.string.operation_cancelled), "", null)
            }
            val guard = io.github.thomaszimmer13.xfiles.data.archive.ExtractGuard(File(targetDir), tracker, plan.maxBytes)
            val created = Archives.extract(archivePath, prefix, File(targetDir), guard, password)
            TransferOutcome(app.getString(R.string.extracted, subject, File(created).name, folder), targetDir, created)
        }
    }

    /**
     * Extrait plusieurs éléments [prefixes] de [archivePath] dans [targetDir], en une seule opération
     * (lot C) : même contrôle d'espace et de taille démesurée que [extract], sur le total.
     */
    fun extractMany(archivePath: String, prefixes: List<String>, targetDir: String, folder: String, password: String? = null): Boolean {
        if (prefixes.isEmpty()) return true
        if (prefixes.size == 1) return extract(archivePath, prefixes.single(), targetDir, folder, password)
        val subject = subjectFor(prefixes.size, prefixes.first().substringAfterLast('/'))
        fun declared(): Long {
            val entries = Archives.list(archivePath, password)
            return prefixes.sumOf { Archives.uncompressedSize(entries, it) }
        }
        return launchJob(TransferKind.EXTRACT, subject, folder, key = listOf(archivePath, prefixes, targetDir), total = { declared() }) { tracker ->
            val total = runCatching { declared() }.getOrDefault(0L)
            val archiveSize = File(archivePath).length()
            val plan = io.github.thomaszimmer13.xfiles.data.archive.ExtractGuard.plan(total, archiveSize, File(targetDir).usableSpace)
            if (plan.noSpace) throw FileOperationException(FileOperationException.Reason.NO_SPACE, targetDir)
            if (plan.suspicious && !askLarge(LargePrompt(subject, total, archiveSize))) {
                return@launchJob TransferOutcome(app.getString(R.string.operation_cancelled), "", null)
            }
            // Un seul garde-fou pour tout : le plafond porte sur le total extrait.
            val guard = io.github.thomaszimmer13.xfiles.data.archive.ExtractGuard(File(targetDir), tracker, plan.maxBytes)
            var first: String? = null
            for (prefix in prefixes) {
                val created = Archives.extract(archivePath, prefix, File(targetDir), guard, password)
                if (first == null) first = created
            }
            TransferOutcome(app.resources.getQuantityString(R.plurals.extracted_many, prefixes.size, prefixes.size, folder), targetDir, first)
        }
    }

    /** Crée une archive au format [format] avec [sources] dans [targetDir] ; [name] sans extension, ou nom automatique. */
    fun compress(
        sources: List<String>,
        targetDir: String,
        folder: String,
        format: CreateFormat = CreateFormat.ZIP,
        password: String? = null,
        name: String? = null,
    ): Boolean {
        val files = sources.map(::File)
        val subject = subjectFor(files.size, files.first().name)
        return launchJob(TransferKind.COMPRESS, subject, folder, key = listOf(TransferKind.COMPRESS, sources, targetDir, format, name), total = { files.sumOf(::sizeOf) }) { tracker ->
            val dir = File(targetDir)
            val existing = dir.list()?.toList().orEmpty()
            val archiveName = if (name.isNullOrBlank()) {
                Archives.archiveNameFor(files, existing, app.getString(R.string.archive_default_name), format)
            } else {
                Archives.uniqueArchiveName(name.trim() + format.extension, existing, format)
            }
            val target = File(dir, archiveName)
            val unreadable = Archives.compress(format, files, target, tracker, password)
            val message = listOfNotNull(app.getString(R.string.compressed, archiveName, folder), unreadableText(unreadable)).joinToString(" ")
            TransferOutcome(message, targetDir, target.path)
        }
    }

    /** Enregistre dans [targetDir] des fichiers reçus d'une autre app (partage). */
    fun import(uris: List<Uri>, targetDir: String, folder: String): Boolean {
        val resolver = app.contentResolver
        data class Incoming(val uri: Uri, val name: String, val size: Long)
        // Noms et tailles demandés aux autres apps hors du fil principal : une app lente figerait XFiles.
        val incoming by lazy {
            uris.mapIndexed { index, uri ->
                var name: String? = null
                var size = -1L
                runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            name = c.getString(0)
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
                }
                fun valid(n: String) = NameValidator.check(n, emptyList()) is io.github.thomaszimmer13.xfiles.domain.NameCheck.Valid
                val clean = name?.replace('/', '_')?.takeIf(::valid)
                    ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(::valid)
                    ?: app.getString(R.string.import_default_name, index + 1)
                Incoming(uri, clean, size)
            }
        }
        val subject = app.resources.getQuantityString(R.plurals.items_count, uris.size, uris.size)
        return launchJob(TransferKind.IMPORT, subject, folder, key = listOf(uris, targetDir), total = { incoming.sumOf { it.size.coerceAtLeast(0) } }) { tracker ->
            val dir = File(targetDir)
            if (!dir.isDirectory || !dir.canWrite()) throw FileOperationException(FileOperationException.Reason.DENIED, targetDir)
            val saved = mutableListOf<String>()
            var failed = 0
            for (item in incoming) {
                if (cancelRequested) throw TransferCancelledException()
                tracker.current = item.name
                // Adresse refusée (fichier privé d'XFiles, file://) : comptée comme échec, rien n'est lu.
                if (!io.github.thomaszimmer13.xfiles.data.incoming.IncomingUris.acceptable(item.uri, app.packageName)) {
                    failed++
                    continue
                }
                val target = File(dir, NameValidator.uniqueName(item.name, dir.list()?.toList().orEmpty(), keepExtension = true))
                try {
                    val input = resolver.openInputStream(item.uri) ?: throw FileOperationException(FileOperationException.Reason.NOT_FOUND, item.name)
                    input.use { i -> transfer.writeSafely(target) { tmp -> tmp.outputStream().use { copyStream(i, it, tracker) } } }
                    saved += target.path
                } catch (e: TransferCancelledException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    // Disque plein : inutile d'essayer les suivants, et la raison est dite.
                    if (saved.isEmpty()) DiskLimits.reasonOf(e)?.let { throw FileOperationException(it, item.name) }
                }
            }
            val res = app.resources
            val message = buildList {
                if (saved.isNotEmpty()) add(res.getQuantityString(R.plurals.imported, saved.size, saved.size, File(saved.first()).name, folder))
                if (failed > 0) add(res.getQuantityString(R.plurals.op_failures, failed, failed))
            }.joinToString(" ")
            TransferOutcome(message, targetDir, saved.firstOrNull(), failed = saved.isEmpty())
        }
    }

    /** « 2 dossiers illisibles n'ont pas été copiés. », ou null. */
    private fun unreadableText(count: Int): String? =
        if (count > 0) app.resources.getQuantityString(R.plurals.unreadable_folders, count, count) else null

    private fun subjectFor(count: Int, firstName: String): String =
        if (count == 1) firstName else app.resources.getQuantityString(R.plurals.items_count, count, count)

    /** Suivi des octets ; la progression publiée est mise à jour au plus toutes les 250 ms. */
    private inner class Tracker : TransferListener {
        private var lastPublish = 0L
        private var bytes = 0L
        var current: String = ""
            set(value) {
                field = value
                publish(force = true)
            }

        override fun onBytes(count: Long) {
            bytes += count
            publish(force = false)
        }

        private fun publish(force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - lastPublish < 250) return
            lastPublish = now
            _progress.value = _progress.value?.copy(doneBytes = bytes, currentName = current)
        }

        override val isCancelled: Boolean get() = cancelRequested
    }

    private fun launchJob(
        kind: TransferKind,
        subject: String,
        folder: String,
        /** Ce qui distingue cette opération d'une autre (éléments et destination). */
        key: Any,
        total: () -> Long,
        block: suspend (Tracker) -> TransferOutcome,
    ): Boolean {
        return submit(TransferProgress(kind, subject, folder, totalBytes = 0), key, emptySet()) {
            // Pas de notification ni d'annonce pour une opération instantanée.
            val slow = launch {
                delay(800)
                TransferService.start(app)
                delay(700)
                _messages.emit(app.getString(startMessage(kind), subject, folder))
            }
            val outcome = try {
                val bytes = withContext(Dispatchers.IO) { runCatching(total).getOrDefault(0L) }
                _progress.value = _progress.value?.copy(totalBytes = bytes)
                withContext(Dispatchers.IO) { block(Tracker()) }
            } catch (e: TransferCancelledException) {
                TransferOutcome(app.getString(R.string.operation_cancelled), "", null)
            } catch (e: FileOperationException) {
                TransferOutcome(app.getString(e.reason.message(), subject), "", null, failed = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TransferOutcome(app.getString(R.string.op_failed, subject), "", null, failed = true)
            } catch (_: OutOfMemoryError) {
                TransferOutcome(app.getString(R.string.op_failed, subject), "", null, failed = true)
            } finally {
                slow.cancel()
            }
            if (outcome.failed) feedback?.failure() else if (outcome.focusPath != null) feedback?.success()
            outcome
        }
    }

    private fun startMessage(kind: TransferKind) = when (kind) {
        TransferKind.COPY -> R.string.started_copy
        TransferKind.MOVE -> R.string.started_move
        TransferKind.EXTRACT -> R.string.started_extract
        TransferKind.COMPRESS -> R.string.started_compress
        TransferKind.IMPORT, TransferKind.REMOTE -> R.string.started_import
    }

    private val _large = MutableStateFlow<LargePrompt?>(null)
    val large: StateFlow<LargePrompt?> = _large.asStateFlow()
    private var pendingLarge: CompletableDeferred<Boolean>? = null

    private suspend fun askLarge(prompt: LargePrompt): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingLarge = deferred
        _large.value = prompt
        return try {
            deferred.await()
        } finally {
            _large.value = null
            pendingLarge = null
        }
    }

    fun answerLarge(extract: Boolean) {
        pendingLarge?.complete(extract)
    }

    private suspend fun askConflict(prompt: ConflictPrompt): ConflictAnswer {
        val deferred = CompletableDeferred<ConflictAnswer>()
        pendingConflict = deferred
        _conflict.value = prompt
        return deferred.await()
    }

    private suspend fun pasteItems(clip: ClipContent, dir: String, folder: String, tracker: Tracker): TransferOutcome {
        val mode = clip.mode
        val res = app.resources
        val conflicts = transfer.conflicts(clip.items.map { it.path }, dir)
        var remainingConflicts = conflicts.size
        var applyAll: ConflictChoice? = null
        var cancelled = false
        val done = mutableListOf<String>()
        var skipped = 0
        var alreadyHere = 0
        val failures = mutableListOf<FileOperationException.Reason>()
        var unreadable = 0
        // Éléments traités (déplacés, ignorés, déjà là) : ils quittent le presse-papiers, les autres y restent.
        val settled = HashSet<String>()

        // Avant de commencer (N-08) : place libre et limite FAT32, annoncées clairement.
        val target = File(dir)
        val needsSpace = mode == TransferMode.COPY || clip.items.any { !sameVolume(File(it.path), target) }
        DiskLimits.check(clip.items.map { File(it.path) }, target, needsSpace)?.let { reason ->
            throw FileOperationException(reason, dir)
        }

        for (item in clip.items) {
            if (cancelRequested) {
                cancelled = true
                break
            }
            tracker.current = item.name
            var choice: ConflictChoice? = null
            if (item.path in conflicts) {
                remainingConflicts--
                val chosen = applyAll ?: askConflict(ConflictPrompt(item.name, item.isDirectory, folder, remainingConflicts)).let { answer ->
                    if (answer.cancel) null else answer.choice.also { if (answer.applyToAll) applyAll = it }
                }
                if (chosen == null) {
                    cancelled = true
                    break
                }
                choice = chosen
            }
            try {
                when (val result = transfer.transfer(item.path, dir, mode, choice, tracker)) {
                    is TransferResult.Done -> {
                        done += result.path
                        unreadable += result.unreadable
                        if (mode == TransferMode.MOVE) preferences.onPathRenamed(item.path, result.path)
                    }
                    TransferResult.Skipped -> skipped++
                    TransferResult.AlreadyHere -> alreadyHere++
                }
                settled += item.path
            } catch (e: TransferCancelledException) {
                cancelled = true
                break
            } catch (e: FileOperationException) {
                failures += e.reason
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failures += FileOperationException.Reason.FAILED
            }
        }

        // Après un déplacement, les éléments déplacés ne sont plus à leur ancienne place : ils quittent le
        // presse-papiers. Ceux qui restent (échec, annulation) y sont gardés pour réessayer.
        if (mode == TransferMode.MOVE && clipboard.content.value == clip) {
            clipboard.set(clip.items.filter { it.path !in settled }, mode)
        }

        val message = buildList {
            if (cancelled) add(app.getString(R.string.operation_cancelled))
            if (done.isNotEmpty()) {
                val plural = if (mode == TransferMode.COPY) R.plurals.pasted_copy else R.plurals.pasted_move
                add(res.getQuantityString(plural, done.size, done.size, File(done.first()).name, folder))
            }
            if (skipped > 0) add(res.getQuantityString(R.plurals.paste_skipped, skipped, skipped))
            if (alreadyHere > 0) add(res.getQuantityString(R.plurals.paste_already_here, alreadyHere, alreadyHere))
            if (failures.size == 1 && clip.items.size == 1) {
                add(app.getString(failures.first().message(), clip.items.first().name))
            } else if (failures.isNotEmpty()) {
                add(res.getQuantityString(R.plurals.op_failures, failures.size, failures.size))
            }
            unreadableText(unreadable)?.let(::add)
        }.joinToString(" ")
        return TransferOutcome(message, dir, done.firstOrNull(), failed = failures.isNotEmpty() && done.isEmpty())
    }
}
