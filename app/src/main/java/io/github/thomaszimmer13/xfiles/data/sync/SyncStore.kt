package io.github.thomaszimmer13.xfiles.data.sync

import io.github.thomaszimmer13.xfiles.data.document.TextFileCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Quand une tâche se lance toute seule. */
enum class SyncEvery(val hours: Int) { MANUAL(0), SIX_HOURS(6), DAY(24), WEEK(168) }

/** Une tâche de sauvegarde ou de synchronisation : un dossier du téléphone et un dossier d'un serveur ou compte. */
data class SyncTask(
    val id: Int,
    val name: String,
    val localDir: String,
    val serverId: String,
    val remoteDir: String,
    val direction: SyncDirection = SyncDirection.BACKUP,
    /** Répercuter les suppressions. */
    val deletes: Boolean = false,
    val every: SyncEvery = SyncEvery.MANUAL,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    /** Suspendue : ne se lance plus toute seule. */
    val paused: Boolean = false,
    val last: SyncResult? = null,
)

/** Dernier passage. [failures] : échecs d'affilée ; [held] : suppressions trop nombreuses, en attente d'un accord. */
data class SyncResult(val time: Long, val ok: Boolean, val message: String, val failures: Int = 0, val held: Int = 0)

/** Tâches enregistrées, et ce que chacune sait de ses fichiers. Tout est dans un dossier privé de l'app. */
class SyncStore(private val dir: File) {
    private val file = File(dir, "taches.json")
    private val _tasks = MutableStateFlow(read())
    val tasks: StateFlow<List<SyncTask>> = _tasks.asStateFlow()

    fun get(id: Int): SyncTask? = _tasks.value.firstOrNull { it.id == id }

    fun nextId(): Int = (_tasks.value.maxOfOrNull { it.id } ?: 0) + 1

    @Synchronized
    fun save(task: SyncTask) {
        val old = get(task.id)
        // Autre dossier ou autre serveur : ce qu'on savait ne vaut plus rien (et ferait croire à des suppressions).
        if (old != null && (old.localDir != task.localDir || old.serverId != task.serverId || old.remoteDir != task.remoteDir)) forgetFiles(task.id)
        write(if (old == null) _tasks.value + task else _tasks.value.map { if (it.id == task.id) task else it })
    }

    @Synchronized
    fun setResult(id: Int, result: SyncResult) = write(_tasks.value.map { if (it.id == id) it.copy(last = result) else it })

    @Synchronized
    fun delete(id: Int) {
        write(_tasks.value.filterNot { it.id == id })
        forgetFiles(id)
    }

    private fun forgetFiles(id: Int) {
        manifestFile(id).delete()
    }

    private fun read(): List<SyncTask> {
        if (!file.isFile) return emptyList()
        return try {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { i ->
                val o = array.getJSONObject(i)
                runCatching {
                    SyncTask(
                        o.getInt("id"), o.getString("name"), o.getString("local"), o.getString("server"), o.getString("remote"),
                        SyncDirection.valueOf(o.getString("direction")), o.getBoolean("deletes"), SyncEvery.valueOf(o.getString("every")),
                        o.getBoolean("wifi"), o.getBoolean("charging"), o.optBoolean("paused"),
                        o.optJSONObject("last")?.let { SyncResult(it.getLong("time"), it.getBoolean("ok"), it.getString("message"), it.optInt("failures"), it.optInt("held")) },
                    )
                }.getOrNull()
            }
        } catch (_: org.json.JSONException) {
            // Fichier abîmé : mis de côté plutôt qu'écrasé.
            file.renameTo(File(dir, file.name + ".illisible"))
            emptyList()
        }
    }

    private fun write(list: List<SyncTask>) {
        val array = JSONArray()
        list.forEach { t ->
            array.put(
                JSONObject().put("id", t.id).put("name", t.name).put("local", t.localDir).put("server", t.serverId).put("remote", t.remoteDir)
                    .put("direction", t.direction.name).put("deletes", t.deletes).put("every", t.every.name).put("wifi", t.wifiOnly)
                    .put("charging", t.chargingOnly).put("paused", t.paused)
                    .put("last", t.last?.let { JSONObject().put("time", it.time).put("ok", it.ok).put("message", it.message).put("failures", it.failures).put("held", it.held) }),
            )
        }
        dir.mkdirs()
        TextFileCodec.writeAtomically(file, array.toString().toByteArray())
        _tasks.value = list
    }

    // --- Fichiers connus d'une tâche ---

    private fun manifestFile(id: Int) = File(dir, "$id.fichiers")

    /** Mémoire d'une tâche pendant qu'elle tourne. */
    fun manifest(id: Int) = Manifest(manifestFile(id))

    /** Fichiers vus identiques des deux côtés. */
    class Manifest(private val file: File) {
        val known = HashMap<String, SyncKnown>()

        init {
            runCatching {
                if (file.isFile) file.forEachLine { line ->
                    val p = line.split('\t')
                    if (p.size == 5) known[unescape(p[0])] = SyncKnown(SyncSide(p[1].toLong(), p[2].toLong()), SyncSide(p[3].toLong(), p[4].toLong()))
                }
            }
        }

        fun save() {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                known.forEach { (path, k) -> w.append(escape(path)).append("\t${k.local.size}\t${k.local.time}\t${k.remote.size}\t${k.remote.time}\n") }
            }
            if (!tmp.renameTo(file)) throw java.io.IOException("manifeste non enregistré")
        }

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")
        private fun unescape(s: String) = if ('\\' !in s) s else Regex("""\\(.)""").replace(s) { m -> when (m.groupValues[1]) { "n" -> "\n"; "t" -> "\t"; else -> m.groupValues[1] } }
    }
}
