package io.github.thomaszimmer13.xfiles.data.remote

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Serveurs enregistrés (fichier privé de l'app). Les mots de passe sont chiffrés par une clé du
 * Keystore Android, qui ne quitte jamais le téléphone ; ils sont exclus des sauvegardes.
 */
class ServerStore(
    context: Context,
    private val encrypt: (String) -> String = SecretBox::encrypt,
    private val decrypt: (String) -> String? = SecretBox::decrypt,
) {
    private val file = File(context.filesDir, "servers.json")
    private val mutex = Mutex()

    /**
     * Mots de passe et clés tels que lus dans le fichier, par « serveur/champ » : (chiffré, déchiffré ou vide si la clé n'a pas répondu).
     * Un mot de passe inchangé est réécrit tel quel : une panne passagère du Keystore ne l'efface pas (A-08).
     */
    private val sealed = HashMap<String, Pair<String, String>>()
    private val _servers = MutableStateFlow<List<RemoteServer>>(emptyList())
    val servers: StateFlow<List<RemoteServer>> = _servers.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock { _servers.value = read() }
    }

    /** Serveur enregistré, ou le dossier Android par Shizuku (virtuel). */
    fun get(id: String): RemoteServer? =
        if (id == io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess.SERVER_ID) shizukuServer
        else _servers.value.firstOrNull { it.id == id }

    private val shizukuServer = RemoteServer(
        io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess.SERVER_ID,
        Protocol.SHIZUKU,
        context.getString(io.github.thomaszimmer13.xfiles.R.string.shizuku_title),
        io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess.ROOT,
    )

    suspend fun save(server: RemoteServer) = edit { list ->
        val i = list.indexOfFirst { it.id == server.id }
        if (i >= 0) list.toMutableList().also { it[i] = server } else list + server
    }

    suspend fun delete(id: String) = edit { list -> list.filterNot { it.id == id } }

    private suspend fun edit(change: (List<RemoteServer>) -> List<RemoteServer>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = change(read())
            write(updated)
            _servers.value = updated
        }
    }

    private fun read(): List<RemoteServer> {
        if (!file.exists()) return emptyList()
        val array = try {
            JSONArray(file.readText())
        } catch (_: org.json.JSONException) {
            // Fichier abîmé : mis de côté plutôt qu'écrasé par la prochaine modification.
            file.renameTo(File(file.parentFile, file.name + ".illisible"))
            return emptyList()
        }
        return run {
            (0 until array.length()).mapNotNull { i ->
                val o = array.getJSONObject(i)
                runCatching {
                    RemoteServer(
                        id = o.getString("id"),
                        protocol = Protocol.valueOf(o.getString("protocol")),
                        name = o.optString("name"),
                        host = o.getString("host"),
                        port = o.optInt("port"),
                        basePath = o.optString("basePath"),
                        username = o.optString("username"),
                        password = open(o, SECRET),
                        domain = o.optString("domain"),
                        secure = o.optBoolean("secure", true),
                        hostKey = o.optString("hostKey"),
                        privateKey = open(o, KEY),
                        passphrase = open(o, PASSPHRASE),
                    )
                }.getOrNull()
            }
        }
    }

    private fun write(list: List<RemoteServer>) {
        val array = JSONArray()
        list.forEach { s ->
            array.put(
                JSONObject()
                    .put("id", s.id)
                    .put("protocol", s.protocol.name)
                    .put("name", s.name)
                    .put("host", s.host)
                    .put("port", s.port)
                    .put("basePath", s.basePath)
                    .put("username", s.username)
                    .put(SECRET, seal(s.id, SECRET, s.password))
                    .put("domain", s.domain)
                    .put("secure", s.secure)
                    .put("hostKey", s.hostKey)
                    .put(KEY, seal(s.id, KEY, s.privateKey))
                    .put(PASSPHRASE, seal(s.id, PASSPHRASE, s.passphrase)),
            )
        }
        io.github.thomaszimmer13.xfiles.data.document.TextFileCodec.writeAtomically(file, array.toString().toByteArray(Charsets.UTF_8))
    }

    /** Secret [field] de [o], déchiffré ; vide s'il n'y en a pas ou si la clé du téléphone n'a pas répondu. */
    private fun open(o: JSONObject, field: String): String {
        val secret = o.optString(field).ifEmpty { return "" }
        return decrypt(secret).orEmpty().also { sealed[o.getString("id") + "/" + field] = secret to it }
    }

    private fun seal(id: String, field: String, plain: String): String {
        sealed["$id/$field"]?.let { (secret, known) -> if (known == plain) return secret }
        return if (plain.isEmpty()) "" else encrypt(plain)
    }

    private companion object {
        const val SECRET = "secret"
        const val KEY = "privateKey"
        const val PASSPHRASE = "passphrase"
    }
}
