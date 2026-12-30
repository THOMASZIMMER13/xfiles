package io.github.thomaszimmer13.xfiles.data.transfer

import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinksOrThrow
import io.github.thomaszimmer13.xfiles.data.fs.walkNoLinks
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException.Reason
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

enum class TransferMode { COPY, MOVE }

/** Réponse de l'utilisateur quand le nom existe déjà dans le dossier de destination. */
enum class ConflictChoice { REPLACE, KEEP_BOTH, SKIP }

sealed interface TransferResult {
    /** [unreadable] : dossiers interdits, dont le contenu n'a pas pu être copié. */
    data class Done(val path: String, val unreadable: Int = 0) : TransferResult
    data object Skipped : TransferResult

    /** Déplacement vers le dossier où l'élément se trouve déjà : rien à faire. */
    data object AlreadyHere : TransferResult
}

data class ClipItem(val path: String, val name: String, val isDirectory: Boolean)

/** @param serverId serveur, compte ou coffre d'où viennent les éléments ; null : le téléphone. */
data class ClipContent(val items: List<ClipItem>, val mode: TransferMode, val serverId: String? = null)

/** Suivi d'un transfert : octets écrits, et demande d'annulation vérifiée à chaque bloc. */
interface TransferListener {
    fun onBytes(count: Long) {}
    val isCancelled: Boolean get() = false

    companion object {
        val NONE = object : TransferListener {}
    }
}

/** Levée quand l'utilisateur annule ; ce qui était en cours d'écriture a déjà été retiré. */
class TransferCancelledException : IOException("Transfert annulé")

/** Taille totale d'un fichier ou d'un dossier, contenu compris. */
fun sizeOf(file: File): Long =
    if (file.isDirectory) file.walkNoLinks().filter { it.isFile }.sumOf { it.length() } else file.length()

/** Copie un flux par blocs, en signalant la progression et en s'arrêtant si l'utilisateur annule ; renvoie les octets copiés. */
fun copyStream(input: InputStream, output: OutputStream, listener: TransferListener): Long {
    val buffer = ByteArray(256 * 1024)
    var total = 0L
    while (true) {
        if (listener.isCancelled) throw TransferCancelledException()
        val read = input.read(buffer)
        if (read < 0) break
        output.write(buffer, 0, read)
        total += read
        listener.onBytes(read.toLong())
    }
    return total
}

/**
 * Presse-papiers de fichiers de l'app (distinct du presse-papiers texte d'Android) :
 * « Copier » ou « Déplacer » le remplit, « Coller ici » le vide après un déplacement.
 * Il est partagé entre tous les dossiers et tous les onglets.
 */
class FileClipboard {
    private val _content = MutableStateFlow<ClipContent?>(null)
    val content: StateFlow<ClipContent?> = _content.asStateFlow()

    fun set(items: List<ClipItem>, mode: TransferMode, serverId: String? = null) {
        _content.value = if (items.isEmpty()) null else ClipContent(items, mode, serverId)
    }

    fun clear() {
        _content.value = null
    }
}

/**
 * Copie et déplacement sur le stockage local. Opérations bloquantes : à appeler hors du fil principal.
 *
 * Un déplacement sur le même volume est un simple renommage, instantané ; entre deux volumes
 * (mémoire interne → carte SD), c'est une copie suivie de la suppression de l'original.
 */
class LocalTransfer(
    /** Dossiers où un remplacement est en cours, pour réparer après un arrêt brutal (null : aucun). */
    private val journal: File? = null,
    /**
     * Renommage des éléments temporaires d'un remplacement. Sur la mémoire interne (FUSE), les cartes
     * SD et clés USB (FAT, exFAT) montées en accès direct, renommer dans un même dossier fonctionne ;
     * s'il est refusé (volume particulier, lecture seule partielle), on se replie sur l'ancienne
     * méthode plutôt que de bloquer le remplacement. Paramètre remplaçable pour les tests.
     */
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    /** Contenu d'un dossier ; lance une erreur s'il est illisible. Remplaçable pour les tests. */
    private val children: (File) -> List<File> = File::childrenNoLinksOrThrow,
) {

    /**
     * Éléments de [sources] dont le nom existe déjà dans [targetDir] et qui demanderont un choix.
     * Ne compte pas la copie dans son propre dossier (dupliquée automatiquement en « Facture 2.pdf »)
     * ni le déplacement vers le dossier actuel (rien à faire).
     */
    fun conflicts(sources: List<String>, targetDir: String): Set<String> {
        val dir = File(targetDir)
        val existing = dir.list()?.mapTo(HashSet()) { it.lowercase(Locale.ROOT) } ?: return emptySet()
        return sources.filterTo(HashSet()) { path ->
            val src = File(path)
            src.parentFile?.path != dir.path && src.name.lowercase(Locale.ROOT) in existing
        }
    }

    /**
     * Copie ou déplace [source] dans [targetDir].
     * @param choice réponse en cas de conflit de nom ; obligatoire si [conflicts] l'a signalé.
     */
    fun transfer(
        source: String,
        targetDir: String,
        mode: TransferMode,
        choice: ConflictChoice?,
        listener: TransferListener = TransferListener.NONE,
    ): TransferResult {
        val src = File(source)
        val dir = File(targetDir)
        if (!src.exists()) fail(Reason.NOT_FOUND, source)
        if (!dir.isDirectory) fail(Reason.NOT_FOUND, targetDir)
        if (isInto(src, dir)) fail(Reason.INTO_ITSELF, source)

        val sameParent = src.parentFile?.path == dir.path
        if (sameParent && mode == TransferMode.MOVE) return TransferResult.AlreadyHere

        val names = dir.list()?.toList().orEmpty()
        val clash = names.firstOrNull { it.equals(src.name, ignoreCase = true) }
        val keepExtension = !src.isDirectory
        val replace = !sameParent && clash != null && choice == ConflictChoice.REPLACE
        val name = when {
            // Copier dans le même dossier : on duplique, comme sur iOS.
            sameParent -> NameValidator.uniqueName(src.name, names, keepExtension)
            clash == null -> src.name
            choice == null -> fail(Reason.ALREADY_EXISTS, source)
            choice == ConflictChoice.SKIP -> return TransferResult.Skipped
            choice == ConflictChoice.KEEP_BOTH -> NameValidator.uniqueName(src.name, names, keepExtension)
            else -> src.name
        }
        if (!dir.canWrite()) fail(Reason.DENIED, targetDir)
        val target = File(dir, name)

        val copy = Copy(mode, listener)
        if (replace) {
            replace(src, File(dir, clash!!), target, copy)
        } else {
            place(src, target, copy)
        }
        return TransferResult.Done(target.path, copy.unreadable)
    }

    /**
     * Vrai si [dir] est [src] ou se trouve dessous. Chemins canoniques et sans tenir compte de la casse,
     * comme le stockage d'Android : sinon la copie d'un dossier dans lui-même ne s'arrêterait jamais.
     */
    private fun isInto(src: File, dir: File): Boolean {
        fun key(f: File) = (runCatching { f.canonicalPath }.getOrNull() ?: f.absolutePath).lowercase(Locale.ROOT)
        if (dir.path == src.path || dir.path.startsWith(src.path + "/")) return true
        val s = key(src)
        val d = key(dir)
        return src.isDirectory && (d == s || d.startsWith("$s/"))
    }

    /** Copie en cours : mode, suivi, et dossiers dont le contenu n'a pas pu être lu. */
    private class Copy(val mode: TransferMode, val listener: TransferListener) {
        var unreadable = 0
    }

    /**
     * Copie ou déplacement vers [target], qui n'existe pas encore. La copie se fait sous un nom provisoire
     * caché : après un arrêt brutal, aucun fichier tronqué ne porte le nom définitif (audit A-04).
     */
    private fun place(src: File, target: File, copy: Copy) {
        if (copy.mode == TransferMode.MOVE && rename(src, target)) {
            copy.listener.onBytes(sizeOf(target))
            return
        }
        val dir = target.parentFile!!
        val fresh = File(dir, "$REPLACE_PREFIX${newId()}-n-")
        note(dir, add = true)
        try {
            copy(src, fresh, copy)
            if (!rename(fresh, target)) {
                // Volume qui refuse ce renommage : copie directe, comme avant.
                deleteRecursivelyNoFollow(fresh)
                copy(src, target, copy)
            }
            removeSource(src, copy)
        } finally {
            deleteRecursivelyNoFollow(fresh)
            note(dir, add = false)
        }
    }

    /**
     * Remplace [old] par [src] sans jamais perdre les deux (H-03, revu à l'audit A-03) :
     * - déplacement sur le même volume : l'ancien est mis de côté (« -a- »), puis l'original prend sa place
     *   d'un seul renommage. Il ne porte donc jamais un nom provisoire que [recover] effacerait ;
     * - sinon, copie complète sous un nom provisoire (« -n- »), l'ancien est mis de côté, le nouveau prend
     *   le nom définitif, et seulement ensuite l'ancien (et l'original d'un déplacement) est supprimé.
     * Un arrêt brutal est réparé au démarrage par [recover].
     */
    private fun replace(src: File, old: File, target: File, copy: Copy) {
        val dir = target.parentFile!!
        val id = newId()
        val aside = File(dir, "$REPLACE_PREFIX$id-a-${old.name}")
        val fresh = File(dir, "$REPLACE_PREFIX$id-n-")
        // Nom trop long pour être mis de côté : l'ancien ne sera supprimé qu'une fois le nouveau complet.
        val canSetAside = aside.name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES
        var settled = false
        note(dir, add = true)
        try {
            if (copy.mode == TransferMode.MOVE && canSetAside && rename(old, aside)) {
                if (rename(src, target)) {
                    deleteRecursivelyNoFollow(aside)
                    copy.listener.onBytes(sizeOf(target))
                    settled = true
                    return
                }
                // Autre volume : l'ancien reprend sa place, on passe par une copie.
                if (!rename(aside, old)) fail(Reason.FAILED, src.path)
            }
            copy(src, fresh, copy)
            if (canSetAside && rename(old, aside)) {
                if (!rename(fresh, target)) {
                    rename(aside, old)
                    fail(Reason.FAILED, src.path)
                }
                deleteRecursivelyNoFollow(aside)
            } else {
                if (!deleteRecursivelyNoFollow(old)) fail(Reason.DENIED, src.path)
                if (!rename(fresh, target)) copy(src, target, copy)
            }
            settled = true
            removeSource(src, copy)
        } finally {
            deleteRecursivelyNoFollow(fresh)
            if (!settled && aside.exists() && !old.exists()) rename(aside, old)
            // Ancien toujours de côté (remise en place refusée) : la note reste, [recover] réessaiera.
            if (!aside.exists()) note(dir, add = false)
        }
    }

    /** Fin d'un déplacement par copie : l'original n'est supprimé que si tout a été lu et écrit. */
    private fun removeSource(src: File, copy: Copy) {
        if (copy.mode == TransferMode.MOVE && !deleteRecursivelyNoFollow(src)) fail(Reason.FAILED, src.path)
    }

    /**
     * Écrit un fichier reçu (partage, téléchargement) sous un nom provisoire de [dir], puis le nomme [target].
     * Une erreur, une annulation ou un arrêt brutal ne laisse jamais de fichier tronqué sous son vrai nom.
     */
    fun writeSafely(target: File, write: (File) -> Unit) {
        val dir = target.parentFile ?: fail(Reason.FAILED, target.path)
        val fresh = File(dir, "$REPLACE_PREFIX${newId()}-n-")
        note(dir, add = true)
        try {
            write(fresh)
            if (!rename(fresh, target)) fail(Reason.DENIED, target.path)
        } finally {
            deleteRecursivelyNoFollow(fresh)
            note(dir, add = false)
        }
    }

    /** Opérations de ce lancement : [recover], qui tourne au démarrage, ne doit pas toucher à leurs fichiers. */
    private val ownIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val liveDirs = ArrayList<String>()

    private fun newId() = java.util.UUID.randomUUID().toString().take(8).also { ownIds += it }

    @Synchronized
    private fun note(dir: File, add: Boolean) {
        val file = journal ?: return
        if (add) liveDirs += dir.path else liveDirs.remove(dir.path)
        runCatching {
            val lines = (if (file.exists()) file.readLines() else emptyList()).toMutableList()
            if (add) lines += dir.path else lines.remove(dir.path)
            file.parentFile?.mkdirs()
            file.writeText(lines.joinToString("\n"))
        }
    }

    /**
     * Après un arrêt brutal pendant un remplacement : la copie temporaire (« -n- ») est supprimée ;
     * l'ancien élément mis de côté (« -a- ») reprend son nom s'il est libre, sinon (le nouveau est en
     * place) il est supprimé. À appeler au démarrage, avant tout transfert. Un volume absent (carte SD ou
     * clé retirée) reste noté, pour être réparé quand il reviendra.
     */
    @Synchronized
    fun recover() {
        val file = journal ?: return
        val dirs = runCatching { file.readLines() }.getOrDefault(emptyList()).filter { it.isNotBlank() }.distinct()
        val (present, absent) = dirs.map(::File).partition { it.isDirectory }
        present.forEach(::recoverIn)
        val kept = absent.map { it.path } + liveDirs
        if (kept.isEmpty()) file.delete() else file.writeText(kept.joinToString("\n"))
    }

    internal fun recoverIn(dir: File) {
        dir.listFiles { f -> isReplaceTemp(f.name) }?.forEach { f ->
            val rest = f.name.removePrefix(REPLACE_PREFIX)
            if (rest.take(8) in ownIds) return@forEach
            val kind = rest.drop(9).take(2) // « a- » ou « n- » après l'identifiant
            val original = rest.drop(11)
            when {
                kind == "n-" -> deleteRecursivelyNoFollow(f)
                kind == "a-" && original.isNotEmpty() && !File(dir, original).exists() -> f.renameTo(File(dir, original))
                else -> deleteRecursivelyNoFollow(f)
            }
        }
    }

    private fun copy(src: File, target: File, copy: Copy) {
        copy.unreadable = 0
        try {
            copyTree(src, target, copy)
        } catch (e: Exception) {
            // Pas de copie à moitié faite : on retire ce qui a déjà été écrit.
            deleteRecursivelyNoFollow(target)
            if (e is TransferCancelledException) throw e
            // Disque plein ou fichier trop gros pour ce support : on le dit (N-08).
            fail(DiskLimits.reasonOf(e) ?: Reason.FAILED, src.path)
        }
        if (copy.mode == TransferMode.MOVE && copy.unreadable > 0) {
            // Dossier interdit ou support débranché : supprimer l'original perdrait ce qui n'a pas été lu (A-02).
            deleteRecursivelyNoFollow(target)
            fail(Reason.DENIED, src.path)
        }
    }

    private fun copyTree(src: File, target: File, copy: Copy) {
        if (src.isDirectory) {
            if (!target.mkdir()) throw IOException("mkdir ${target.path}")
            // Liens symboliques ignorés (N-11) : ni boucle, ni contenu pris hors de la sélection.
            val children = try {
                children(src)
            } catch (_: IOException) {
                copy.unreadable++
                emptyList()
            }
            children.forEach { child -> copyTree(child, File(target, child.name), copy) }
        } else {
            if (target.exists()) throw IOException("existe déjà ${target.path}")
            val written = src.inputStream().use { input ->
                target.outputStream().use { output ->
                    copyStream(input, output, copy.listener).also {
                        // Écrit pour de bon avant que l'original soit supprimé (clé débranchée trop tôt).
                        if (copy.mode == TransferMode.MOVE) output.fd.sync()
                    }
                }
            }
            if (target.length() != written) throw IOException("copie incomplète ${target.path}")
        }
        target.setLastModified(src.lastModified())
    }

    private fun fail(reason: Reason, what: String): Nothing =
        throw FileOperationException(reason, "$reason : $what")

    companion object {
        /** Préfixe des éléments temporaires d'un remplacement (jamais montrés : Recherche, Récents…). */
        const val REPLACE_PREFIX = ".xfiles-remplace-"
        /** Limite des systèmes de fichiers : 255 octets en UTF-8 (un « é » en compte deux). */
        private const val MAX_NAME_BYTES = 255

        fun isReplaceTemp(name: String) = name.startsWith(REPLACE_PREFIX)
    }
}
