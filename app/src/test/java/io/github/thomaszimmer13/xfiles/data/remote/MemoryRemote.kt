package io.github.thomaszimmer13.xfiles.data.remote

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** Serveur en mémoire pour les tests : dossiers, tailles, dates, pannes à la demande. */
class MemoryRemote {
    class Node(val bytes: ByteArray?, var time: Long)

    val nodes: MutableMap<String, Node> = ConcurrentHashMap()
    var clock = 1_700_000_000_000L

    /** Appelé avant chaque action (« upload /a.txt »…) ; peut lancer une erreur. */
    @Volatile var before: (String) -> Unit = {}
    val calls: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    /** Un serveur qui ne donne pas les dates. */
    var hidesTimes = false

    /** Un compte en ligne : envois tout ou rien, taille des documents changée par le service (OneDrive). */
    var cloud = false

    /** Noms en double dans un dossier (Google Drive). */
    val twins = HashSet<String>()

    fun file(path: String, text: String, time: Long = clock) = apply {
        var parent = RemoteClient.parent(path)
        while (parent != "/") {
            nodes.putIfAbsent(parent, Node(null, clock))
            parent = RemoteClient.parent(parent)
        }
        nodes[path] = Node(text.toByteArray(), time)
    }

    fun dir(path: String) = apply { nodes[path] = Node(null, clock) }
    fun text(path: String) = nodes[path]?.bytes?.decodeToString()
    fun files() = nodes.filterValues { it.bytes != null }.keys.sorted()

    fun client(): RemoteClient = object : RemoteClient {
        private fun step(action: String) {
            calls += action
            before(action)
        }

        override val isAlive = true
        override val atomicUploads get() = cloud
        override fun replaceFile(source: java.io.File, path: String, progress: TransferProgress?) =
            if (cloud) uploadFile(source, path, progress) else super.replaceFile(source, path, progress)

        override fun list(path: String): List<RemoteEntry> {
            step("list $path")
            if (path != "/" && nodes[path]?.bytes != null || path != "/" && path !in nodes) throw RemoteException(RemoteException.Reason.NOT_FOUND, path)
            return nodes.entries.filter { it.key != "/" && RemoteClient.parent(it.key) == path }.map { (p, n) ->
                RemoteEntry(RemoteClient.nameOf(p), p, n.bytes == null, (n.bytes?.size?.toLong() ?: 0) + if (cloud && n.bytes != null) 100 else 0, if (hidesTimes) 0 else n.time)
            }.flatMap { if (it.path in twins) listOf(it, it) else listOf(it) }
        }

        override fun download(path: String, out: OutputStream, progress: TransferProgress?) {
            step("download $path")
            out.write(nodes[path]?.bytes ?: throw RemoteException(RemoteException.Reason.NOT_FOUND, path))
        }

        override fun upload(input: InputStream, size: Long, path: String, progress: TransferProgress?) {
            // Commencé avant la panne : un fichier tronqué reste sur le serveur, comme en vrai.
            val bytes = input.readBytes()
            nodes[path] = Node(bytes.copyOf(bytes.size / 2), clock)
            step("upload $path")
            clock += 60_000
            nodes[path] = Node(bytes, clock)
        }

        override fun mkdir(path: String) {
            step("mkdir $path")
            if (path in nodes) throw RemoteException(RemoteException.Reason.EXISTS, path)
            dir(path)
        }

        override fun rename(from: String, to: String) {
            step("rename $from $to")
            if (to in nodes) throw RemoteException(RemoteException.Reason.EXISTS, to)
            nodes.keys.filter { it == from || it.startsWith("$from/") }.forEach { nodes[to + it.removePrefix(from)] = nodes.remove(it)!! }
        }

        override fun delete(path: String, isDirectory: Boolean) {
            step("delete $path")
            nodes.keys.filter { it == path || it.startsWith("$path/") }.forEach { nodes.remove(it) }
        }

        override fun close() = Unit
    }
}
