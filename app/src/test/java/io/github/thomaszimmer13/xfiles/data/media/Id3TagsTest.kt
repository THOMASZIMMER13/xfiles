package io.github.thomaszimmer13.xfiles.data.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/** Informations des MP3 : ce qui n'est pas modifié reste identique, et le son n'est jamais touché. */
class Id3TagsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Trames MPEG 1 couche 3, 128 kbit/s, 44,1 kHz (417 octets), remplies au hasard. */
    private val sound: ByteArray = ByteArrayOutputStream().also { out ->
        val random = Random(1)
        repeat(20) {
            out.write(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0))
            out.write(ByteArray(413) { random.nextInt(0, 0xF0).toByte() })
        }
    }.toByteArray()

    private fun syncsafe(n: Int) = byteArrayOf((n shr 21 and 0x7F).toByte(), (n shr 14 and 0x7F).toByte(), (n shr 7 and 0x7F).toByte(), (n and 0x7F).toByte())
    private fun int32(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

    private fun frame(id: String, body: ByteArray, version: Int = 3, flags: Int = 0, plainSize: Boolean = version == 3) =
        id.toByteArray() + (if (plainSize) int32(body.size) else syncsafe(body.size)) + byteArrayOf((flags shr 8).toByte(), flags.toByte()) + body

    private fun text(s: String, encoding: Int = 0): ByteArray = byteArrayOf(encoding.toByte()) + when (encoding) {
        1 -> byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE)
        3 -> s.toByteArray()
        else -> s.toByteArray(Charsets.ISO_8859_1)
    }

    private fun tag(version: Int, body: ByteArray, flags: Int = 0) = "ID3".toByteArray() + byteArrayOf(version.toByte(), 0, flags.toByte()) + syncsafe(body.size) + body

    private fun file(vararg parts: ByteArray) = File.createTempFile("son", ".mp3", tmp.root).apply { outputStream().use { o -> parts.forEach(o::write) } }

    private fun edit(source: File, change: (Id3Fields) -> Id3Fields): File =
        File(tmp.root, "sortie-${System.nanoTime()}.mp3").also { Id3Tags.write(source, change(Id3Tags.read(source)), it) }

    /** Son de [f], sans les blocs d'informations. */
    private fun soundOf(f: File): ByteArray {
        val b = f.readBytes()
        val start = if (String(b, 0, 3) == "ID3") 10 + ((b[6].toInt() shl 21) or (b[7].toInt() shl 14) or (b[8].toInt() shl 7) or b[9].toInt()) else 0
        val end = if (b.size > 128 && String(b, b.size - 128, 3) == "TAG") b.size - 128 else b.size
        return b.copyOfRange(start, end)
    }

    private fun contains(f: File, part: ByteArray): Boolean = String(f.readBytes(), Charsets.ISO_8859_1).contains(String(part, Charsets.ISO_8859_1))

    private val picture = frame("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, 3, 0) + ByteArray(5000) { (it * 7).toByte() })

    @Test fun aBareFileReceivesATag() {
        val source = file(sound)
        assertEquals(Id3Fields(), Id3Tags.read(source))
        val fields = Id3Fields("Été", "Åse", "Œuvres d’hier", "Divers", "3/12", "1/2", "2026", "Rock", "日本", "Un commentaire\nsur deux lignes")
        val out = edit(source) { fields }
        assertEquals(fields, Id3Tags.read(out))
        assertArrayEquals(sound, soundOf(out))
        // Tout effacé : plus de bloc du tout, le fichier redevient identique.
        assertArrayEquals(sound, edit(out) { Id3Fields() }.readBytes())
    }

    @Test fun whatIsNotEditedStaysByteForByte() {
        val chapter = frame("CHAP", "ch1\u0000".toByteArray() + ByteArray(16) { it.toByte() } + frame("TIT2", text("Chapitre 1")))
        val gain = frame("TXXX", text("REPLAYGAIN_TRACK_GAIN\u0000-6.5 dB"))
        val itunes = frame("COMM", byteArrayOf(0) + "engiTunNORM\u0000 00001".toByteArray())
        val source = file(tag(3, frame("TIT2", text("Ancien")) + picture + chapter + gain + itunes + frame("TPE1", text("Qui", 1)) + ByteArray(50)), sound)
        assertEquals("Ancien", Id3Tags.read(source).title)
        assertEquals("", Id3Tags.read(source).comment)
        val out = edit(source) { it.copy(title = "Nouveau", comment = "à moi") }
        assertEquals(Id3Fields(title = "Nouveau", artist = "Qui", comment = "à moi"), Id3Tags.read(out))
        listOf(picture, chapter, gain, itunes, frame("TPE1", text("Qui", 1))).forEach { assertTrue(contains(out, it)) }
        assertArrayEquals(sound, soundOf(out))
    }

    @Test fun aNewYearForgetsTheOldDay() {
        val source = file(tag(3, frame("TYER", text("2001")) + frame("TDAT", text("0302"))), sound)
        val out = edit(source) { it.copy(year = "2026") }
        assertTrue(!contains(out, "TDAT".toByteArray()))
        assertTrue(contains(edit(source) { it.copy(title = "x") }, "TDAT".toByteArray()))
    }

    @Test fun version24AndItsOldItunesSizes() {
        val long = "x".repeat(300)
        for (plain in listOf(false, true)) {
            val body = frame("TALB", text(long, 3), 4, plainSize = plain) + frame("TDRC", text("2004-05-06", 3), 4) + frame("TPE1", text("A\u0000B", 3), 4)
            val source = file(tag(4, body), sound)
            val read = Id3Tags.read(source)
            assertEquals(long, read.album)
            assertEquals("2004-05-06", read.year)
            assertEquals("A / B", read.artist)
            val out = edit(source) { it.copy(title = "日本") }
            assertEquals(read.copy(title = "日本"), Id3Tags.read(out))
            // L'année complète et les deux artistes, non modifiés, gardent leur forme d'origine.
            assertTrue(contains(out, "A\u0000B".toByteArray()))
        }
    }

    /** Bloc « désynchronisé » (FF suivi d'un zéro ajouté) : l'image ressort intacte. */
    @Test fun unsynchronisedBlocks() {
        val image = byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 1, 0xFF.toByte(), 0, 2)
        val body = frame("APIC", image) + frame("TIT2", text("Titre", 1))
        val coded = ByteArrayOutputStream().also { o -> body.forEach { o.write(it.toInt()); if (it == 0xFF.toByte()) o.write(0) } }.toByteArray()
        val out = edit(file(tag(3, coded, flags = 0x80), sound)) { assertEquals("Titre", it.title); it.copy(album = "Album") }
        assertTrue(contains(out, frame("APIC", image)))
        assertEquals("Titre", Id3Tags.read(out).title)
    }

    @Test fun version22BecomesVersion23() {
        fun f22(id: String, b: ByteArray) = id.toByteArray() + byteArrayOf((b.size shr 16).toByte(), (b.size shr 8).toByte(), b.size.toByte()) + b
        val image = ByteArray(300) { it.toByte() }
        val source = file(tag(2, f22("TT2", text("Vieux")) + f22("TP1", text("Qui")) + f22("PIC", byteArrayOf(0) + "JPG".toByteArray() + byteArrayOf(3, 0) + image) + ByteArray(20)), sound)
        assertEquals("Vieux", Id3Tags.read(source).title)
        val out = edit(source) { it.copy(year = "1999") }
        assertEquals(Id3Fields(title = "Vieux", artist = "Qui", year = "1999"), Id3Tags.read(out))
        assertTrue(contains(out, frame("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, 3, 0) + image)))
    }

    @Test fun theOldTagAtTheEndFollows() {
        val v1 = ByteArray(128).also { b ->
            "TAG".toByteArray().copyInto(b, 0); "Titre un".toByteArray().copyInto(b, 3); "Groupe".toByteArray().copyInto(b, 33)
            "1987".toByteArray().copyInto(b, 93); b[126] = 7; b[127] = 17
        }
        val source = file(sound, v1)
        val read = Id3Tags.read(source)
        assertEquals(Id3Fields(title = "Titre un", artist = "Groupe", year = "1987", track = "7", genre = "Rock"), read)
        val out = edit(source) { it.copy(title = "Un titre bien plus long que trente caractères", track = "8/9") }
        assertEquals(read.copy(title = "Un titre bien plus long que trente caractères", track = "8/9"), Id3Tags.read(out))
        val end = out.readBytes().takeLast(128).toByteArray()
        assertEquals("Un titre bien plus long que tr", String(end, 3, 30, Charsets.ISO_8859_1))
        assertEquals("Groupe", String(end, 33, 6))
        assertEquals(8, end[126].toInt())
        assertArrayEquals(sound, soundOf(out))
    }

    @Test fun genres() {
        fun genre(raw: String) = Id3Tags.read(file(tag(3, frame("TCON", text(raw))), sound)).genre
        assertEquals("Rock", genre("(17)"))
        assertEquals("Rock", genre("17"))
        assertEquals("Rock doux", genre("(17)Rock doux"))
        assertEquals("Livre audio", genre("Livre audio"))
        assertEquals("(999)", genre("(999)"))
    }

    /** Un MP4 renommé, un bloc abîmé ou inconnu : refus net, aucun fichier écrit à l'aveugle. */
    @Test fun strangeFilesAreRefused() {
        val bad = listOf(
            file("\u0000\u0000\u0000\u0020ftypM4A ".toByteArray() + ByteArray(5000)),
            file(ByteArray(0)),
            file("texte".toByteArray()),
            file(tag(3, "TIT2".toByteArray() + int32(999_999) + ByteArray(20)), sound),
            file("ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncsafe(9_000_000), sound),
            file(tag(5, ByteArray(20)), sound),
            file(tag(3, "ti!2".toByteArray() + ByteArray(30)), sound),
        )
        bad.forEachIndexed { i, f ->
            try {
                Id3Tags.read(f)
                fail("cas $i accepté")
            } catch (_: Id3Exception) {
            }
        }
    }

    /** Du hasard dans le bloc : une réponse ou un refus, jamais un plantage ni une boucle. */
    @Test fun randomDamageNeverCrashes() {
        val good = tag(3, frame("TIT2", text("Titre", 1)) + picture + frame("COMM", byteArrayOf(1) + "fra".toByteArray() + ByteArray(6))) + sound
        val random = Random(42)
        repeat(3000) {
            val b = good.copyOf()
            repeat(random.nextInt(1, 6)) { b[random.nextInt(0, 400)] = random.nextInt().toByte() }
            val f = File(tmp.root, "hasard.mp3").apply { writeBytes(b) }
            try {
                val fields = Id3Tags.read(f)
                Id3Tags.write(f, fields.copy(album = "Test"), File(tmp.root, "hasard-sortie.mp3"))
            } catch (_: java.io.IOException) {
            }
        }
    }

    @Test fun aStoppedWriteThrows() {
        val source = file(sound)
        Thread.currentThread().interrupt()
        try {
            Id3Tags.write(source, Id3Fields("x"), File(tmp.root, "arret.mp3"))
            fail()
        } catch (_: java.io.InterruptedIOException) {
        } finally {
            Thread.interrupted()
        }
    }
}
