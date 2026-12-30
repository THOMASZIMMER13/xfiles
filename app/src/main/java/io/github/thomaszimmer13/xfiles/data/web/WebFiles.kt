package io.github.thomaszimmer13.xfiles.data.web

import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinks
import io.github.thomaszimmer13.xfiles.data.fs.isSymlink
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import java.io.File

/**
 * Ce que l'ordinateur peut voir du téléphone : le stockage partagé, sans la corbeille, les dossiers Android/data, obb
 * et media, les liens symboliques, ni (sauf réglage) les fichiers cachés. Une adresse est « volume/dossier/fichier » ;
 * rien de ce qu'elle contient ne peut mener ailleurs.
 */
class WebFiles(private val volumes: () -> List<Pair<String, String>>, private val showHidden: () -> Boolean) {
    /** [id] : premier morceau des adresses ; [name] : « Mémoire interne »… */
    data class Volume(val id: String, val name: String, val root: File)

    /** Élément désigné par une adresse. [segments] : ses noms, sans le volume. */
    data class Place(val volume: Volume, val segments: List<String>, val file: File) {
        val isRoot: Boolean get() = segments.isEmpty()
        val name: String get() = segments.lastOrNull() ?: volume.name
    }

    fun volumes(): List<Volume> = volumes.invoke().map { (name, path) -> Volume(File(path).name.ifEmpty { "volume" }, name, File(path)) }

    /** Élément existant et visible à l'adresse [segments] (déjà décodée), ou null. */
    fun resolve(segments: List<String>): Place? {
        val volume = volumes().firstOrNull { it.id == segments.firstOrNull() } ?: return null
        val names = segments.drop(1)
        var file = volume.root
        names.forEachIndexed { i, name ->
            if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\u0000' in name) return null
            file = File(file, name)
            if (!allowed(names.take(i + 1)) || file.isSymlink()) return null
        }
        if (!file.exists()) return null
        val root = volume.root.canonicalPath
        val real = file.canonicalPath
        // Confinement canonique, séparateur compris (règle 7).
        if (real != root && !real.startsWith(root + File.separator)) return null
        return Place(volume, names, file)
    }

    fun children(place: Place): List<File> = place.file.childrenNoLinks().filter { allowed(place.segments + it.name) }

    /** [names] : noms depuis la racine du volume. */
    fun allowed(names: List<String>): Boolean {
        val last = names.last()
        if (last == LocalTrash.DIR_NAME || LocalTransfer.isReplaceTemp(last)) return false
        if (last.startsWith(".") && !showHidden()) return false
        return !(names.size >= 2 && names[0].equals("Android", ignoreCase = true) && names[1].lowercase() in PRIVATE)
    }

    private companion object {
        val PRIVATE = setOf("data", "obb", "media")
    }
}
