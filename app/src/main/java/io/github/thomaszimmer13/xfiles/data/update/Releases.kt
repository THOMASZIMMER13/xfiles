package io.github.thomaszimmer13.xfiles.data.update

import org.json.JSONObject
import java.io.IOException
import java.time.Instant

/** Version publiée sur GitHub, avec l'APK qui convient à ce téléphone. */
data class Release(
    /** « 1.1.0 ». */
    val version: String,
    val notes: List<NoteLine>,
    val publishedAt: Long,
    val url: String,
    val size: Long,
    /** Empreinte SHA-256 donnée par GitHub, en minuscules. */
    val sha256: String,
)

/** Ligne des nouveautés, sans signes de mise en forme : TalkBack lit un élément par ligne. */
data class NoteLine(val text: String, val heading: Boolean)

class UpdateException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason {
        OFFLINE,

        /** GitHub limite le nombre de questions par heure et par adresse. */
        LIMITED,
        BAD_ANSWER,

        /** Version publiée sans APK pour ce téléphone (publication en cours). */
        NO_FILE,
        NO_SPACE,

        /** Taille ou empreinte différente de celle annoncée. */
        CORRUPT,

        /** Rien à cette adresse : version retirée ou renommée. */
        NOT_FOUND,

        /** Autre application, ou autre signature que celle de l'XFiles installé. */
        NOT_OURS,

        /** Version égale ou plus ancienne que celle installée : Android la refuserait. */
        NOT_NEWER,

        /** Le fichier contient une autre application que celle demandée. */
        WRONG_PACKAGE,

        /** Android refuse : la même application est déjà là, signée par quelqu'un d'autre. */
        CONFLICT,

        /** Android refuse, pour une autre raison. */
        REFUSED,
    }
}

/** Lecture de la réponse de GitHub et comparaison des versions ; sans réseau, donc vérifiable. */
object Releases {
    private val VERSION = Regex("""v?(\d{1,6})\.(\d{1,6})\.(\d{1,6})""")
    private val SHA256 = Regex("sha256:([0-9a-fA-F]{64})")
    private const val MAX_NOTES = 200

    /** « v1.10.0 » → [1, 10, 0] ; null pour une version d'essai (« dev-… »). */
    fun parse(version: String): List<Int>? = VERSION.matchEntire(version.trim())?.groupValues?.drop(1)?.map { it.toInt() }

    /**
     * [release] est-elle plus récente que la version installée ? Une version d'essai n'a pas de numéro : elle est
     * comparée par sa date d'installation. Le numéro interne de l'APK est contrôlé ensuite, avant d'installer.
     */
    fun isNewer(release: Release, installed: String, installedAt: Long): Boolean {
        val new = parse(release.version) ?: return false
        val old = parse(installed) ?: return release.publishedAt > installedAt
        for (i in new.indices) if (new[i] != old[i]) return new[i] > old[i]
        return false
    }

    /**
     * @param abis architectures du téléphone, par ordre de préférence (Build.SUPPORTED_ABIS).
     * @param downloads début obligatoire de l'adresse de l'APK : ceux de ce dépôt, rien d'autre.
     */
    fun read(json: String, abis: List<String>, downloads: String): Release {
        try {
            val o = JSONObject(json)
            val tag = o.getString("tag_name")
            val version = parse(tag)?.joinToString(".") ?: throw UpdateException(UpdateException.Reason.BAD_ANSWER)
            val assets = o.getJSONArray("assets")
            val files = (0 until assets.length()).map(assets::getJSONObject).associateBy { it.getString("name") }
            // Un APK par architecture, plus petit ; à défaut, celui qui les contient toutes.
            val names = abis.mapNotNull { SUFFIXES[it] }.map { "xfiles-$version-$it.apk" } + "xfiles-$version.apk"
            val file = names.firstNotNullOfOrNull { files[it] } ?: throw UpdateException(UpdateException.Reason.NO_FILE)
            val url = file.getString("browser_download_url")
            val sha = SHA256.matchEntire(file.optString("digest"))?.groupValues?.get(1)?.lowercase()
            val size = file.getLong("size")
            if (!url.startsWith(downloads) || sha == null || size <= 0) throw UpdateException(UpdateException.Reason.BAD_ANSWER)
            return Release(version, notes(o.optString("body")), Instant.parse(o.getString("published_at")).toEpochMilli(), url, size, sha)
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException(UpdateException.Reason.BAD_ANSWER, e)
        }
    }

    fun notes(markdown: String): List<NoteLine> = markdown.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_NOTES).map { line ->
        val heading = line.startsWith("#")
        val text = line.trimStart('#').trim().removePrefix("- ").removePrefix("* ").replace("**", "").replace("`", "").trim()
        NoteLine(text, heading)
    }.filter { it.text.isNotEmpty() }

    private val SUFFIXES = mapOf("arm64-v8a" to "arm64", "armeabi-v7a" to "armv7", "x86_64" to "x86_64")
}
