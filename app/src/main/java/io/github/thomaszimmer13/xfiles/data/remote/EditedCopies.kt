package io.github.thomaszimmer13.xfiles.data.remote

import io.github.thomaszimmer13.xfiles.data.document.TextFileCodec
import io.github.thomaszimmer13.xfiles.data.vault.Vaults
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Copies de fichiers distants ouvertes dans une autre application. Si l'une d'elles y est modifiée, XFiles s'en
 * aperçoit au retour et propose de la renvoyer ; sans cela, la modification restait dans une copie de passage et
 * était perdue. La liste survit à un arrêt de l'app, sauf pour les coffres : un nom déchiffré ne s'écrit nulle part.
 */
class EditedCopies(private val journal: File) {

    /** [size] et [time] : la copie locale à l'ouverture ; [remoteSize] et [remoteTime] : l'original, pour voir s'il a changé. */
    data class Copy(
        val local: File,
        val serverId: String,
        val remotePath: String,
        val size: Long,
        val time: Long,
        val remoteSize: Long,
        val remoteTime: Long,
    ) {
        val name: String get() = RemoteClient.nameOf(remotePath)
        val inVault: Boolean get() = serverId.startsWith(Vaults.ID_PREFIX)
        val changed: Boolean get() = local.isFile && (local.length() != size || local.lastModified() != time)
    }

    private val copies = LinkedHashMap<String, Copy>()

    init {
        runCatching {
            val array = JSONArray(journal.readText())
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val copy = Copy(
                    File(o.getString("local")), o.getString("server"), o.getString("path"),
                    o.getLong("size"), o.getLong("time"), o.getLong("remoteSize"), o.getLong("remoteTime"),
                )
                if (copy.local.isFile) copies[copy.local.path] = copy
            }
        }
    }

    /** [local], copie à jour de [entry], va être ouverte ailleurs. */
    @Synchronized
    fun watch(local: File, serverId: String, entry: RemoteEntry) {
        if (copies[local.path]?.changed == true) return
        copies[local.path] = Copy(local, serverId, entry.path, local.length(), local.lastModified(), entry.size, entry.lastModified)
        // Les plus anciennes, jamais modifiées, sont oubliées : la liste reste courte.
        val old = copies.values.filterNot { it.changed }
        old.take((old.size - MAX_WATCHED).coerceAtLeast(0)).forEach { copies.remove(it.local.path) }
        save()
    }

    /** Copies modifiées et pas encore renvoyées. */
    @Synchronized
    fun changed(): List<Copy> = copies.values.filter { it.changed }

    fun isChanged(local: File): Boolean = synchronized(this) { copies[local.path]?.changed == true }

    @Synchronized
    fun forget(copy: Copy) {
        copies.remove(copy.local.path)
        save()
    }

    /** Modification abandonnée : la copie est effacée, l'original sera relu à la prochaine ouverture. */
    fun discard(copy: Copy) {
        forget(copy)
        copy.local.delete()
    }

    @Synchronized
    fun forgetServer(serverId: String) {
        if (copies.values.removeAll { it.serverId == serverId }) save()
    }

    /**
     * Renvoie [copy] sur son serveur. L'original n'est remplacé que s'il est tel qu'on l'avait ouvert ; s'il a changé
     * entre-temps (ou si [beside]), la version modifiée est enregistrée à côté, sous un autre nom.
     * @return le nom sous lequel elle est enregistrée.
     */
    fun save(client: RemoteClient, copy: Copy, besideName: (String) -> String, beside: Boolean = false, progress: TransferProgress? = null): String {
        val size = copy.local.length()
        val time = copy.local.lastModified()
        val parent = RemoteClient.parent(copy.remotePath)
        val siblings = client.list(parent)
        val original = siblings.firstOrNull { it.path == copy.remotePath }
        // Taille inconnue : document Google converti à la volée, qui ne se remplace pas.
        val same = original != null && original.size >= 0 && original.size == copy.remoteSize && original.lastModified == copy.remoteTime
        if (original != null && (beside || !same)) {
            val name = NameValidator.uniqueName(besideName(copy.name), siblings.map { it.name }, keepExtension = true)
            client.createFile(copy.local, RemoteClient.child(parent, name), progress)
            // Modifiée encore pendant l'envoi : gardée, elle sera proposée de nouveau.
            if (copy.local.length() == size && copy.local.lastModified() == time) discard(copy)
            return name
        }
        if (original == null) client.createFile(copy.local, copy.remotePath, progress) else client.replaceFile(copy.local, copy.remotePath, progress)
        val sent = client.list(parent).firstOrNull { it.path == copy.remotePath }
        synchronized(this) {
            var known = time
            if (sent != null && sent.lastModified > 0 && copy.local.length() == size && copy.local.lastModified() == time) {
                // Même date que sur le serveur : la copie reste réutilisable à la prochaine ouverture.
                if (copy.local.setLastModified(sent.lastModified)) known = copy.local.lastModified()
            }
            copies[copy.local.path] = copy.copy(size = size, time = known, remoteSize = sent?.size ?: size, remoteTime = sent?.lastModified ?: 0L)
            save()
        }
        return copy.name
    }

    private fun save() {
        val array = JSONArray()
        copies.values.filterNot { it.inVault }.forEach {
            array.put(
                JSONObject().put("local", it.local.path).put("server", it.serverId).put("path", it.remotePath)
                    .put("size", it.size).put("time", it.time).put("remoteSize", it.remoteSize).put("remoteTime", it.remoteTime),
            )
        }
        runCatching {
            journal.parentFile?.mkdirs()
            TextFileCodec.writeAtomically(journal, array.toString().toByteArray(Charsets.UTF_8))
        }
    }

    private companion object {
        const val MAX_WATCHED = 50
    }
}
