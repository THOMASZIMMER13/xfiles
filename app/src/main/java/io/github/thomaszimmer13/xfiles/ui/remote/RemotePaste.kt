package io.github.thomaszimmer13.xfiles.ui.remote

import android.app.Application
import io.github.thomaszimmer13.xfiles.AppContainer
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.ClipContent
import io.github.thomaszimmer13.xfiles.data.transfer.ClipItem
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import io.github.thomaszimmer13.xfiles.ui.explorer.message
import java.io.File

/**
 * « Coller ici » quand un serveur est concerné, d'un côté ou des deux. Passe par la file d'attente commune.
 * Un élément à la fois : une coupure ne fait reprendre que celui en cours, et ce qui n'est pas passé reste dans le
 * presse-papiers pour réessayer. L'original d'un déplacement n'est effacé qu'une fois la copie vérifiée.
 */
class RemotePaste(private val app: Application, private val container: AppContainer) {
    private val copier = container.copier

    /** Colle dans le dossier [dir] du téléphone des éléments d'un serveur. */
    fun toPhone(clip: ClipContent, dir: String, folder: String): Boolean {
        var first: String? = null
        return launch(clip, folder, target = dir, done = {}, created = { first?.let { dir to it } }) { source, report ->
            val from = source ?: return@launch { true }
            { item ->
                val entry = copier.find(from, item.path)
                val copied = copier.download(from, entry, File(dir), report)
                if (first == null) first = copied.path
                if (clip.mode == TransferMode.MOVE && copied.verified) copier.delete(from, entry)
                clip.mode == TransferMode.COPY || copied.verified
            }
        }
    }

    /** Colle dans le dossier [path] de [server] des éléments du téléphone, d'un autre serveur ou de celui-ci. */
    fun toServer(clip: ClipContent, server: RemoteServer, path: String, folder: String, done: () -> Unit): Boolean {
        val moving = clip.mode == TransferMode.MOVE
        return launch(clip, folder, to = server, target = server.id + path, done = done) { source, report ->
            val existing = container.remote.use(server) { it.list(path) }.map { it.name }.toMutableList()
            fun freeName(item: ClipItem) = NameValidator.uniqueName(item.name, existing, keepExtension = !item.isDirectory).also { existing += it }
            if (source == null) {
                { item ->
                    val file = File(item.path)
                    val sent = copier.upload(server, file, RemoteClient.child(path, freeName(item)), verify = moving, report)
                    !moving || (sent.verified && deleteRecursivelyNoFollow(file))
                }
            } else {
                { item ->
                    val entry = copier.find(source, item.path)
                    val same = source.id == server.id
                    when {
                        // Déjà dans ce dossier : rien à déplacer.
                        moving && same && RemoteClient.parent(item.path) == path -> true
                        moving && same -> {
                            copier.moveWithin(server, entry, RemoteClient.child(path, freeName(item)))
                            container.preferences.onRemotePathRenamed(server.id, item.path, RemoteClient.child(path, existing.last()))
                            true
                        }
                        else -> {
                            val copied = copier.copy(source, entry, server, RemoteClient.child(path, freeName(item)), report)
                            if (moving && copied.verified) copier.delete(source, entry)
                            !moving || copied.verified
                        }
                    }
                }
            }
        }
    }

    /**
     * @param prepare reçoit le serveur d'origine (null : le téléphone) et de quoi signaler l'avancement ; renvoie ce
     * qu'il faut faire de chaque élément, qui renvoie faux si l'original d'un déplacement a dû être gardé.
     */
    private fun launch(
        clip: ClipContent,
        folder: String,
        target: String,
        done: () -> Unit,
        to: RemoteServer? = null,
        created: () -> Pair<String, String>? = { null },
        prepare: suspend (RemoteServer?, (Long, Long) -> Unit) -> (suspend (ClipItem) -> Boolean),
    ): Boolean {
        val moving = clip.mode == TransferMode.MOVE
        val res = app.resources
        val subject = if (clip.items.size == 1) clip.items.first().name else res.getQuantityString(R.plurals.items_count, clip.items.size, clip.items.size)
        val label = app.getString(if (moving) R.string.started_move else R.string.started_copy, subject, folder)
        var cloud = false
        return container.transfers.launchRemote(
            label,
            onError = { transferErrorText(app, container, it, cloud, subject) },
            owners = setOfNotNull(clip.serverId, to?.id),
            key = listOf(clip, target),
            created = created,
        ) { report ->
            try {
                if (clip.serverId != null && container.servers.servers.value.isEmpty()) container.servers.load()
                val source = clip.serverId?.let { container.servers.get(it) ?: throw RemoteException(RemoteException.Reason.NOT_FOUND, "serveur") }
                cloud = source?.protocol?.cloud == true || to?.protocol?.cloud == true
                val one = prepare(source, report)
                var kept = 0
                for ((index, item) in clip.items.withIndex()) {
                    try {
                        if (!one(item)) kept++
                    } catch (e: Exception) {
                        // Ce qui n'est pas passé reste dans le presse-papiers, pour réessayer.
                        if (container.clipboard.content.value == clip) container.clipboard.set(clip.items.drop(index), clip.mode, clip.serverId)
                        throw e
                    }
                }
                if (container.clipboard.content.value == clip) container.clipboard.clear()
                val plural = if (moving) R.plurals.pasted_move else R.plurals.pasted_copy
                listOfNotNull(
                    res.getQuantityString(plural, clip.items.size, clip.items.size, clip.items.first().name, folder),
                    if (kept > 0) res.getQuantityString(R.plurals.remote_move_kept, kept, kept) else null,
                ).joinToString(" ")
            } finally {
                done()
            }
        }
    }
}

/** Message d'un échange avec un serveur qui a échoué, quelle qu'en soit la cause. */
fun transferErrorText(app: Application, container: AppContainer, e: Throwable, cloud: Boolean, subject: String = ""): String = when {
    // Comptes perdus parce que leur configuration était abîmée : on le dit plutôt qu'« accès refusé ».
    cloud && container.rclone.configWasReset && e is RemoteException && e.reason == RemoteException.Reason.AUTH -> app.getString(R.string.cloud_config_reset)
    // Téléphone plein : dit clairement, et non « erreur du serveur ».
    DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE -> app.getString(R.string.remote_error_no_space)
    e is FileOperationException && e.reason == FileOperationException.Reason.NO_SPACE -> app.getString(R.string.remote_error_no_space)
    e is FileOperationException -> app.getString(e.reason.message(), subject)
    else -> remoteErrorText(app, e, cloud)
}
