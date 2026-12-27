package io.github.thomaszimmer13.xfiles.data.document

import io.github.thomaszimmer13.xfiles.data.fs.Ephemeral
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Texte tapé dans l'éditeur et pas encore enregistré, gardé dans les données privées d'XFiles quand on quitte
 * l'écran ou l'app : Android peut arrêter l'app à tout moment en arrière-plan (audit A-17). Jamais pour une
 * copie de passage (coffre, serveur, aperçu), qui ne doit laisser aucune trace.
 */
class TextDrafts(private val dir: File, private val cacheDir: File) {

    /** [stamp] : date du fichier quand il a été ouvert, pour savoir s'il a changé depuis. */
    data class Draft(val text: String, val stamp: Long)

    private fun fileFor(path: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.json")
    }

    fun keep(path: String, draft: Draft) {
        if (Ephemeral.isEphemeral(path, cacheDir)) return
        dir.mkdirs()
        val json = JSONObject().put("path", path).put("stamp", draft.stamp).put("text", draft.text)
        TextFileCodec.writeAtomically(fileFor(path), json.toString().toByteArray(Charsets.UTF_8))
    }

    fun find(path: String): Draft? {
        val file = fileFor(path).takeIf { it.isFile } ?: return null
        return try {
            JSONObject(file.readText()).let { Draft(it.getString("text"), it.getLong("stamp")) }
        } catch (_: JSONException) {
            file.delete()
            null
        }
    }

    fun forget(path: String) {
        fileFor(path).delete()
    }
}
