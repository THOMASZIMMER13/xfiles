package io.github.thomaszimmer13.xfiles.domain

import java.text.Normalizer
import java.util.Locale

/**
 * Recherche par nom, sans tenir compte des majuscules ni des accents : tous les mots doivent être dans le nom.
 * « * » (n'importe quoi) et « ? » (un caractère) décrivent le nom entier : « *.pdf », « IMG_20?? *.jpg ».
 * Une recherche vide accepte tout (les filtres font le tri).
 */
class NameMatcher(query: String) {
    private val normalized = normalize(query).trim()
    val isEmpty: Boolean get() = normalized.isEmpty()

    private val pattern: Regex? = if ('*' in normalized || '?' in normalized) {
        Regex(
            normalized.split(Regex("(?<=[*?])|(?=[*?])")).joinToString("") {
                when (it) {
                    "*" -> ".*"
                    "?" -> "."
                    else -> Regex.escape(it)
                }
            },
            RegexOption.DOT_MATCHES_ALL,
        )
    } else {
        null
    }
    private val words = if (pattern == null) normalized.split(' ').filter { it.isNotBlank() } else emptyList()

    fun matches(name: String): Boolean {
        val n = normalize(name)
        return pattern?.matches(n) ?: words.all { it in n }
    }

    companion object {
        private val accents = Regex("\\p{M}+")

        fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "").lowercase(Locale.ROOT)
    }
}
