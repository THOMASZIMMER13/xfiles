package io.github.thomaszimmer13.xfiles.data.incoming

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.github.thomaszimmer13.xfiles.data.archive.isArchive
import io.github.thomaszimmer13.xfiles.data.document.DocumentReader
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.media.MediaKinds
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.domain.NameCheck
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException

/**
 * Fichier qu'une autre app demande à XFiles d'ouvrir (« Ouvrir avec XFiles »).
 * S'il se trouve dans le stockage partagé, il est ouvert à sa place ; sinon (pièce jointe d'un mail…), il est copié
 * dans le cache, d'où rien ne va dans les Récents, puis effacé quand on le ferme.
 */
class OpenedFiles(
    private val context: Context,
    private val volumeRoots: () -> List<String>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** @param copied vrai pour une copie de passage, à enregistrer si on veut la garder. */
    data class Opened(val file: File, val copied: Boolean)

    private val root = File(context.cacheDir, "recus")

    /** Copies de ce lancement : le ménage du démarrage, qui tourne en même temps, n'y touche pas. */
    private val mine: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    suspend fun receive(uri: Uri, mime: String?, progress: (Long, Long) -> Unit = { _, _ -> }): Opened = runInterruptible(Dispatchers.IO) {
        // Seulement ce qu'une autre app a le droit de donner : jamais file://, ni nos propres fichiers (H-02).
        if (!IncomingUris.acceptable(uri, context.packageName)) throw FileOperationException(FileOperationException.Reason.DENIED, uri.toString())
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        inPlace(uri)?.let { return@runInterruptible Opened(it, copied = false) }
        purge()
        if (size > 0 && size + DiskLimits.MARGIN > context.cacheDir.usableSpace) throw FileOperationException(FileOperationException.Reason.NO_SPACE, uri.toString())
        val dir = File(root, java.util.UUID.randomUUID().toString().also { mine += it })
        if (!dir.mkdirs()) throw IOException("mkdir ${dir.path}")
        val target = File(dir, usableName(name ?: uri.lastPathSegment?.substringAfterLast('/'), mime ?: context.contentResolver.getType(uri)))
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw FileOperationException(FileOperationException.Reason.NOT_FOUND, uri.toString())
            input.use { i ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var done = 0L
                    while (true) {
                        if (Thread.interrupted()) throw InterruptedException()
                        val n = i.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        progress(done, size)
                    }
                }
            }
        } catch (e: Throwable) {
            deleteRecursivelyNoFollow(dir)
            throw e
        }
        Opened(target, copied = true)
    }

    /**
     * Le fichier lui-même, si l'adresse mène à un fichier lisible du stockage partagé : un film de 4 Go n'est pas
     * recopié, et le dossier autour (sous-titres, piste suivante) reste disponible. Le chemin vient d'Android (le
     * descripteur ouvert), jamais d'un texte fourni par l'autre app, et doit mener au même contenu.
     */
    private fun inPlace(uri: Uri): File? = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
            val path = android.system.Os.readlink("/proc/self/fd/${fd.fd}")
            shared(path)?.takeIf { it.canRead() && fd.statSize >= 0 && it.length() == fd.statSize }
        }
    }.getOrNull()

    /** [path] s'il désigne un fichier existant d'un volume partagé, hors des dossiers des applications. */
    internal fun shared(path: String): File? {
        if (!path.startsWith("/")) return null
        val file = File(path).canonicalFile
        val volume = volumeRoots().mapNotNull { runCatching { File(it).canonicalFile }.getOrNull() }
            .firstOrNull { file.path.startsWith(it.path.trimEnd(File.separatorChar) + File.separator) } ?: return null
        val inside = file.path.removePrefix(volume.path).trimStart(File.separatorChar)
        if (inside.startsWith("Android/", ignoreCase = true)) return null
        return file.takeIf { it.isFile }
    }

    /** Nom sans danger, avec une extension qu'XFiles sait reconnaître si le type l'indique. */
    internal fun usableName(raw: String?, mime: String?): String {
        val clean = raw?.replace('/', '_')?.map { if (it.code < 32 || it in NameValidator.FORBIDDEN) '_' else it }?.joinToString("")?.trim()
            ?.takeIf { NameValidator.check(it, emptyList()) is NameCheck.Valid } ?: "Fichier"
        if (kindOf(clean) != null) return clean
        val ext = mime?.lowercase()?.substringBefore(';')?.trim()?.let { EXTENSIONS[it] ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: return clean
        val named = "$clean.$ext"
        return if (kindOf(named) != null) named else clean
    }

    enum class Kind { ARCHIVE, DOCUMENT, MEDIA, PLAYLIST }

    /** Efface les copies de passage de plus d'un jour ; toutes au démarrage. */
    fun purge(all: Boolean = false) {
        root.listFiles()?.filter { if (all) it.name !in mine else now() - it.lastModified() > DAY_MS }?.forEach { deleteRecursivelyNoFollow(it) }
    }

    /** Fichier refermé : sa copie de passage n'a plus lieu d'être. */
    fun forget(opened: Opened) {
        val dir = opened.file.parentFile ?: return
        if (opened.copied && dir.parentFile == root) deleteRecursivelyNoFollow(dir, root)
    }

    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** Types que la table d'Android ne connaît pas toujours. */
        private val EXTENSIONS = mapOf(
            "application/x-zip-compressed" to "zip",
            "application/x-7z-compressed" to "7z",
            "application/vnd.rar" to "rar",
            "application/x-rar" to "rar",
            "application/x-rar-compressed" to "rar",
            "application/x-gzip" to "gz",
            "application/gzip" to "gz",
            "application/x-xz" to "xz",
            "application/x-bzip2" to "bz2",
            "application/x-iso9660-image" to "iso",
            "application/zip" to "zip",
            "application/x-tar" to "tar",
            "application/pdf" to "pdf",
            "application/epub+zip" to "epub",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
            "application/vnd.oasis.opendocument.text" to "odt",
            "application/json" to "json",
            "application/xml" to "xml",
            "text/xml" to "xml",
            "text/plain" to "txt",
            "text/html" to "html",
            "text/csv" to "csv",
            "text/comma-separated-values" to "csv",
            "audio/mpeg" to "mp3",
            "audio/ogg" to "ogg",
            "application/ogg" to "ogg",
            "audio/flac" to "flac",
            "audio/x-wav" to "wav",
            "audio/wav" to "wav",
            "video/mp4" to "mp4",
            "video/webm" to "webm",
            "video/x-matroska" to "mkv",
            "text/markdown" to "md",
            "text/x-markdown" to "md",
            "audio/mp4" to "m4a",
            "audio/x-m4b" to "m4b",
        )

        /** Ce qu'XFiles sait en faire, ou null. */
        fun kindOf(name: String): Kind? = when {
            isArchive(name) -> Kind.ARCHIVE
            MediaKinds.isPlaylist(name) -> Kind.PLAYLIST
            MediaKinds.isMedia(name) -> Kind.MEDIA
            DocumentReader.supports(name) -> Kind.DOCUMENT
            else -> null
        }
    }
}
