package io.github.thomaszimmer13.xfiles.data.ocr

import io.github.thomaszimmer13.xfiles.data.document.TextFileCodec
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Pages d'un scan pas encore enregistré, dans le dossier privé de l'app : si Android la ferme en plein scan, elles
 * sont proposées à la réouverture du scanner. Un dossier par scan ; pour chaque page, la photo et le texte reconnu
 * (« page-1.jpg », « page-1.json »). Ce sont des documents personnels : ils sont effacés dès l'enregistrement ou
 * l'abandon, et au plus tard après [KEEP_MS].
 */
class ScanStore(private val root: File, private val clock: () -> Long = System::currentTimeMillis) {

    /** Nouveau dossier de scan, réservé à ce lancement de l'app. */
    fun create(): File {
        var id = clock()
        while (true) {
            val dir = File(root, id.toString())
            if (live.add(dir.path) && !dir.exists()) return dir
            id++
        }
    }

    fun image(dir: File, number: Int): File = File(dir.apply { mkdirs() }, "page-$number.jpg")

    /** Texte de la page, écrit après sa photo : une page sans texte lisible n'a pas été terminée. */
    fun save(page: ScannedPage) {
        val lines = JSONArray()
        page.lines.forEach { l ->
            val b = l.box
            lines.put(
                JSONObject().put("text", l.text).put("confidence", l.confidence.toDouble())
                    .put("box", JSONArray(listOf(b.cx, b.cy, b.width, b.height, b.angle).map { it.toDouble() })),
            )
        }
        val o = JSONObject().put("width", page.width).put("height", page.height).put("lines", lines).put("paragraphs", JSONArray(page.paragraphs))
        TextFileCodec.writeAtomically(json(page.image), o.toString().toByteArray(Charsets.UTF_8))
    }

    fun remove(page: ScannedPage) {
        json(page.image).delete()
        page.image.delete()
    }

    /** Scan interrompu le plus récent qui contient des pages, ou null ; les autres restent pour la fois suivante. */
    fun interrupted(): Pair<File, List<ScannedPage>>? = folders()
        .filter { it.path !in live }
        .sortedByDescending { it.name.toLongOrNull() ?: 0L }
        .firstNotNullOfOrNull { dir -> pages(dir).takeIf { it.isNotEmpty() }?.let { dir to it } }

    /** Reprend le scan de [dir] : il n'est plus « interrompu ». */
    fun adopt(dir: File) {
        live += dir.path
    }

    fun delete(dir: File) {
        deleteRecursivelyNoFollow(dir)
        live -= dir.path
    }

    /** Écran quitté sans décision (app fermée) : le scan sera proposé plus tard. */
    fun release(dir: File) {
        live -= dir.path
    }

    /** Au démarrage : scans trop anciens, ou sans aucune page terminée. */
    fun purge() = folders().filter { it.path !in live }.forEach { dir ->
        val started = dir.name.toLongOrNull() ?: 0L
        if (clock() - started > KEEP_MS || pages(dir).isEmpty()) deleteRecursivelyNoFollow(dir)
    }

    private fun folders(): List<File> = root.listFiles().orEmpty().filter { it.isDirectory }

    private fun pages(dir: File): List<ScannedPage> = dir.listFiles().orEmpty()
        .filter { it.extension == "jpg" && it.length() > 0 }
        .sortedBy { it.nameWithoutExtension.substringAfter('-').toIntOrNull() ?: Int.MAX_VALUE }
        .mapNotNull { image -> runCatching { read(image) }.getOrNull() }

    private fun read(image: File): ScannedPage {
        val o = JSONObject(json(image).readText())
        val lines = o.getJSONArray("lines")
        val paragraphs = o.getJSONArray("paragraphs")
        return ScannedPage(
            image, o.getInt("width"), o.getInt("height"),
            (0 until lines.length()).map { i ->
                val l = lines.getJSONObject(i)
                val b = l.getJSONArray("box")
                fun v(k: Int) = b.getDouble(k).toFloat()
                OcrLine(l.getString("text"), OrientedBox(v(0), v(1), v(2), v(3), v(4)), l.getDouble("confidence").toFloat())
            },
            (0 until paragraphs.length()).map(paragraphs::getString),
        )
    }

    private fun json(image: File) = File(image.parentFile, image.nameWithoutExtension + ".json")

    companion object {
        const val KEEP_MS = 7L * 24 * 60 * 60 * 1000

        /** Scans de ce lancement : en cours, donc ni proposés ni effacés. */
        private val live: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}
