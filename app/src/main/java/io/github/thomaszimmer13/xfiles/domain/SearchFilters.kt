package io.github.thomaszimmer13.xfiles.domain

import io.github.thomaszimmer13.xfiles.data.archive.isArchive
import io.github.thomaszimmer13.xfiles.data.media.MediaKinds
import java.util.Calendar

/** Genre d'élément cherché. */
enum class SearchKind { ALL, FOLDERS, DOCUMENTS, IMAGES, VIDEOS, AUDIO, ARCHIVES, APPS }

enum class SearchPeriod(val days: Int) { ANY(0), TODAY(1), WEEK(7), MONTH(30), YEAR(365), OLDER(365) }

/** Bornes en octets : [min] compris, [max] exclu. */
enum class SearchSize(val min: Long, val max: Long) {
    ANY(0, Long.MAX_VALUE),
    SMALL(0, MB),
    MEDIUM(MB, 100 * MB),
    LARGE(100 * MB, Long.MAX_VALUE),
    HUGE(1000 * MB, Long.MAX_VALUE),
}

private const val MB = 1_000_000L

/** Filtres de la recherche, en plus du nom ; [content] : chercher aussi dans le texte des fichiers. */
data class SearchFilters(
    val kind: SearchKind = SearchKind.ALL,
    val period: SearchPeriod = SearchPeriod.ANY,
    val size: SearchSize = SearchSize.ANY,
    val content: Boolean = false,
) {
    /** Vrai si les filtres seuls (sans nom) définissent déjà une recherche. */
    val narrows: Boolean get() = kind != SearchKind.ALL || period != SearchPeriod.ANY || size != SearchSize.ANY

    fun accepts(name: String, isDirectory: Boolean, bytes: () -> Long, modified: () -> Long, now: Long = System.currentTimeMillis()): Boolean {
        if (!kindAccepts(name, isDirectory)) return false
        // Un dossier n'a pas de taille : il ne répond à aucun filtre de taille.
        if (size != SearchSize.ANY && (isDirectory || bytes() !in size.min until size.max)) return false
        return period == SearchPeriod.ANY || periodAccepts(modified(), now)
    }

    private fun periodAccepts(time: Long, now: Long): Boolean {
        // Date inconnue : elle ne prouve rien.
        if (time <= 0) return false
        return when (period) {
            SearchPeriod.ANY -> true
            SearchPeriod.TODAY -> time >= startOfDay(now)
            SearchPeriod.OLDER -> time < now - period.days * DAY_MS
            else -> time >= now - period.days * DAY_MS
        }
    }

    private fun kindAccepts(name: String, isDirectory: Boolean): Boolean {
        if (kind == SearchKind.ALL) return true
        if (kind == SearchKind.FOLDERS || isDirectory) return kind == SearchKind.FOLDERS && isDirectory
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (kind) {
            SearchKind.DOCUMENTS -> ext in DOCUMENTS
            SearchKind.IMAGES -> ext in IMAGES
            SearchKind.VIDEOS -> MediaKinds.isVideo(name)
            SearchKind.AUDIO -> MediaKinds.isAudio(name)
            SearchKind.ARCHIVES -> isArchive(name)
            else -> ext in APPS
        }
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        val DOCUMENTS = setOf(
            "pdf", "doc", "docx", "odt", "rtf", "txt", "md", "html", "htm", "epub", "xls", "xlsx", "ods", "csv", "ppt", "pptx", "odp", "log",
        )
        val IMAGES = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "svg", "tif", "tiff", "dng")
        val APPS = setOf("apk", "apks", "xapk", "apkm")

        fun startOfDay(now: Long): Long = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
