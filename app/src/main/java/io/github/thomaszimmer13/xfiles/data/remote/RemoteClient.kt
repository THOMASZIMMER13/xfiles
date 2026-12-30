package io.github.thomaszimmer13.xfiles.data.remote

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

enum class Protocol(val defaultPort: Int, val scheme: String, val cloud: Boolean = false) {
    SMB(445, "smb"),
    SFTP(22, "sftp"),
    FTP(21, "ftp"),

    /** FTP chiffré (FTPS explicite, AUTH TLS). */
    FTPS(21, "ftps"),
    WEBDAV(443, "webdav"),

    /**
     * Compte en ligne par rclone (Google Drive, OneDrive, Dropbox…) : [RemoteServer.host] = type de
     * service rclone (« drive »), [RemoteServer.basePath] = nom de sa configuration rclone.
     */
    CLOUD(443, "cloud", cloud = true),

    /** Dossier Android (data, obb) par Shizuku : « serveur » virtuel, jamais enregistré. */
    SHIZUKU(0, "android"),

    /** Coffre chiffré par rclone « crypt » (voir Vaults). */
    VAULT(0, "coffre"),
}

/**
 * Un serveur enregistré. [basePath] : partage SMB (« Public »), dossier de départ SFTP/FTP,
 * ou chemin WebDAV (« /remote.php/dav/files/thomas » pour Nextcloud).
 */
data class RemoteServer(
    val id: String,
    val protocol: Protocol,
    val name: String,
    val host: String,
    val port: Int = protocol.defaultPort,
    val basePath: String = "",
    val username: String = "",
    val password: String = "",
    /** SMB : domaine ou groupe de travail (souvent vide). */
    val domain: String = "",
    /** WebDAV : https (sinon http). */
    val secure: Boolean = true,
    /** SFTP : empreinte de la clé du serveur acceptée la première fois. */
    val hostKey: String = "",
    /** SFTP : texte de la clé privée (vide : mot de passe seulement), et sa phrase secrète. */
    val privateKey: String = "",
    val passphrase: String = "",
) {
    /** Jamais les secrets dans un journal ou un message d'erreur. */
    override fun toString() = "RemoteServer($id, $protocol, $displayAddress)"

    val anonymous: Boolean get() = username.isBlank()
    val displayAddress: String get() = if (protocol.cloud || protocol == Protocol.VAULT || protocol == Protocol.SHIZUKU) host else "${protocol.scheme}://$host" + (if (port != protocol.defaultPort) ":$port" else "") + basePath.let { if (it.isEmpty() || it.startsWith("/")) it else "/$it" }
}

/** Élément d'un dossier distant. [path] : chemin absolu sur le serveur, « /Photos/2026/a.jpg ». */
data class RemoteEntry(val name: String, val path: String, val isDirectory: Boolean, val size: Long, val lastModified: Long)

/** Échec d'une opération distante, avec une raison que l'interface sait annoncer. */
class RemoteException(val reason: Reason, message: String? = null, cause: Throwable? = null) : IOException(message ?: reason.name, cause) {
    enum class Reason {
        UNREACHABLE, AUTH, NOT_FOUND, DENIED, EXISTS, TLS, PROTOCOL,

        /** Connexion non chiffrée demandée vers un serveur hors du réseau local (N-06). */
        CLEARTEXT,

        /** Clé privée SFTP illisible, ou phrase secrète fausse. */
        KEY,
    }
}

/** Clé SFTP inconnue (première connexion) ou changée : l'utilisateur doit décider. */
class HostKeyException(val fingerprint: String, val changed: Boolean) : IOException("host key $fingerprint")

/** Progression d'un transfert : octets faits (le total peut être inconnu, -1). */
fun interface TransferProgress {
    fun onProgress(done: Long, total: Long)
}

/**
 * Accès à un serveur : une connexion, utilisée par une opération à la fois (voir RemoteSessions).
 * Les chemins sont absolus côté serveur et commencent par « / ».
 */
interface RemoteClient : Closeable {
    fun list(path: String): List<RemoteEntry>

    fun download(path: String, out: OutputStream, progress: TransferProgress? = null)

    fun upload(input: InputStream, size: Long, path: String, progress: TransferProgress? = null)

    /** Télécharge [path] dans [target] (créé ou remplacé). Un compte en ligne écrit directement dedans, sans copie de passage. */
    fun downloadFile(path: String, target: File, progress: TransferProgress? = null) =
        target.outputStream().use { download(path, it, progress) }

    /** Envoie [source] vers [path], sans copie de passage. */
    fun uploadFile(source: File, path: String, progress: TransferProgress? = null) =
        source.inputStream().use { upload(it, source.length(), path, progress) }

    /** Crée [path] (qui n'existe pas) avec [source] ; en cas d'échec, rien d'incomplet n'y reste. */
    fun createFile(source: File, path: String, progress: TransferProgress? = null) {
        try {
            uploadFile(source, path, progress)
            val sent = list(parent(path)).firstOrNull { it.path == path }
            if (sent == null || (sent.size >= 0 && sent.size != source.length())) throw RemoteException(RemoteException.Reason.PROTOCOL, path)
        } catch (e: Exception) {
            uninterrupted { delete(path, false) }
            throw e
        }
    }

    /** Vrai si un envoi interrompu ne laisse jamais de fichier tronqué (comptes en ligne). */
    val atomicUploads: Boolean get() = false

    /**
     * Envoie [source] sous le nom [path] (libre), qui n'apparaît qu'une fois l'envoi fini : même un arrêt brutal n'y
     * laisse rien de tronqué. La taille reçue est à vérifier par l'appelant.
     */
    fun uploadWhole(source: File, path: String, progress: TransferProgress? = null) {
        if (atomicUploads) return uploadFile(source, path, progress)
        val fresh = child(parent(path), unfinishedName())
        try {
            uploadFile(source, fresh, progress)
            rename(fresh, path)
        } catch (e: Exception) {
            uninterrupted { delete(fresh, false) }
            throw e
        }
    }

    /**
     * Remplace le fichier [path] par [source] sans jamais laisser l'ancien ni le nouveau à moitié écrit : envoi sous
     * un nom provisoire, vérification de la taille, puis échange des noms. En cas d'échec, l'ancien reste.
     */
    fun replaceFile(source: File, path: String, progress: TransferProgress? = null) {
        val id = java.util.UUID.randomUUID().toString().take(8)
        val fresh = child(parent(path), unfinishedName(id))
        val old = child(parent(path), ".xfiles-$id-ancien")
        createFile(source, fresh, progress)
        try {
            rename(path, old)
        } catch (e: Exception) {
            uninterrupted { delete(fresh, false) }
            throw e
        }
        try {
            rename(fresh, path)
        } catch (e: Exception) {
            uninterrupted { rename(old, path) }
            uninterrupted { delete(fresh, false) }
            throw e
        }
        uninterrupted { delete(old, false) }
    }

    fun mkdir(path: String)

    fun rename(from: String, to: String)

    /** Supprime un fichier, ou un dossier et tout son contenu. */
    fun delete(path: String, isDirectory: Boolean)

    /** Vrai si la connexion est encore utilisable. */
    val isAlive: Boolean

    companion object {
        fun connect(
            server: RemoteServer,
            rclone: Rclone? = null,
            vaultKey: (String) -> String? = { null },
            shizuku: (() -> io.github.thomaszimmer13.xfiles.data.shizuku.IFileService)? = null,
        ): RemoteClient = when (server.protocol) {
            Protocol.SFTP -> SftpRemote(server)
            Protocol.FTP, Protocol.FTPS -> FtpRemote(server)
            Protocol.WEBDAV -> WebDavRemote(server)
            Protocol.SMB -> SmbRemote(server)
            Protocol.CLOUD -> requireNotNull(rclone).let { RcloneRemote(server.basePath, it, it.transferDir) }
            Protocol.VAULT -> requireNotNull(rclone).let {
                val key = vaultKey(server.id) ?: throw RemoteException(RemoteException.Reason.AUTH, "coffre verrouillé")
                RcloneRemote(io.github.thomaszimmer13.xfiles.data.vault.Vaults.remoteOf(server, key), it, it.transferDir)
            }
            Protocol.SHIZUKU -> io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuRemote(requireNotNull(shizuku))
        }

        private fun unfinishedName(id: String = java.util.UUID.randomUUID().toString().take(8)) = ".xfiles-$id-nouveau"

        /** Nom provisoire d'un envoi en cours. */
        fun isUnfinished(name: String) = Regex("""\.xfiles-[0-9a-f]{8}-nouveau""").matches(name)

        /**
         * Nom d'élément acceptable venu d'un serveur, ou null : un nom vide, « . », « .. » ou contenant
         * « / » ou un caractère nul permettrait d'écrire hors du dossier prévu (C-01).
         * « \ » reste permis : ce n'est pas un séparateur sous Android (fichiers Linux légitimes).
         */
        fun safeName(name: String): String? = name.takeIf {
            it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\u0000' !in it
        }

        /** Vrai si [file] est [root] ou se trouve dessous (chemins canoniques, liens résolus). */
        fun inside(root: java.io.File, file: java.io.File): Boolean {
            val r = root.canonicalPath
            val p = file.canonicalPath
            return p == r || p.startsWith(r + java.io.File.separator)
        }

        /** Remise en ordre après un échec : tentée même si le fil a été interrompu (annulation), sans masquer l'erreur. */
        private fun uninterrupted(block: () -> Unit) {
            val interrupted = Thread.interrupted()
            runCatching(block)
            if (interrupted) Thread.currentThread().interrupt()
        }

        /** « /a/b » + « c » → « /a/b/c ». */
        fun child(parent: String, name: String) = if (parent.endsWith("/")) parent + name else "$parent/$name"

        fun parent(path: String): String = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

        fun nameOf(path: String): String = path.trimEnd('/').substringAfterLast('/')
    }
}

/** Copie d'un flux avec progression, interrompue si le fil est interrompu (annulation). */
internal fun copyWithProgress(input: InputStream, out: OutputStream, total: Long, progress: TransferProgress?) {
    val buffer = ByteArray(64 * 1024)
    var done = 0L
    var lastReport = 0L
    while (true) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        val n = input.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
        done += n
        if (progress != null && done - lastReport >= 256 * 1024) {
            lastReport = done
            progress.onProgress(done, total)
        }
    }
    progress?.onProgress(done, total)
}
