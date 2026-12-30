package io.github.thomaszimmer13.xfiles.data.remote

import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinksOrThrow
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Copies entre le téléphone et les serveurs, et d'un serveur à l'autre. Règles communes :
 * - rien n'est jamais remplacé : un nom déjà pris donne « nom 2 » ;
 * - interrompue ou en échec, une copie ne laisse rien d'incomplet ;
 * - un déplacement n'efface l'original qu'une fois la copie vérifiée.
 *
 * @param passage dossier privé des fichiers en transit d'un serveur à un autre ; vidé au démarrage de l'app.
 */
class RemoteCopier(
    private val sessions: RemoteSessions,
    private val local: LocalTransfer,
    private val passage: File,
) {
    /** Élément arrivé en [path] ; [verified] : tout son contenu est identique en taille, l'original peut être effacé. */
    data class Copied(val path: String, val verified: Boolean)

    /** Élément [path] tel qu'il est maintenant sur [server]. */
    suspend fun find(server: RemoteServer, path: String): RemoteEntry =
        sessions.use(server) { c -> c.list(RemoteClient.parent(path)) }.firstOrNull { it.path == path }
            ?: throw RemoteException(RemoteException.Reason.NOT_FOUND, path)

    // --- Du serveur vers le téléphone ---

    /** Télécharge [entry] dans [dir] sous un nom libre. */
    suspend fun download(server: RemoteServer, entry: RemoteEntry, dir: File, progress: (Long, Long) -> Unit): Copied {
        val dest = File(dir, NameValidator.uniqueName(entry.name, dir.list()?.toList().orEmpty(), keepExtension = !entry.isDirectory))
        if (!RemoteClient.inside(dir, dest) || dest == dir) throw RemoteException(RemoteException.Reason.PROTOCOL, entry.name)
        var complete = false
        var exact = true
        try {
            sessions.use(server) { c ->
                exact = true
                fetch(c, entry, dest, progress) { exact = false }
            }
            complete = true
        } finally {
            if (!complete) deleteRecursivelyNoFollow(dest, dir)
        }
        return Copied(dest.path, exact)
    }

    private fun fetch(c: RemoteClient, entry: RemoteEntry, dest: File, progress: (Long, Long) -> Unit, unsure: () -> Unit) {
        if (!entry.isDirectory) {
            local.writeSafely(dest) { tmp ->
                c.downloadFile(entry.path, tmp) { done, total -> progress(done, if (total > 0) total else entry.size) }
                if (tmp.length() < entry.size) throw IOException("copie incomplète ${entry.path}")
                // Un fichier qui grandit pendant la copie (journal d'une app) : gardé, mais l'original aussi.
                if (tmp.length() != entry.size) unsure()
            }
            if (entry.lastModified > 0) dest.setLastModified(entry.lastModified)
            return
        }
        if (!dest.isDirectory && !dest.mkdirs()) throw FileOperationException(FileOperationException.Reason.DENIED, dest.path)
        // Un serveur distingue « A.txt » de « a.txt », pas le stockage d'Android : le second garde un nom à lui.
        val names = ArrayList<String>()
        for (child in c.list(entry.path)) {
            val name = NameValidator.uniqueName(child.name, names, keepExtension = !child.isDirectory)
            names += name
            val next = File(dest, name)
            if (!RemoteClient.inside(dest, next) || next == dest) throw RemoteException(RemoteException.Reason.PROTOCOL, child.name)
            fetch(c, child, next, progress, unsure)
        }
    }

    // --- Du téléphone vers le serveur ---

    /** Envoie [source] vers [target], qui n'existe pas. */
    suspend fun upload(server: RemoteServer, source: File, target: String, verify: Boolean, progress: (Long, Long) -> Unit): Copied {
        var attempt = 0
        var started = false
        val isDirectory = source.isDirectory
        try {
            val verified = sessions.use(server) { c ->
                val retry = attempt++ > 0
                send(c, source, target, progress, retry) { started = true }
                !verify || sameContent(c, source, target)
            }
            return Copied(target, verified)
        } catch (e: Exception) {
            if (started) removePartial(server, target, isDirectory)
            throw e
        }
    }

    /**
     * Envoie [file] ; un dossier illisible est une erreur, jamais un dossier vide.
     * @param retry reprise après une coupure : un dossier déjà créé est accepté.
     * @param onStart appelé dès que quelque chose existe sur le serveur sous ce nom.
     */
    private fun send(c: RemoteClient, file: File, remotePath: String, progress: (Long, Long) -> Unit, retry: Boolean, onStart: () -> Unit) {
        if (file.isDirectory) {
            val children = file.childrenNoLinksOrThrow()
            makeDirectory(c, remotePath, retry)
            onStart()
            children.forEach { send(c, it, RemoteClient.child(remotePath, it.name), progress, retry, onStart) }
        } else {
            onStart()
            c.uploadFile(file, remotePath) { done, total -> progress(done, total) }
        }
    }

    private fun makeDirectory(c: RemoteClient, path: String, retry: Boolean) {
        try {
            c.mkdir(path)
        } catch (e: RemoteException) {
            if (!retry || e.reason == RemoteException.Reason.UNREACHABLE || runCatching { c.list(path) }.isFailure) throw e
        }
    }

    /** Vrai si le serveur a bien [file] (contenu compris) sous [remotePath], avec les mêmes tailles. */
    private fun sameContent(c: RemoteClient, file: File, remotePath: String): Boolean {
        fun check(local: File, entry: RemoteEntry?): Boolean = when {
            entry == null || entry.isDirectory != local.isDirectory -> false
            // Taille inconnue du serveur : on ne peut pas faire mieux que sa réponse à l'envoi.
            !local.isDirectory -> entry.size < 0 || entry.size == local.length()
            else -> {
                val remote = c.list(entry.path).associateBy { it.name }
                local.childrenNoLinksOrThrow().all { check(it, remote[it.name]) }
            }
        }
        return check(file, c.list(RemoteClient.parent(remotePath)).firstOrNull { it.path == remotePath })
    }

    // --- D'un serveur à un autre, ou dans le même ---

    /** Copie [entry] de [from] vers [target] sur [to] ; [target] n'existe pas. */
    suspend fun copy(from: RemoteServer, entry: RemoteEntry, to: RemoteServer, target: String, progress: (Long, Long) -> Unit): Copied {
        if (from.id == to.id && isInto(entry, target)) throw FileOperationException(FileOperationException.Reason.INTO_ITSELF, entry.path)
        var started = false
        // Deux comptes en ligne : rclone copie de l'un à l'autre, sans fichier de passage (et sans rien télécharger
        // quand le service sait copier lui-même).
        val source = sessions.use(from) { c -> (c as? RcloneRemote)?.fs }
        var exact = true

        suspend fun one(e: RemoteEntry, path: String) {
            if (e.isDirectory) {
                // Lu avant de créer quoi que ce soit : le dossier copié ne se verrait pas lui-même.
                val children = sessions.use(from) { it.list(e.path) }
                var attempt = 0
                sessions.use(to) { c -> makeDirectory(c, path, retry = attempt++ > 0) }
                started = true
                val names = ArrayList<String>()
                for (child in children) {
                    // Deux noms qui ne diffèrent que par la casse : distincts ici, peut-être pas sur l'autre serveur.
                    val name = NameValidator.uniqueName(child.name, names, keepExtension = !child.isDirectory)
                    names += name
                    one(child, RemoteClient.child(path, name))
                }
                return
            }
            if (e.size < 0) exact = false
            started = true
            val direct = source != null && sessions.use(to) { c ->
                (c as? RcloneRemote)?.copyFrom(source, e.path, path) { done, total -> progress(done, if (total > 0) total else e.size) } != null
            }
            if (!direct) through(from, e, to, path, progress)
        }

        try {
            one(entry, target)
            val same = exact && sameRemote(from, entry, to, target)
            return Copied(target, same)
        } catch (e: Exception) {
            if (started) removePartial(to, target, entry.isDirectory)
            throw e
        }
    }

    /** Un fichier passe par le téléphone, dans [passage] ; effacé aussitôt envoyé. */
    private suspend fun through(from: RemoteServer, entry: RemoteEntry, to: RemoteServer, path: String, progress: (Long, Long) -> Unit) {
        passage.mkdirs()
        if (entry.size > 0 && entry.size + DiskLimits.MARGIN > passage.usableSpace) {
            throw FileOperationException(FileOperationException.Reason.NO_SPACE, entry.name)
        }
        val tmp = File(passage, "xfpass-" + java.util.UUID.randomUUID())
        // L'avancement couvre les deux moitiés du trajet.
        fun half(offset: Long) = TransferProgress { done, total ->
            val size = if (total > 0) total else entry.size
            if (size > 0) progress(offset * size + done, size * 2)
        }
        try {
            sessions.use(from) { it.downloadFile(entry.path, tmp, half(0)) }
            if (entry.size >= 0 && tmp.length() != entry.size) throw IOException("copie incomplète ${entry.path}")
            sessions.use(to) { it.uploadFile(tmp, path, half(1)) }
        } finally {
            tmp.delete()
        }
    }

    /** Vrai si les deux arbres ont les mêmes fichiers, aux mêmes tailles (noms sans tenir compte de la casse renommée). */
    private suspend fun sameRemote(from: RemoteServer, entry: RemoteEntry, to: RemoteServer, target: String): Boolean {
        val arrived = sessions.use(to) { c -> c.list(RemoteClient.parent(target)) }.firstOrNull { it.path == target } ?: return false
        suspend fun check(a: RemoteEntry, b: RemoteEntry): Boolean {
            if (a.isDirectory != b.isDirectory) return false
            if (!a.isDirectory) return b.size < 0 || a.size == b.size
            val left = sessions.use(from) { it.list(a.path) }
            val right = sessions.use(to) { it.list(b.path) }.associateBy { it.name }
            val names = ArrayList<String>()
            for (child in left) {
                val name = NameValidator.uniqueName(child.name, names, keepExtension = !child.isDirectory)
                names += name
                if (!check(child, right[name] ?: return false)) return false
            }
            return true
        }
        return check(entry, arrived)
    }

    /** Déplace [entry] vers [target] sur le même serveur : un simple changement de nom, vérifié ensuite. */
    suspend fun moveWithin(server: RemoteServer, entry: RemoteEntry, target: String) {
        if (isInto(entry, target)) throw FileOperationException(FileOperationException.Reason.INTO_ITSELF, entry.path)
        sessions.use(server) { c -> c.rename(entry.path, target) }
    }

    suspend fun delete(server: RemoteServer, entry: RemoteEntry) = sessions.use(server) { c -> c.delete(entry.path, entry.isDirectory) }

    private fun isInto(entry: RemoteEntry, target: String): Boolean {
        val source = entry.path.lowercase(Locale.ROOT)
        val into = target.lowercase(Locale.ROOT)
        return entry.isDirectory && (into == source || into.startsWith("$source/"))
    }

    /** Envoi interrompu : ce qui est incomplet est retiré du serveur, si celui-ci répond encore. */
    private suspend fun removePartial(server: RemoteServer, path: String, isDirectory: Boolean) = withContext(NonCancellable) {
        withTimeoutOrNull(20_000) {
            try {
                sessions.use(server) { it.delete(path, isDirectory) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Serveur injoignable, ou rien n'avait été créé.
            }
        }
        Unit
    }
}
