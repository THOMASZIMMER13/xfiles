package io.github.thomaszimmer13.xfiles.domain

import io.github.thomaszimmer13.xfiles.data.source.FileItem
import java.text.Collator
import java.util.Locale

enum class SortKey { NAME, DATE, SIZE, TYPE }

/**
 * Options d'affichage d'un dossier.
 * @param descending pour la date : plus récents d'abord ; pour la taille : plus grands d'abord ;
 * pour le nom et le type : de Z à A.
 */
data class SortOptions(
    val key: SortKey = SortKey.NAME,
    val descending: Boolean = false,
    val showHidden: Boolean = false,
) {
    companion object {
        /** Ordre le plus naturel pour chaque critère, proposé en premier. */
        fun defaultDescending(key: SortKey): Boolean = key == SortKey.DATE || key == SortKey.SIZE
    }
}

/**
 * Tri des fichiers : les dossiers restent toujours en premier, comme sur iOS.
 * Sans état partagé (N-07) : un Collator n'est pas sûr entre plusieurs fils, chaque tri a le sien, et
 * peut donc tourner sur Dispatchers.Default pendant qu'un autre trie ailleurs (lecteur, recherche).
 */
object FileSorter {

    fun sort(items: List<FileItem>, options: SortOptions): List<FileItem> {
        // Ordre alphabétique français, insensible à la casse et aux accents secondaires. Les clés de
        // tri sont calculées une fois par nom : 50 000 fichiers se trient sans recomparer les chaînes.
        val collator: Collator = Collator.getInstance(Locale.FRANCE).apply { strength = Collator.SECONDARY }
        val keys = HashMap<String, java.text.CollationKey>(items.size * 2)
        val byName = Comparator<FileItem> { a, b ->
            keys.getOrPut(a.name) { collator.getCollationKey(naturalKey(a.name)) }
                .compareTo(keys.getOrPut(b.name) { collator.getCollationKey(naturalKey(b.name)) })
        }
        val criterion: Comparator<FileItem> = when (options.key) {
            SortKey.NAME -> byName
            SortKey.DATE -> compareBy<FileItem> { it.lastModified }.then(byName)
            // Pour un dossier, la « taille » est son nombre d'éléments.
            SortKey.SIZE -> compareBy<FileItem> { if (it.isDirectory) (it.childCount ?: 0).toLong() else it.sizeBytes }.then(byName)
            SortKey.TYPE -> compareBy<FileItem> { extension(it) }.then(byName)
        }
        val ordered = if (options.descending) criterion.reversed() else criterion
        return items.sortedWith(compareBy<FileItem> { !it.isDirectory }.then(ordered))
    }

    private val digits = Regex("[0-9]+")

    /**
     * Nom dont les nombres sont complétés par des zéros, pour un ordre naturel : « Chapitre 2 » avant
     * « Chapitre 10 » (livres audio, épisodes, photos).
     */
    fun naturalKey(name: String): String = digits.replace(name) { it.value.trimStart('0').padStart(NUMBER_WIDTH, '0') }

    private const val NUMBER_WIDTH = 20

    private fun extension(item: FileItem): String =
        if (item.isDirectory) "" else item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
}
