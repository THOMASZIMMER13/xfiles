package io.github.thomaszimmer13.xfiles.data

import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.data.ocr.OcrLine
import io.github.thomaszimmer13.xfiles.data.ocr.OrientedBox
import io.github.thomaszimmer13.xfiles.data.ocr.ScanStore
import io.github.thomaszimmer13.xfiles.data.ocr.ScannedPage
import io.github.thomaszimmer13.xfiles.data.remote.EditedCopies
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteClient
import io.github.thomaszimmer13.xfiles.data.remote.RemoteEntry
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.remote.ServerStore
import io.github.thomaszimmer13.xfiles.data.remote.SshKeys
import io.github.thomaszimmer13.xfiles.data.remote.TransferProgress
import kotlinx.coroutines.runBlocking
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.Security

/** Fichiers distants modifiés dans une autre app, clés SFTP et scans interrompus. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RemoteEditsTest {

    @get:Rule val tmp = TemporaryFolder()

    @Before fun provider() {
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }

    /** Serveur en mémoire ; [failOn] : opération qui échoue. */
    private class Memory(val files: MutableMap<String, String>, var failOn: (String) -> Boolean = { false }) : RemoteClient {
        var time = 1_000_000L
        val times = HashMap<String, Long>()
        override val isAlive = true
        private fun step(name: String) { if (failOn(name)) throw RemoteException(RemoteException.Reason.PROTOCOL, name) }
        override fun list(path: String) = files.keys.filter { RemoteClient.parent(it) == path }
            .map { RemoteEntry(RemoteClient.nameOf(it), it, false, files.getValue(it).length.toLong(), times[it] ?: 1_000_000L) }
        override fun download(path: String, out: OutputStream, progress: TransferProgress?) = out.write(files.getValue(path).toByteArray())
        override fun upload(input: InputStream, size: Long, path: String, progress: TransferProgress?) {
            val text = input.readBytes().decodeToString()
            files[path] = text.take(1)
            step("upload")
            files[path] = text
            time += 60_000
            times[path] = time
        }
        override fun mkdir(path: String) = Unit
        override fun rename(from: String, to: String) {
            step("rename ${RemoteClient.nameOf(to)}")
            if (to in files) throw RemoteException(RemoteException.Reason.EXISTS, to)
            files[to] = files.remove(from)!!
            times[to] = times[from] ?: 1_000_000L
        }
        override fun delete(path: String, isDirectory: Boolean) { files.remove(path) }
        override fun close() = Unit
    }

    private val beside = { n: String -> n.replace(".txt", " (version modifiée).txt") }

    private fun opened(remote: Memory, edits: EditedCopies, server: String = "s1"): EditedCopies.Copy {
        val local = File(tmp.root, "cache/note.txt").apply { parentFile!!.mkdirs(); writeText("avant"); setLastModified(1_000_000L) }
        edits.watch(local, server, remote.list("/D").single { it.name == "note.txt" })
        assertTrue(edits.changed().isEmpty())
        // Même longueur : seule la date trahit la modification.
        local.writeText("APRES")
        return edits.changed().single()
    }

    private fun memory() = Memory(linkedMapOf("/D/note.txt" to "avant", "/D/b.txt" to "b"))

    @Test fun editIsSentBackOnceAndRemembered() {
        val journal = File(tmp.root, "journal.json")
        val remote = memory()
        opened(remote, EditedCopies(journal))
        // L'app a été fermée entre-temps : la modification n'est pas oubliée.
        val edits = EditedCopies(journal)
        assertEquals("note.txt", edits.save(remote, edits.changed().single(), beside))
        assertEquals(mapOf("/D/note.txt" to "APRES", "/D/b.txt" to "b"), remote.files)
        assertTrue(edits.changed().isEmpty())
        // Deuxième modification, sans rouvrir le fichier depuis XFiles.
        File(tmp.root, "cache/note.txt").writeText("encore")
        assertEquals("note.txt", edits.save(remote, edits.changed().single(), beside))
        assertEquals("encore", remote.files["/D/note.txt"])
    }

    /** L'original a changé sur le serveur : les deux versions sont gardées. */
    @Test fun conflictKeepsBothVersions() {
        val remote = memory()
        val edits = EditedCopies(File(tmp.root, "j"))
        val copy = opened(remote, edits)
        remote.files["/D/note.txt"] = "d'un autre"
        assertEquals("note (version modifiée).txt", edits.save(remote, copy, beside))
        assertEquals("d'un autre", remote.files["/D/note.txt"])
        assertEquals("APRES", remote.files["/D/note (version modifiée).txt"])
        assertFalse(copy.local.exists())
    }

    /** Coupure à n'importe quelle étape : l'original reste entier, la modification aussi, sans fichier en trop. */
    @Test fun failedSaveLosesNothing() {
        for (step in listOf("upload", "rename .xfiles", "rename note.txt")) {
            val remote = memory()
            val edits = EditedCopies(File(tmp.root, "j-$step"))
            val copy = opened(remote, edits)
            var failures = 1
            remote.failOn = { it.startsWith(step) && failures-- > 0 }
            assertTrue(step, runCatching { edits.save(remote, copy, beside) }.isFailure)
            assertEquals(step, mapOf("/D/note.txt" to "avant", "/D/b.txt" to "b"), remote.files.toSortedMap().toMap())
            assertEquals(step, "APRES", edits.changed().single().local.readText())
        }
    }

    /** Coffre : aucun nom déchiffré dans le journal ; à la fermeture, enregistré à côté de l'original. */
    @Test fun vaultNamesAreNeverWritten() {
        val journal = File(tmp.root, "journal.json")
        val remote = memory()
        val edits = EditedCopies(journal)
        val copy = opened(remote, edits, server = "vault-1")
        assertFalse(journal.readText(), "note" in journal.readText())
        edits.save(remote, copy, beside, beside = true)
        assertEquals("avant", remote.files["/D/note.txt"])
        assertEquals("APRES", remote.files["/D/note (version modifiée).txt"])
    }

    private fun keygen(name: String, vararg args: String): File {
        val file = File(tmp.root, name)
        val ok = runCatching { ProcessBuilder("ssh-keygen", "-q", "-f", file.path, *args).redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue("ssh-keygen absent", ok)
        return file
    }

    @Test fun sshKeysAreReadAndExplained() {
        val plain = keygen("ed", "-t", "ed25519", "-N", "")
        val locked = keygen("rsa", "-t", "rsa", "-b", "2048", "-N", "phrase", "-m", "PEM")
        val ecdsa = keygen("ec", "-t", "ecdsa", "-N", "phrase")
        fun expected(f: File) = ProcessBuilder("ssh-keygen", "-lf", f.path + ".pub").start().inputStream.bufferedReader().readText().split(" ")[1]
        assertEquals("ssh-ed25519, " + expected(plain), SshKeys.describe(SshKeys.load(plain.readText().replace("\n", "\r\n"), "")))
        assertEquals("ssh-rsa, " + expected(locked), SshKeys.describe(SshKeys.load(locked.readText(), "phrase")))
        assertTrue(expected(ecdsa) in SshKeys.describe(SshKeys.load(ecdsa.readText(), "phrase")))
        fun problem(text: String, phrase: String = "") = (runCatching { SshKeys.load(text, phrase) }.exceptionOrNull() as? SshKeys.KeyException)?.problem
        assertEquals(SshKeys.Problem.PASSPHRASE, problem(locked.readText(), "faux"))
        assertEquals(SshKeys.Problem.PASSPHRASE, problem(ecdsa.readText()))
        assertEquals(SshKeys.Problem.PUBLIC_KEY, problem(File(plain.path + ".pub").readText()))
        assertEquals(SshKeys.Problem.NOT_A_KEY, problem("liste de courses"))
        assertEquals(SshKeys.Problem.NOT_A_KEY, problem("-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----\n"))
    }

    /** La clé et sa phrase secrète sont chiffrées dans le fichier, et ne s'affichent nulle part. */
    @Test fun privateKeyIsStoredEncrypted() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        fun store() = ServerStore(app, { it.reversed() }, { it.reversed() })
        val server = RemoteServer("k", Protocol.SFTP, "NAS", "nas", username = "thomas", privateKey = "CLE-SECRETE", passphrase = "MA-PHRASE")
        store().save(server)
        val text = File(app.filesDir, "servers.json").readText()
        assertFalse(text, "CLE-SECRETE" in text || "MA-PHRASE" in text)
        assertEquals(server, store().apply { load() }.get("k"))
        assertFalse("SECRETE" in server.toString() || "PHRASE" in server.toString())
    }

    /** App fermée en plein scan : les pages terminées sont retrouvées, dans l'ordre et avec leur texte. */
    @Test fun interruptedScanIsFoundAgain() {
        var now = 1_000L
        val store = ScanStore(File(tmp.root, "scans"), clock = { now })
        val dir = store.create()
        val pages = (1..11).map { n ->
            ScannedPage(store.image(dir, n).apply { writeText("photo $n") }, 100, 200, listOf(OcrLine("Texte $n", OrientedBox(1f, 2f, 3f, 4f, .5f), .75f)), listOf("Texte $n"))
        }
        pages.forEach(store::save)
        store.image(dir, 12).writeText("photo prise, lecture pas finie")
        assertNull("scan en cours proposé", store.interrupted())
        store.release(dir)
        val (found, again) = store.interrupted()!!
        assertEquals(dir, found)
        assertEquals(pages, again)
        store.purge()
        assertTrue(dir.exists())
        now += ScanStore.KEEP_MS + 1
        store.purge()
        assertFalse("documents gardés trop longtemps", dir.exists())
    }
}
