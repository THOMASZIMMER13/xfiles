package io.github.thomaszimmer13.xfiles.data.rename

import io.github.thomaszimmer13.xfiles.domain.NameValidator
import java.io.File

/**
 * Renommages en deux temps en cours (« provisoire<TAB>original » par ligne) : un arrêt brutal au milieu
 * d'un lot laisserait des fichiers cachés sous un nom provisoire, leur vrai nom perdu (audit A-06).
 * [recover] leur rend leur nom d'origine au démarrage.
 */
class RenameJournal(private val file: File?) {

    /** Renommages de ce lancement : [recover], qui tourne au démarrage, ne doit pas les défaire. */
    private val live = HashSet<String>()

    @Synchronized
    fun begin(moves: List<Pair<File, File>>) {
        val journal = file ?: return
        moves.forEach { live += it.second.path }
        journal.parentFile?.mkdirs()
        journal.outputStream().use { out ->
            out.write((lines() + moves.map { (original, temp) -> "${temp.path}\t${original.path}" }).joinToString("\n").toByteArray())
            out.fd.sync()
        }
    }

    /** Lot terminé ou annulé : plus rien sous un nom provisoire. */
    @Synchronized
    fun end(moves: List<Pair<File, File>>) {
        val journal = file ?: return
        val done = moves.filterNot { it.second.exists() }.mapTo(HashSet()) { it.second.path }
        val rest = lines().filter { it.substringBefore('\t') !in done }
        if (rest.isEmpty()) journal.delete() else journal.writeText(rest.joinToString("\n"))
    }

    @Synchronized
    fun recover() {
        val journal = file ?: return
        val rest = lines().filter { line ->
            val temp = File(line.substringBefore('\t'))
            val original = File(line.substringAfter('\t', ""))
            val dir = original.parentFile
            when {
                temp.path in live -> true
                dir == null -> false
                // Carte ou clé retirée : on réessaiera quand elle reviendra.
                !dir.isDirectory -> true
                !temp.exists() -> false
                else -> {
                    val name = NameValidator.uniqueName(original.name, dir.list()?.toList().orEmpty(), keepExtension = !temp.isDirectory)
                    !temp.renameTo(File(dir, name))
                }
            }
        }
        if (rest.isEmpty()) journal.delete() else journal.writeText(rest.joinToString("\n"))
    }

    private fun lines(): List<String> =
        file?.takeIf { it.exists() }?.let { f -> runCatching { f.readLines() }.getOrNull() }.orEmpty().filter { '\t' in it }

    companion object {
        val NONE = RenameJournal(null)

        /** Préfixe des noms provisoires, jamais montrés dans les listes. */
        const val TEMP_PREFIX = ".xfiles-renommage-"
    }
}
