package io.github.thomaszimmer13.xfiles.data.sync

import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinksOrThrow
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.remote.RemoteSessions
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/** Bilan d'un passage. */
data class SyncReport(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deleted: Int = 0,
    /** Changés des deux côtés : les deux versions sont là. */
    val conflicts: Int = 0,
    val failed: Int = 0,
    /** Noms qui ne diffèrent que par les majuscules, laissés tels quels. */
    val collisions: Int = 0,
    /** Suppressions trop nombreuses pour être faites sans accord. */
    val held: Int = 0,
    /** Un des fichiers en échec ou laissés tels quels, pour savoir où chercher. */
    val example: String? = null,
    /** Fichiers arrivés, remplacés ou partis sur le téléphone (la médiathèque doit les relire). */
    val touched: List<String> = emptyList(),
) {
    val changedNothing: Boolean get() = uploaded + downloaded + deleted + conflicts + failed + collisions + held == 0
}

/** Pourquoi un passage n'a pas commencé. */
class SyncRefused(val reason: Reason) : IOException(reason.name) {
    enum class Reason {
        /** Le dossier du téléphone n'existe pas (carte ou clé retirée ?). */
        LOCAL_MISSING,

        /** Le dossier du serveur a disparu alors qu'on y avait des fichiers. */
        REMOTE_MISSING,
    }
}

/**
 * Exécute une tâche. Interrompu à tout moment (annulation, réseau, arrêt du téléphone), le passage suivant reprend où
 * il en était, sans rien perdre ni croire supprimé ce qui n'a pas pu être lu.
 */
class SyncEngine(
    private val sessions: RemoteSessions,
    private val local: LocalTransfer,
    private val trash: LocalTrash,
    private val passage: File,
    /** « rapport (autre version du 30-12-2026).pdf ». */
    private val versionName: (String) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * @param unreadable dossiers qu'on n'a pas pu lire.
     * @param doubles noms que le serveur porte plusieurs fois dans le même dossier (Google Drive) : on ne saurait pas lequel.
     * @param ignored fichiers qui existent mais ne se synchronisent pas : rien ne doit être écrit à leur place.
     */
    private class Listing(val files: Map<String, SyncSide>, val folders: MutableSet<String>, val unreadable: List<String>, val ignored: Set<String> = emptySet(), val doubles: Set<String> = emptySet()) {
        fun hides(path: String) = path in ignored || path in doubles || unreadable.any { path.startsWith("$it/") }
    }

    suspend fun run(task: SyncTask, server: RemoteServer, manifest: SyncStore.Manifest, allowDeletes: Boolean, progress: (Long, Long) -> Unit): SyncReport {
        val root = File(task.localDir)
        if (!root.isDirectory) throw SyncRefused(SyncRefused.Reason.LOCAL_MISSING)
        val here = listLocal(root)
        val there = listRemote(server, task.remoteDir) ?: run {
            // Dossier absent du serveur : créé la première fois ; ensuite, c'est peut-être un disque débranché.
            if (task.direction != SyncDirection.BACKUP && (manifest.known.isNotEmpty() || task.direction == SyncDirection.FETCH)) throw SyncRefused(SyncRefused.Reason.REMOTE_MISSING)
            makeFolders(server, "/", task.remoteDir.trim('/').split('/').filter { it.isNotEmpty() })
            Listing(emptyMap(), hashSetOf(""), emptyList())
        }
        var steps = SyncPlan.plan(here.files, there.files, manifest.known, task.direction, task.deletes)
            // Ce qu'on n'a pas pu lire n'est ni supprimé, ni nouveau.
            .filterNot { (path, _) -> here.hides(path) || there.hides(path) }
            // Un fichier d'un côté, un dossier du même nom de l'autre.
            .map { (path, step) -> path to if (path in here.folders || path in there.folders) SyncStep.COLLISION else step }
        val deletions = steps.count { it.second == SyncStep.DELETE_LOCAL || it.second == SyncStep.DELETE_REMOTE }
        var held = 0
        // Beaucoup de disparus d'un coup : un dossier déplacé ou un stockage absent, plus souvent qu'un vrai ménage.
        val suspicious = here.files.isEmpty() || there.files.isEmpty() || (deletions > FREE_DELETIONS && deletions * 2 > manifest.known.size)
        if (!allowDeletes && deletions > 0 && suspicious) {
            held = deletions
            steps = steps.filterNot { it.second == SyncStep.DELETE_LOCAL || it.second == SyncStep.DELETE_REMOTE }
        }
        return Pass(task, server, manifest, root, here, there, progress).execute(steps).let {
            val blind = here.unreadable + there.unreadable
            it.copy(held = held, collisions = it.collisions + there.doubles.size, failed = it.failed + blind.size, example = it.example ?: (blind + there.doubles).firstOrNull())
        }
    }

    private inner class Pass(
        val task: SyncTask,
        val server: RemoteServer,
        val manifest: SyncStore.Manifest,
        val root: File,
        val here: Listing,
        val there: Listing,
        val progress: (Long, Long) -> Unit,
    ) {
        private var report = SyncReport()
        private var saved = clock()
        private var total = 0L
        private var before = 0L
        private val touched = ArrayList<String>()

        /** Compte en ligne : l'envoi est déjà vérifié par le service. */
        private var trusted = false

        private fun remotePath(path: String) = RemoteClient.child(task.remoteDir, path)
        private fun localFile(path: String) = File(root, path)
        private fun side(file: File) = SyncSide(file.length(), file.lastModified())
        private fun side(entry: RemoteEntry) = SyncSide(entry.size, entry.lastModified)

        suspend fun execute(steps: List<Pair<String, SyncStep>>): SyncReport {
            total = steps.sumOf { (path, step) -> cost(path, step) }
            try {
                for ((folder, group) in steps.groupBy { it.first.substringBeforeLast('/', "") }) {
                    currentCoroutineContext().ensureActive()
                    folder(folder, group)
                    if (clock() - saved > SAVE_EVERY_MS) save()
                }
            } finally {
                save()
            }
            return report.copy(touched = touched)
        }

        private fun failed(path: String) {
            report = report.copy(failed = report.failed + 1, example = report.example ?: path)
        }

        private fun save() {
            manifest.save()
            saved = clock()
        }

        private fun cost(path: String, step: SyncStep): Long = when (step) {
            SyncStep.UPLOAD_NEW, SyncStep.UPLOAD_REPLACE, SyncStep.CONFLICT -> here.files[path]?.size ?: 0
            SyncStep.DOWNLOAD_NEW, SyncStep.DOWNLOAD_REPLACE, SyncStep.COMPARE -> there.files[path]?.size ?: 0
            else -> 0
        }

        /**
         * Un dossier à la fois : ses envois sont vérifiés par lots, en relisant une fois le dossier distant. Ce qui est
         * vérifié est noté : une interruption ne fait reprendre que la suite.
         */
        private suspend fun folder(folder: String, steps: List<Pair<String, SyncStep>>) {
            val sent = ArrayList<String>()
            suspend fun check() {
                if (sent.isEmpty()) return
                val batch = sent.toList()
                sent.clear()
                verify(folder, batch)
            }
            try {
                for ((path, step) in steps) {
                    currentCoroutineContext().ensureActive()
                    try {
                        if (one(path, step)) sent += path
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (stops(e)) throw e
                        failed(path)
                    }
                    before += cost(path, step)
                    if (sent.size >= BATCH) check()
                    if (clock() - saved > SAVE_EVERY_MS) save()
                }
                check()
            } catch (e: Exception) {
                // Arrêt demandé : le dernier lot est vérifié quand même, brièvement. Réseau coupé : inutile d'essayer.
                if (e !is RemoteException) withContext(NonCancellable) { withTimeoutOrNull(CLOSING_MS) { runCatching { check() } } }
                throw e
            }
        }

        private suspend fun verify(folder: String, sent: List<String>) {
            val arrived = sessions.use(server) { it.list(remotePath(folder).trimEnd('/').ifEmpty { "/" }) }.associateBy { it.name }
            for (path in sent) {
                val planned = here.files.getValue(path)
                val entry = arrived[path.substringAfterLast('/')]
                if (entry == null) {
                    failed(path)
                } else if (entry.size != planned.size && !(trusted && entry.size >= 0 && side(localFile(path)) == planned)) {
                    // Incomplet, ou modifié ici pendant l'envoi. La version du serveur vient de nous : elle sera remplacée
                    // au prochain passage, sans passer pour un changement fait par quelqu'un d'autre.
                    manifest.known[path] = SyncKnown(UNLIKE_ANY, side(entry))
                    failed(path)
                } else {
                    // Certains comptes (OneDrive) ajoutent leurs informations aux documents : la taille change, l'envoi est bon.
                    // Modifié ici depuis : « planned » le dira, et il repartira au prochain passage.
                    manifest.known[path] = SyncKnown(planned, side(entry))
                    report = report.copy(uploaded = report.uploaded + 1)
                }
            }
        }

        /** Erreur qui concerne tout le passage, pas un seul fichier. */
        private fun stops(e: Exception): Boolean = when {
            e is RemoteException -> e.reason in setOf(RemoteException.Reason.UNREACHABLE, RemoteException.Reason.AUTH, RemoteException.Reason.TLS, RemoteException.Reason.CLEARTEXT, RemoteException.Reason.KEY)
            e is io.github.thomaszimmer13.xfiles.data.remote.HostKeyException -> true
            else -> DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE
        }

        /** @return vrai si [path] vient d'être envoyé, et reste à vérifier. */
        private suspend fun one(path: String, step: SyncStep): Boolean {
            when (step) {
                SyncStep.ADOPT -> adopt(path)
                SyncStep.COMPARE -> if (sameContent(path)) adopt(path) else return conflict(path)
                SyncStep.CONFLICT -> return conflict(path)
                SyncStep.UPLOAD_NEW, SyncStep.UPLOAD_REPLACE -> {
                    upload(path, replace = step == SyncStep.UPLOAD_REPLACE)
                    return true
                }
                SyncStep.DOWNLOAD_NEW, SyncStep.DOWNLOAD_REPLACE -> {
                    download(path, there.files.getValue(path), replace = step == SyncStep.DOWNLOAD_REPLACE)
                }
                SyncStep.DELETE_LOCAL -> {
                    // Pas modifié depuis le plan, et récupérable dans la corbeille.
                    if (side(localFile(path)) == here.files[path]) {
                        trash.moveToTrash(localFile(path).path)
                        manifest.known -= path
                        touched += localFile(path).path
                        report = report.copy(deleted = report.deleted + 1)
                    }
                }
                SyncStep.DELETE_REMOTE -> {
                    sessions.use(server) { it.delete(remotePath(path), false) }
                    manifest.known -= path
                    report = report.copy(deleted = report.deleted + 1)
                }
                SyncStep.FORGET -> manifest.known -= path
                SyncStep.COLLISION -> report = report.copy(collisions = report.collisions + 1, example = report.example ?: path)
            }
            return false
        }

        private fun adopt(path: String) {
            manifest.known[path] = SyncKnown(here.files.getValue(path), there.files.getValue(path))
        }

        private suspend fun upload(path: String, replace: Boolean) {
            val file = localFile(path)
            val folder = path.substringBeforeLast('/', "")
            if (folder !in there.folders) {
                val parts = folder.split('/')
                val missing = parts.indices.map { parts.take(it + 1).joinToString("/") }.filter { it !in there.folders }
                for (f in missing) {
                    makeFolders(server, remotePath(f).substringBeforeLast('/').ifEmpty { "/" }, listOf(f.substringAfterLast('/')))
                    there.folders += f
                }
            }
            sessions.use(server) { c ->
                trusted = c.atomicUploads
                if (replace) c.replaceFile(file, remotePath(path), ::report) else c.uploadWhole(file, remotePath(path), ::report)
            }
        }

        private suspend fun download(path: String, planned: SyncSide, replace: Boolean) {
            val target = localFile(path)
            if (!RemoteClient.inside(root, target) || target == root) throw RemoteException(RemoteException.Reason.PROTOCOL, path)
            target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw FileOperationException(FileOperationException.Reason.DENIED, it.path) }
            if (planned.size + DiskLimits.MARGIN > root.usableSpace) throw IOException("ENOSPC $path")
            sessions.use(server) { c ->
                local.writeSafely(target) { tmp ->
                    c.downloadFile(remotePath(path), tmp, ::report)
                    if (tmp.length() != planned.size) throw IOException("copie incomplète $path")
                    if (planned.time > 0) tmp.setLastModified(planned.time)
                    // Apparu ou modifié ici pendant le téléchargement : jamais écrasé.
                    if (if (replace) side(target) != here.files[path] else target.exists()) throw FileOperationException(FileOperationException.Reason.ALREADY_EXISTS, path)
                }
            }
            manifest.known[path] = SyncKnown(side(target), planned)
            touched += target.path
            report = report.copy(downloaded = report.downloaded + 1)
        }

        private fun report(done: Long, @Suppress("UNUSED_PARAMETER") size: Long) = progress(before + done, total)

        private suspend fun sameContent(path: String): Boolean {
            val planned = there.files.getValue(path)
            // Au-delà, recharger pour comparer coûterait trop : deux fichiers de même nom et même taille sont tenus pour identiques.
            if (planned.size > MAX_COMPARE) return true
            passage.mkdirs()
            val tmp = File(passage, "xfcompare-" + java.util.UUID.randomUUID())
            try {
                sessions.use(server) { it.downloadFile(remotePath(path), tmp, ::report) }
                return sameBytes(tmp, localFile(path))
            } finally {
                tmp.delete()
            }
        }

        /** Les deux versions sont gardées : l'une prend un nom daté, là où elle est ; l'autre voyage normalement. */
        private suspend fun conflict(path: String): Boolean {
            val name = path.substringAfterLast('/')
            val folder = path.substringBeforeLast('/', "")
            report = report.copy(conflicts = report.conflicts + 1)
            if (task.direction == SyncDirection.FETCH) {
                val file = localFile(path)
                val aside = File(file.parentFile, NameValidator.uniqueName(versionName(name), file.parentFile?.list()?.toList().orEmpty(), keepExtension = true))
                if (!file.renameTo(aside)) throw FileOperationException(FileOperationException.Reason.DENIED, path)
                touched += aside.path
                download(path, there.files.getValue(path), replace = false)
                return false
            }
            val siblings = there.files.keys.filter { it.substringBeforeLast('/', "") == folder }.map { it.substringAfterLast('/') }
            val aside = NameValidator.uniqueName(versionName(name), siblings, keepExtension = true)
            val asidePath = if (folder.isEmpty()) aside else "$folder/$aside"
            sessions.use(server) { it.rename(remotePath(path), remotePath(asidePath)) }
            if (task.direction == SyncDirection.BOTH) download(asidePath, there.files.getValue(path), replace = false)
            upload(path, replace = false)
            return true
        }
    }

    // --- Lecture des deux côtés ---

    private suspend fun listLocal(root: File): Listing {
        val files = HashMap<String, SyncSide>()
        val folders = hashSetOf("")
        val unreadable = ArrayList<String>()
        val queue = ArrayDeque(listOf(root to ""))
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (dir, prefix) = queue.removeFirst()
            val children = try {
                dir.childrenNoLinksOrThrow()
            } catch (e: IOException) {
                if (prefix.isEmpty()) throw SyncRefused(SyncRefused.Reason.LOCAL_MISSING)
                unreadable += prefix
                continue
            }
            for (child in children) {
                if (skipped(child.name)) continue
                val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    // Données des applications, à la racine d'un stockage : illisibles, et sans intérêt ailleurs.
                    if (APP_DATA.matches(child.path)) continue
                    folders += path
                    queue += child to path
                } else {
                    files[path] = SyncSide(child.length(), child.lastModified())
                }
            }
        }
        return Listing(files, folders, unreadable)
    }

    /** null si [base] n'existe pas sur le serveur. */
    private suspend fun listRemote(server: RemoteServer, base: String): Listing? {
        val files = HashMap<String, SyncSide>()
        val folders = hashSetOf("")
        val unreadable = ArrayList<String>()
        val ignored = HashSet<String>()
        val doubles = HashSet<String>()
        val queue = ArrayDeque(listOf(""))
        while (queue.isNotEmpty()) {
            val prefix = queue.removeFirst()
            val children = try {
                sessions.use(server) { it.list(if (prefix.isEmpty()) base else RemoteClient.child(base, prefix)) }
            } catch (e: RemoteException) {
                if (e.reason !in setOf(RemoteException.Reason.NOT_FOUND, RemoteException.Reason.DENIED)) throw e
                if (prefix.isEmpty()) if (e.reason == RemoteException.Reason.NOT_FOUND) return null else throw e
                unreadable += prefix
                continue
            }
            for (child in children) {
                if (skipped(child.name) || RemoteClient.safeName(child.name) == null) {
                    if (isStale(child)) sessions.use(server) { runCatching { it.delete(child.path, false) } }
                    continue
                }
                val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    folders += path
                    queue += path
                } else if (path in files || path in ignored) {
                    doubles += path
                } else if (child.size >= 0) {
                    files[path] = SyncSide(child.size, child.lastModified)
                } else {
                    // Taille inconnue : document Google converti à la volée, qui ne se synchronise pas.
                    ignored += path
                }
            }
        }
        return Listing(files, folders, unreadable, ignored, doubles)
    }

    /** Fichiers cachés (dont la corbeille et les noms provisoires d'XFiles) : jamais synchronisés. */
    private fun skipped(name: String) = name.startsWith(".")

    /** Envoi provisoire laissé par un arrêt brutal, il y a plus d'un jour. */
    private fun isStale(e: RemoteEntry) =
        !e.isDirectory && RemoteClient.isUnfinished(e.name) && e.lastModified > 0 && clock() - e.lastModified > 24 * 3_600_000L

    private suspend fun makeFolders(server: RemoteServer, base: String, names: List<String>) {
        var at = base
        for (name in names) {
            at = RemoteClient.child(at, name)
            val path = at
            sessions.use(server) { c ->
                try {
                    c.mkdir(path)
                } catch (e: RemoteException) {
                    // Déjà là (créé par ailleurs, ou lors d'une reprise) : c'est ce qu'on voulait.
                    if (e.reason == RemoteException.Reason.UNREACHABLE || runCatching { c.list(path) }.isFailure) throw e
                }
            }
        }
    }

    private fun sameBytes(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().buffered(256 * 1024).use { x ->
            b.inputStream().buffered(256 * 1024).use { y ->
                while (true) {
                    val p = x.read()
                    if (p != y.read()) return false
                    if (p < 0) return true
                }
            }
        }
    }

    private companion object {
        const val FREE_DELETIONS = 10
        const val SAVE_EVERY_MS = 10_000L
        const val BATCH = 50
        const val CLOSING_MS = 10_000L
        const val MAX_COMPARE = 50_000_000L
        val UNLIKE_ANY = SyncSide(-1, 0)
        val APP_DATA = Regex("/storage/(emulated/)?[^/]+/Android")
    }
}
