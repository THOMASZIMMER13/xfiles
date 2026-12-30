package io.github.thomaszimmer13.xfiles.data.media

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** Informations modifiables d'un MP3. « » : absente. */
data class Id3Fields(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    /** « 3 » ou « 3/12 ». */
    val track: String = "",
    val disc: String = "",
    val year: String = "",
    val genre: String = "",
    val composer: String = "",
    val comment: String = "",
)

/** Le fichier n'est pas un vrai MP3, ou ses informations sont dans un format qu'on ne sait pas réécrire sans risque. */
class Id3Exception(message: String) : IOException(message)

/**
 * Lecture et écriture des étiquettes ID3 (v2.2, v2.3, v2.4, et v1 en fin de fichier).
 * Tout ce qui n'est pas modifié (pochette, chapitres d'un livre audio, paroles, réglages de volume…) est recopié octet
 * pour octet, et le son n'est jamais touché : seul le bloc d'informations du début change.
 */
object Id3Tags {
    /** Un élément du bloc : [flags] et [body] tels quels. */
    private class Frame(val id: String, val flags: Int, val body: ByteArray)

    /** @param version 3 ou 4, celle à réécrire ; [audioStart] : début du son dans le fichier. */
    private class Tag(val version: Int, val frames: List<Frame>, val audioStart: Long, val v1: ByteArray?)

    fun read(file: File): Id3Fields = parse(file).let { fieldsOf(it) }

    /**
     * Écrit [file], avec les informations [fields], dans [output]. Seuls les champs qui changent sont remplacés.
     * @param progress octets écrits, sur le total.
     */
    fun write(file: File, fields: Id3Fields, output: File, progress: (Long, Long) -> Unit = { _, _ -> }) {
        val tag = parse(file)
        val before = fieldsOf(tag)
        val frames = tag.frames.toMutableList()

        fun set(id: String, old: String, new: String, vararg replaces: String) {
            if (new.trim() == old) return
            val at = frames.indexOfFirst { it.id == id || it.id in replaces }
            frames.removeAll { it.id == id || it.id in replaces }
            if (new.isNotBlank()) frames.add(if (at < 0) frames.size else at.coerceAtMost(frames.size), Frame(id, 0, textBody(new.trim(), tag.version)))
        }
        // Sans bloc moderne, tout ce que disait l'ancien (ID3v1) y est recopié : un lecteur ne regarde plus que lui ensuite.
        val old = if (tag.frames.isEmpty()) Id3Fields() else before
        set("TIT2", old.title, fields.title)
        set("TPE1", old.artist, fields.artist)
        set("TALB", old.album, fields.album)
        set("TPE2", old.albumArtist, fields.albumArtist)
        set("TRCK", old.track, fields.track)
        set("TPOS", old.disc, fields.disc)
        // Le jour et le mois de l'ancienne date (TDAT) n'ont plus de sens avec une autre année.
        if (tag.version == 4) set("TDRC", old.year, fields.year, "TYER") else set("TYER", old.year, fields.year, "TDRC", "TDAT", "TIME")
        set("TCON", old.genre, fields.genre)
        set("TCOM", old.composer, fields.composer)
        if (fields.comment.trim() != old.comment) {
            val previous = frames.firstOrNull { isMainComment(it) }
            val language = previous?.body?.copyOfRange(1, 4) ?: "fra".toByteArray(Charsets.ISO_8859_1)
            frames.removeAll { isMainComment(it) }
            if (fields.comment.isNotBlank()) frames += Frame("COMM", 0, commentBody(fields.comment.trim(), language, tag.version))
        }

        val block = render(tag.version, frames)
        val v1 = tag.v1?.let { updateV1(it, before, fields) }
        val audioEnd = file.length() - if (tag.v1 != null) V1_SIZE else 0
        val total = block.size + (audioEnd - tag.audioStart) + (v1?.size ?: 0)
        RandomAccessFile(file, "r").use { input ->
            input.seek(tag.audioStart)
            output.outputStream().use { out ->
                out.write(block)
                var left = audioEnd - tag.audioStart
                val buffer = ByteArray(256 * 1024)
                while (left > 0) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (n < 0) throw IOException("fin inattendue de ${file.path}")
                    out.write(buffer, 0, n)
                    left -= n
                    progress(total - left, total)
                }
                v1?.let(out::write)
                out.fd.sync()
            }
        }
        if (output.length() != total) throw IOException("écriture incomplète de ${file.path}")
        // Relu avant de remplacer l'original : ce qu'on a voulu écrire est bien ce qu'un lecteur verra.
        if (read(output) != normalized(before, fields)) throw Id3Exception("relecture différente")
    }

    /** Ce que donnera la relecture : les champs modifiés sans espaces autour, les autres tels qu'ils étaient. */
    private fun normalized(before: Id3Fields, f: Id3Fields): Id3Fields {
        fun pick(old: String, new: String) = if (new.trim() == old) old else new.trim()
        return Id3Fields(
            pick(before.title, f.title), pick(before.artist, f.artist), pick(before.album, f.album), pick(before.albumArtist, f.albumArtist),
            pick(before.track, f.track), pick(before.disc, f.disc), pick(before.year, f.year), genreName(pick(before.genre, f.genre)),
            pick(before.composer, f.composer), pick(before.comment, f.comment),
        )
    }

    // --- Lecture ---

    private fun parse(file: File): Tag = RandomAccessFile(file, "r").use { raf ->
        val v1 = readV1(raf)
        val header = ByteArray(10)
        raf.seek(0)
        val hasTag = raf.length() > 10 && raf.read(header) == 10 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()
        if (!hasTag) {
            requireAudio(raf, 0)
            return@use Tag(3, emptyList(), 0, v1)
        }
        val major = header[3].toInt()
        val flags = header[5].toInt() and 0xFF
        val size = syncsafe(header, 6)
        if (major !in 2..4) throw Id3Exception("ID3v2.$major")
        if (size > MAX_TAG || 10L + size > raf.length()) throw Id3Exception("bloc trop grand")
        // v2.2 : ce drapeau annonçait une compression jamais définie ; le bloc est illisible.
        if (major == 2 && flags and 0x40 != 0) throw Id3Exception("ID3v2.2 compressé")
        var body = ByteArray(size)
        raf.readFully(body)
        val audioStart = 10L + size + if (major == 4 && flags and 0x10 != 0) 10 else 0
        requireAudio(raf, audioStart)
        val unsync = flags and 0x80 != 0
        if (unsync && major < 4) body = removeUnsync(body)
        var start = 0
        if (major >= 3 && flags and 0x40 != 0 && body.size >= 4) {
            start = if (major == 4) syncsafe(body, 0) else 4 + int32(body, 0)
            if (start < 4 || start > body.size) throw Id3Exception("en-tête étendu")
        }
        val frames = when (major) {
            2 -> frames22(body)
            3 -> frames(body, start, 3).map { Frame(it.id, it.flags, it.body) }
            // « Tout le bloc est désynchronisé » : dit alors élément par élément, puisque le drapeau global ne sera pas réécrit.
            else -> frames(body, start, 4).map { if (unsync) Frame(it.id, it.flags or 0x02, it.body) else it }
        }
        Tag(if (major == 4) 4 else 3, frames, audioStart, v1)
    }

    private fun frames(body: ByteArray, start: Int, version: Int): List<Frame> {
        val list = ArrayList<Frame>()
        var at = start
        while (at + 10 <= body.size && body[at].toInt() != 0) {
            if (!validId(body, at, 4)) throw Id3Exception("élément illisible")
            var size = if (version == 4) syncsafe(body, at + 4) else int32(body, at + 4)
            if (version == 4) {
                // Vieux iTunes : tailles écrites comme en v2.3. On garde l'interprétation qui mène à un élément valable.
                val plain = int32(body, at + 4)
                if (plain != size && !leadsSomewhere(body, at + 10 + size) && plain >= 0 && leadsSomewhere(body, at + 10 + plain)) size = plain
            }
            if (size < 0 || at + 10L + size > body.size) throw Id3Exception("élément trop long")
            val id = String(body, at, 4, Charsets.ISO_8859_1)
            val flags = ((body[at + 8].toInt() and 0xFF) shl 8) or (body[at + 9].toInt() and 0xFF)
            list += Frame(id, flags, body.copyOfRange(at + 10, at + 10 + size))
            at += 10 + size
        }
        return list
    }

    private fun validId(b: ByteArray, at: Int, n: Int) = (at until at + n).all { b[it] in 'A'.code.toByte()..'Z'.code.toByte() || b[it] in '0'.code.toByte()..'9'.code.toByte() }

    private fun leadsSomewhere(b: ByteArray, at: Int): Boolean = at == b.size || (at in 0 until b.size && (b[at].toInt() == 0 || (at + 10 <= b.size && validId(b, at, 4))))

    /** v2.2 (iTunes d'avant 2005) : converti en v2.3. Les éléments sans équivalent connu ne sont pas gardés. */
    private fun frames22(body: ByteArray): List<Frame> {
        val list = ArrayList<Frame>()
        var at = 0
        while (at + 6 <= body.size && body[at].toInt() != 0) {
            if (!validId(body, at, 3)) throw Id3Exception("élément illisible")
            val id = String(body, at, 3, Charsets.ISO_8859_1)
            val size = ((body[at + 3].toInt() and 0xFF) shl 16) or ((body[at + 4].toInt() and 0xFF) shl 8) or (body[at + 5].toInt() and 0xFF)
            if (at + 6L + size > body.size) throw Id3Exception("élément trop long")
            val data = body.copyOfRange(at + 6, at + 6 + size)
            when {
                id == "PIC" && size > 5 -> {
                    // Image : « JPG » devient « image/jpeg », le reste est identique.
                    val mime = if (String(data, 1, 3, Charsets.ISO_8859_1).equals("PNG", ignoreCase = true)) "image/png" else "image/jpeg"
                    list += Frame("APIC", 0, byteArrayOf(data[0]) + mime.toByteArray() + 0 + data.copyOfRange(4, size))
                }
                else -> V22[id]?.let { list += Frame(it, 0, data) }
            }
            at += 6 + size
        }
        return list
    }

    /**
     * Le son commence-t-il bien par une trame MPEG ? Sinon (un MP4 renommé en .mp3…), y ajouter un bloc ID3 l'abîmerait.
     * Quelques fichiers ont un peu de remplissage avant la première trame.
     */
    private fun requireAudio(raf: RandomAccessFile, at: Long) {
        raf.seek(at)
        val head = ByteArray(minOf(raf.length() - at, 64L * 1024).coerceAtLeast(0).toInt())
        raf.readFully(head)
        val found = (0 until head.size - 3).any { i ->
            head[i] == 0xFF.toByte() && frameLength(head, i).let { n -> n > 0 && (i + n + 1 >= head.size || (head[i + n] == 0xFF.toByte() && frameLength(head, i + n) != 0)) }
        }
        if (!found) throw Id3Exception("pas de son MPEG")
    }

    /** Longueur de la trame MPEG qui commencerait en [i] ; 0 si ce n'en est pas une. */
    private fun frameLength(b: ByteArray, i: Int): Int {
        if (i + 3 >= b.size) return -1
        val b1 = b[i + 1].toInt() and 0xFF
        val b2 = b[i + 2].toInt() and 0xFF
        if (b1 and 0xE0 != 0xE0) return 0
        val version = (b1 shr 3) and 3
        val layer = (b1 shr 1) and 3
        val bitrate = (b2 shr 4) and 15
        val rate = (b2 shr 2) and 3
        if (version == 1 || layer == 0 || bitrate == 0 || bitrate == 15 || rate == 3) return 0
        val hz = intArrayOf(44100, 48000, 32000)[rate] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        val table = when {
            version == 3 && layer == 3 -> intArrayOf(32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
            version == 3 && layer == 2 -> intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
            version == 3 -> intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
            layer == 3 -> intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
            else -> intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        }
        val kbps = table[bitrate - 1]
        val padding = (b2 shr 1) and 1
        return when {
            layer == 3 -> (12 * kbps * 1000 / hz + padding) * 4
            layer == 1 && version != 3 -> 72 * kbps * 1000 / hz + padding
            else -> 144 * kbps * 1000 / hz + padding
        }
    }

    private fun fieldsOf(tag: Tag): Id3Fields {
        fun text(vararg ids: String) = ids.firstNotNullOfOrNull { id -> tag.frames.firstOrNull { it.id == id }?.let { textOf(it, tag.version) } }.orEmpty()
        val comment = tag.frames.firstOrNull { isMainComment(it) }?.let { commentOf(it, tag.version) }.orEmpty()
        val v2 = Id3Fields(
            title = text("TIT2"), artist = text("TPE1"), album = text("TALB"), albumArtist = text("TPE2"), track = text("TRCK"), disc = text("TPOS"),
            year = if (tag.version == 4) text("TDRC", "TYER") else text("TYER", "TDRC"),
            genre = genreName(text("TCON")), composer = text("TCOM"), comment = comment,
        )
        // Pas de bloc moderne : ce que dit l'ancien, en fin de fichier.
        return if (tag.frames.isEmpty() && tag.v1 != null) fieldsOfV1(tag.v1) else v2
    }

    /** Contenu lisible d'un élément ; null s'il est compressé ou chiffré. */
    private fun plain(frame: Frame, version: Int): ByteArray? {
        var b = frame.body
        val f = frame.flags
        if (version == 4) {
            if (f and 0x0C != 0) return null
            if (f and 0x40 != 0) b = b.drop(1).toByteArray()
            if (f and 0x01 != 0) b = b.drop(4).toByteArray()
            if (f and 0x02 != 0) b = removeUnsync(b)
        } else {
            if (f and 0xC0 != 0) return null
            if (f and 0x20 != 0) b = b.drop(1).toByteArray()
        }
        return b
    }

    private fun textOf(frame: Frame, version: Int): String {
        val b = plain(frame, version) ?: return ""
        if (b.isEmpty()) return ""
        // Plusieurs valeurs (v2.4) sont séparées par un caractère nul.
        return decode(b[0].toInt(), b.copyOfRange(1, b.size)).trimEnd('\u0000').replace("\u0000", " / ").trim()
    }

    /** Commentaire de l'utilisateur : sans description (iTunes en met d'autres, techniques, avec une description). */
    private fun isMainComment(frame: Frame): Boolean {
        if (frame.id != "COMM") return false
        val b = plain(frame, 3).takeIf { frame.flags == 0 } ?: return false
        if (b.size < 5) return false
        return splitComment(b)?.first?.isEmpty() == true
    }

    private fun commentOf(frame: Frame, version: Int): String = plain(frame, version)?.let(::splitComment)?.second?.trimEnd('\u0000')?.trim().orEmpty()

    private fun splitComment(b: ByteArray): Pair<String, String>? {
        val encoding = b[0].toInt()
        val wide = encoding == 1 || encoding == 2
        var i = 4
        while (true) {
            if (i + (if (wide) 1 else 0) >= b.size) return null
            if (b[i].toInt() == 0 && (!wide || b[i + 1].toInt() == 0)) break
            i += if (wide) 2 else 1
        }
        return decode(encoding, b.copyOfRange(4, i)) to decode(encoding, b.copyOfRange(i + if (wide) 2 else 1, b.size))
    }

    private fun decode(encoding: Int, b: ByteArray): String = when (encoding) {
        1 -> when {
            b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
            b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
            else -> String(b, Charsets.UTF_16LE)
        }.replace("\uFEFF", "")
        2 -> String(b, Charsets.UTF_16BE)
        3 -> String(b, Charsets.UTF_8)
        // Officiellement Latin-1 ; en pratique, souvent la page de code de Windows.
        else -> String(b, WINDOWS)
    }

    // --- Écriture ---

    /** Latin-1 si possible (compris de tous les lecteurs), sinon UTF-16 en v2.3 et UTF-8 en v2.4. */
    private fun encodingFor(text: String, version: Int): Int = when {
        text.all { it.code < 0x80 || it.code in 0xA0..0xFF } -> 0
        version == 4 -> 3
        else -> 1
    }

    private fun encode(text: String, encoding: Int): ByteArray = when (encoding) {
        0 -> text.toByteArray(Charsets.ISO_8859_1)
        3 -> text.toByteArray(Charsets.UTF_8)
        else -> byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
    }

    private fun textBody(text: String, version: Int): ByteArray = encodingFor(text, version).let { byteArrayOf(it.toByte()) + encode(text, it) }

    private fun commentBody(text: String, language: ByteArray, version: Int): ByteArray {
        val e = encodingFor(text, version)
        val empty = if (e == 1) byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0) else byteArrayOf(0)
        return byteArrayOf(e.toByte()) + language + empty + encode(text, e)
    }

    private fun render(version: Int, frames: List<Frame>): ByteArray {
        if (frames.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        frames.forEach { f ->
            out.write(f.id.toByteArray(Charsets.ISO_8859_1))
            out.write(if (version == 4) toSyncsafe(f.body.size) else toInt32(f.body.size))
            out.write(f.flags shr 8)
            out.write(f.flags and 0xFF)
            out.write(f.body)
        }
        val size = out.size() + PADDING
        if (size > MAX_TAG) throw Id3Exception("bloc trop grand")
        return byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), version.toByte(), 0, 0) + toSyncsafe(size) + out.toByteArray() + ByteArray(PADDING)
    }

    // --- ID3v1 : 128 octets en fin de fichier, longueurs fixes ---

    private fun readV1(raf: RandomAccessFile): ByteArray? {
        if (raf.length() < V1_SIZE) return null
        val b = ByteArray(V1_SIZE)
        raf.seek(raf.length() - V1_SIZE)
        raf.readFully(b)
        return b.takeIf { b[0] == 'T'.code.toByte() && b[1] == 'A'.code.toByte() && b[2] == 'G'.code.toByte() }
    }

    private fun v1Text(b: ByteArray, at: Int, n: Int) = String(b, at, n, WINDOWS).substringBefore('\u0000').trim()

    private fun fieldsOfV1(b: ByteArray): Id3Fields {
        val hasTrack = b[125].toInt() == 0 && b[126].toInt() != 0
        return Id3Fields(
            title = v1Text(b, 3, 30), artist = v1Text(b, 33, 30), album = v1Text(b, 63, 30), year = v1Text(b, 93, 4),
            comment = v1Text(b, 97, if (hasTrack) 28 else 30), track = if (hasTrack) (b[126].toInt() and 0xFF).toString() else "",
            genre = GENRES.getOrNull(b[127].toInt() and 0xFF).orEmpty(),
        )
    }

    /** Les champs modifiés changent aussi ici, pour qu'un vieux lecteur ne montre pas l'ancien titre. */
    private fun updateV1(b: ByteArray, before: Id3Fields, f: Id3Fields): ByteArray {
        val out = b.copyOf()
        fun put(old: String, new: String, at: Int, n: Int) {
            if (new.trim() == old) return
            val bytes = new.trim().toByteArray(WINDOWS).copyOf(n)
            bytes.copyInto(out, at)
        }
        put(before.title, f.title, 3, 30)
        put(before.artist, f.artist, 33, 30)
        put(before.album, f.album, 63, 30)
        put(before.year, f.year.take(4), 93, 4)
        put(before.comment, f.comment, 97, 28)
        if (f.track.trim() != before.track) {
            out[125] = 0
            out[126] = (f.track.trim().substringBefore('/').toIntOrNull()?.takeIf { it in 0..255 } ?: 0).toByte()
        }
        if (f.genre.trim() != before.genre) out[127] = GENRES.indexOfFirst { it.equals(f.genre.trim(), ignoreCase = true) }.let { if (it < 0) 255 else it }.toByte()
        return out
    }

    // --- Outils ---

    /** « (17)Rock », « (17) » ou « 17 » : « Rock ». */
    private fun genreName(raw: String): String {
        val m = Regex("""^\((\d{1,3})\)(.*)$""").find(raw)
        val rest = m?.groupValues?.get(2)?.trim().orEmpty()
        val number = m?.groupValues?.get(1) ?: raw
        return rest.ifEmpty { number.toIntOrNull()?.let(GENRES::getOrNull) ?: raw }
    }

    private fun syncsafe(b: ByteArray, i: Int) =
        ((b[i].toInt() and 0x7F) shl 21) or ((b[i + 1].toInt() and 0x7F) shl 14) or ((b[i + 2].toInt() and 0x7F) shl 7) or (b[i + 3].toInt() and 0x7F)

    private fun int32(b: ByteArray, i: Int) =
        ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)

    private fun toSyncsafe(n: Int) = byteArrayOf(((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(), ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte())

    private fun toInt32(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

    /** « FF 00 » redevient « FF ». */
    private fun removeUnsync(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) {
            out.write(b[i].toInt())
            if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1].toInt() == 0) i++
            i++
        }
        return out.toByteArray()
    }

    private const val V1_SIZE = 128

    /** De la place pour les modifications suivantes faites par d'autres apps. */
    private const val PADDING = 1024
    private const val MAX_TAG = 64 * 1024 * 1024
    private val WINDOWS = java.nio.charset.Charset.forName("windows-1252")

    private val V22 = mapOf(
        "TT1" to "TIT1", "TT2" to "TIT2", "TT3" to "TIT3", "TP1" to "TPE1", "TP2" to "TPE2", "TP3" to "TPE3", "TP4" to "TPE4",
        "TAL" to "TALB", "TRK" to "TRCK", "TPA" to "TPOS", "TYE" to "TYER", "TDA" to "TDAT", "TCO" to "TCON", "TCM" to "TCOM", "TEN" to "TENC",
        "TBP" to "TBPM", "TCR" to "TCOP", "TLA" to "TLAN", "TLE" to "TLEN", "TPB" to "TPUB", "TRC" to "TSRC", "TXT" to "TEXT", "TXX" to "TXXX",
        "TOA" to "TOPE", "TOT" to "TOAL", "TOR" to "TORY", "TSS" to "TSSE", "TCP" to "TCMP", "TS2" to "TSO2", "TSA" to "TSOA", "TSC" to "TSOC",
        "TSP" to "TSOP", "TST" to "TSOT", "COM" to "COMM", "ULT" to "USLT", "UFI" to "UFID", "WXX" to "WXXX", "CNT" to "PCNT", "POP" to "POPM",
    )

    val GENRES = (
        "Blues,Classic Rock,Country,Dance,Disco,Funk,Grunge,Hip-Hop,Jazz,Metal,New Age,Oldies,Other,Pop,R&B,Rap,Reggae,Rock,Techno,Industrial," +
            "Alternative,Ska,Death Metal,Pranks,Soundtrack,Euro-Techno,Ambient,Trip-Hop,Vocal,Jazz+Funk,Fusion,Trance,Classical,Instrumental,Acid," +
            "House,Game,Sound Clip,Gospel,Noise,Alternative Rock,Bass,Soul,Punk,Space,Meditative,Instrumental Pop,Instrumental Rock,Ethnic,Gothic," +
            "Darkwave,Techno-Industrial,Electronic,Pop-Folk,Eurodance,Dream,Southern Rock,Comedy,Cult,Gangsta,Top 40,Christian Rap,Pop/Funk,Jungle," +
            "Native US,Cabaret,New Wave,Psychadelic,Rave,Showtunes,Trailer,Lo-Fi,Tribal,Acid Punk,Acid Jazz,Polka,Retro,Musical,Rock & Roll,Hard Rock"
        ).split(',')
}
