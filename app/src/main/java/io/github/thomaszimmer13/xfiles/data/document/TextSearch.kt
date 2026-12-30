package io.github.thomaszimmer13.xfiles.data.document

import io.github.thomaszimmer13.xfiles.domain.NameMatcher
import java.io.File

/**
 * Recherche dans le texte d'un fichier (textes, code, PDF, Word, OpenDocument, epub, pages web), sans tenir compte des
 * majuscules ni des accents. Tous les mots doivent y être ; l'extrait montre l'expression entière si elle s'y trouve.
 */
class TextSearch(query: String, private val pdf: ((File) -> Document)? = null) {
    private val phrase = NameMatcher.normalize(query).trim().replace(SPACES, " ")
    private val words = phrase.split(' ').filter { it.isNotEmpty() }

    /** Trop court, presque tout le texte du téléphone répondrait. */
    val isUseful: Boolean get() = phrase.length >= MIN_LENGTH

    /** Extrait autour de ce qui a été trouvé dans [file], ou null. Un fichier illisible ou protégé ne contient rien. */
    fun find(file: File): String? {
        if (!isUseful || !DocumentReader.supports(file.name) || file.length() !in 1..MAX_BYTES) return null
        return try {
            snippet(textOf(file))
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun textOf(file: File): String {
        val html = file.name.substringAfterLast('.').lowercase().startsWith("htm")
        if (DocumentReader.editable(file.name) && !html) return DocumentReader.decode(file).first
        val doc = DocumentReader.read(file, pdf)
        return doc.blocks.joinToString("\n") { it.text }
    }

    internal fun snippet(text: String): String? {
        val index = Folded(text)
        val first = index.text.indexOf(phrase).takeIf { it >= 0 }
            ?: if (words.size > 1 && words.all { it in index.text }) index.text.indexOf(words.first()) else return null
        val length = if (index.text.startsWith(phrase, first)) phrase.length else words.first().length
        val start = index.origin(first)
        val end = index.origin(first + length)
        // Des mots entiers autour, pour que l'extrait se lise bien.
        val from = if (start <= BEFORE) 0 else text.indexOfAny(charArrayOf(' ', '\n'), start - BEFORE).let { if (it in 0 until start) it + 1 else start }
        val to = if (end + AFTER >= text.length) text.length else text.lastIndexOfAny(charArrayOf(' ', '\n'), end + AFTER).let { if (it > end) it else end }
        return ((if (from > 0) "…" else "") + text.substring(from, to) + (if (to < text.length) "…" else "")).replace(SPACES, " ").trim()
    }

    /** Texte sans accents ni majuscules, espaces réduits, qui sait d'où vient chaque caractère. */
    private class Folded(source: String) {
        private val origins = IntArray(source.length + 1)
        private val length = source.length
        val text: String

        init {
            val out = StringBuilder(source.length)
            fun put(c: Char, from: Int) {
                // Jamais plus de caractères que l'original : la table garde sa taille.
                if (out.length < origins.size) origins[out.length] = from
                out.append(c)
            }
            source.forEachIndexed { i, c ->
                when {
                    c.isWhitespace() || c == '\u00A0' -> if (out.isNotEmpty() && out.last() != ' ') put(' ', i)
                    c.code < 128 -> put(c.lowercaseChar(), i)
                    else -> NameMatcher.normalize(c.toString()).firstOrNull()?.let { put(it, i) }
                }
            }
            text = out.toString()
        }

        fun origin(index: Int): Int = if (index >= text.length) length else origins[index]
    }

    companion object {
        const val MIN_LENGTH = 3

        /** Au-delà, un seul fichier retiendrait la recherche trop longtemps. */
        private const val MAX_BYTES = 30_000_000L
        private const val BEFORE = 40
        private const val AFTER = 60
        private val SPACES = Regex("[\\s\\u00A0]+")
    }
}
