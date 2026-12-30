package io.github.thomaszimmer13.xfiles.data.sync

import java.util.Locale
import kotlin.math.abs

/** Sens d'une tâche. */
enum class SyncDirection {
    /** Téléphone → serveur : le serveur garde une copie. */
    BACKUP,

    /** Serveur → téléphone. */
    FETCH,

    /** Dans les deux sens. */
    BOTH,
}

/** Un fichier d'un côté. [time] : 0 si le serveur ne la donne pas. */
data class SyncSide(val size: Long, val time: Long)

/** Ce qu'étaient les deux côtés quand ils ont été vus identiques pour la dernière fois. */
data class SyncKnown(val local: SyncSide, val remote: SyncSide)

enum class SyncStep {
    /** Identiques : seulement à noter. */
    ADOPT,

    /** Même taille, dates différentes : comparer le contenu avant de décider. */
    COMPARE,
    UPLOAD_NEW,
    UPLOAD_REPLACE,
    DOWNLOAD_NEW,
    DOWNLOAD_REPLACE,

    /** Changé des deux côtés : les deux versions sont gardées. */
    CONFLICT,
    DELETE_LOCAL,
    DELETE_REMOTE,

    /** N'existe plus nulle part. */
    FORGET,

    /** Deux noms qui ne diffèrent que par les majuscules : l'un écraserait l'autre, on n'y touche pas. */
    COLLISION,
}

/**
 * Décide quoi faire de chaque fichier, sans rien toucher. Règles :
 * - on compare à la dernière fois que les deux côtés étaient identiques : seul ce qui a changé depuis bouge ;
 * - une version qu'on n'a pas mise soi-même n'est jamais écrasée ;
 * - sans [deletes], ce qui est supprimé d'un côté reste de l'autre (et ne revient pas) ; une sauvegarde, elle, renvoie
 *   ce qui a disparu du serveur.
 */
object SyncPlan {
    /** FAT et plusieurs serveurs arrondissent les dates à une ou deux secondes. */
    private const val SLACK_MS = 2_000L

    private fun sameTime(a: Long, b: Long) = abs(a - b) <= SLACK_MS
    private fun changed(now: SyncSide, before: SyncSide) = now.size != before.size || !sameTime(now.time, before.time)

    fun decide(local: SyncSide?, remote: SyncSide?, known: SyncKnown?, direction: SyncDirection, deletes: Boolean): SyncStep? {
        if (local == null && remote == null) return if (known != null) SyncStep.FORGET else null
        if (local != null && remote != null) {
            if (known == null) return when {
                local.size != remote.size -> SyncStep.CONFLICT
                remote.time > 0 && sameTime(local.time, remote.time) -> SyncStep.ADOPT
                else -> SyncStep.COMPARE
            }
            val here = changed(local, known.local)
            val there = changed(remote, known.remote)
            return when {
                here && there -> if (local.size == remote.size) SyncStep.COMPARE else SyncStep.CONFLICT
                here -> if (direction == SyncDirection.FETCH) null else SyncStep.UPLOAD_REPLACE
                there -> if (direction == SyncDirection.BACKUP) null else SyncStep.DOWNLOAD_REPLACE
                else -> null
            }
        }
        if (local != null) {
            if (known == null) return if (direction == SyncDirection.FETCH) null else SyncStep.UPLOAD_NEW
            val here = changed(local, known.local)
            return when (direction) {
                SyncDirection.BACKUP -> SyncStep.UPLOAD_NEW
                SyncDirection.FETCH -> if (deletes && !here) SyncStep.DELETE_LOCAL else null
                SyncDirection.BOTH -> if (here) SyncStep.UPLOAD_NEW else if (deletes) SyncStep.DELETE_LOCAL else null
            }
        }
        if (known == null) return if (direction == SyncDirection.BACKUP) null else SyncStep.DOWNLOAD_NEW
        val there = changed(remote!!, known.remote)
        return when (direction) {
            SyncDirection.BACKUP -> if (deletes && !there) SyncStep.DELETE_REMOTE else null
            SyncDirection.FETCH -> if (there) SyncStep.DOWNLOAD_NEW else null
            SyncDirection.BOTH -> if (there) SyncStep.DOWNLOAD_NEW else if (deletes) SyncStep.DELETE_REMOTE else null
        }
    }

    /** Étapes pour tous les fichiers (chemins relatifs, « / » entre les dossiers), rangées par dossier. */
    fun plan(
        local: Map<String, SyncSide>,
        remote: Map<String, SyncSide>,
        known: Map<String, SyncKnown>,
        direction: SyncDirection,
        deletes: Boolean,
    ): List<Pair<String, SyncStep>> {
        fun fold(p: String) = p.lowercase(Locale.ROOT)
        val names = (local.keys + remote.keys).groupBy(::fold).filterValues { it.size > 1 }.keys
        return (local.keys + remote.keys + known.keys).toSortedSet().mapNotNull { path ->
            val step = decide(local[path], remote[path], known[path], direction, deletes) ?: return@mapNotNull null
            path to if (fold(path) in names && step != SyncStep.ADOPT) SyncStep.COLLISION else step
        }.sortedBy { (path, _) -> path.substringBeforeLast('/', "") }
    }
}
