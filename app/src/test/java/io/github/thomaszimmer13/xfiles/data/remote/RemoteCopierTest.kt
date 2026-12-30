package io.github.thomaszimmer13.xfiles.data.remote

import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Copies téléphone ↔ serveur ↔ serveur : rien d'incomplet, rien de remplacé, originaux gardés en cas de doute. */
class RemoteCopierTest {
    @get:Rule val tmp = TemporaryFolder()

    private val a = MemoryRemote()
    private val b = MemoryRemote()
    private val nas = RemoteServer("a", Protocol.SMB, "NAS", "a")
    private val web = RemoteServer("b", Protocol.WEBDAV, "Web", "b")
    private val passage by lazy { File(tmp.root, "passage") }
    private val copier by lazy {
        val sessions = RemoteSessions(CoroutineScope(Dispatchers.Default)).apply { connector = { if (it.id == "a") a.client() else b.client() } }
        RemoteCopier(sessions, LocalTransfer(), passage)
    }

    private fun photos() = a.file("/Photos/été/1.jpg", "un").file("/Photos/été/2.jpg", "deux").file("/Photos/lisez.txt", "bonjour")

    private suspend fun entry(server: RemoteServer, path: String) = copier.find(server, path)

    @Test fun copiesATreeFromOneServerToAnother() = runBlocking {
        photos()
        b.dir("/Sauvegarde")
        val done = copier.copy(nas, entry(nas, "/Photos"), web, "/Sauvegarde/Photos") { _, _ -> }
        assertTrue(done.verified)
        assertEquals(listOf("/Sauvegarde/Photos/lisez.txt", "/Sauvegarde/Photos/été/1.jpg", "/Sauvegarde/Photos/été/2.jpg"), b.files())
        assertEquals("deux", b.text("/Sauvegarde/Photos/été/2.jpg"))
        assertArrayEquals("rien ne reste au passage", emptyArray(), passage.list())
    }

    /** Une panne au milieu : rien d'incomplet sur la destination, l'original intact. */
    @Test fun aFailureLeavesNothingBehind() = runBlocking {
        photos()
        b.before = { if (it.startsWith("upload") && it.endsWith("2.jpg")) throw RemoteException(RemoteException.Reason.DENIED, "plein") }
        try {
            copier.copy(nas, entry(nas, "/Photos"), web, "/Photos") { _, _ -> }
            fail()
        } catch (e: RemoteException) {
            assertEquals(RemoteException.Reason.DENIED, e.reason)
        }
        assertEquals(emptyList<String>(), b.files())
        assertEquals(3, a.files().size)
        assertArrayEquals(emptyArray(), passage.list())
    }

    /** Coupure passagère : l'élément est repris, sans doublon. */
    @Test fun aLostConnectionIsRetriedOnce() = runBlocking {
        photos()
        var broken = false
        b.before = { if (it.startsWith("upload") && !broken) { broken = true; throw RemoteException(RemoteException.Reason.UNREACHABLE, "coupure") } }
        assertTrue(copier.copy(nas, entry(nas, "/Photos"), web, "/Photos") { _, _ -> }.verified)
        assertEquals(3, b.files().size)
        assertEquals("un", b.text("/Photos/été/1.jpg"))
    }

    @Test fun aFolderIsNeverCopiedOrMovedIntoItself() = runBlocking {
        photos()
        val folder = entry(nas, "/Photos")
        listOf<suspend () -> Unit>(
            { copier.copy(nas, folder, nas, "/Photos/copie") { _, _ -> } },
            { copier.moveWithin(nas, folder, "/Photos/été/Photos") },
            { copier.moveWithin(nas, folder, "/photos/x") },
        ).forEach { attempt ->
            try {
                attempt()
                fail()
            } catch (e: FileOperationException) {
                assertEquals(FileOperationException.Reason.INTO_ITSELF, e.reason)
            }
        }
        assertEquals(3, a.files().size)
        // « /Photos 2 » n'est pas dans « /Photos ».
        copier.copy(nas, folder, nas, "/Photos 2") { _, _ -> }
        assertEquals(6, a.files().size)
    }

    /** Taille inconnue (document Google converti à la volée) : copié, mais l'original d'un déplacement reste. */
    @Test fun anUnknownSizeIsNeverVerified() = runBlocking {
        a.file("/doc", "texte")
        val unsure = entry(nas, "/doc").copy(size = -1)
        assertFalse(copier.copy(nas, unsure, web, "/doc") { _, _ -> }.verified)
        assertFalse(copier.download(nas, unsure, tmp.newFolder("t")) { _, _ -> }.verified)
    }

    @Test fun downloadKeepsDatesAndCaseTwins() = runBlocking {
        a.file("/D/A.txt", "majuscule", time = 1_600_000_000_000).file("/D/a.txt", "minuscule")
        val dir = tmp.newFolder("t")
        File(dir, "D").mkdir()
        val done = copier.download(nas, entry(nas, "/D"), dir) { _, _ -> }
        assertTrue(done.verified)
        // Un dossier « D » existait : le nouveau prend un nom à lui.
        assertEquals("D 2", File(done.path).name)
        val texts = File(done.path).listFiles()!!.map { it.readText() }.toSet()
        assertEquals(setOf("majuscule", "minuscule"), texts)
        assertEquals(1_600_000_000_000, File(done.path).listFiles()!!.first { it.readText() == "majuscule" }.lastModified())
    }

    @Test fun aTruncatedDownloadFails() = runBlocking {
        a.file("/f.bin", "12345678")
        val dir = tmp.newFolder("t")
        try {
            copier.download(nas, entry(nas, "/f.bin").copy(size = 20), dir) { _, _ -> }
            fail()
        } catch (_: java.io.IOException) {
        }
        assertArrayEquals(emptyArray(), dir.list())
    }

    @Test fun uploadChecksWhatArrived() = runBlocking {
        val dir = tmp.newFolder("env").apply { File(this, "a.txt").writeText("abc"); File(this, "vide").mkdir() }
        val done = copier.upload(web, dir, "/env", verify = true) { _, _ -> }
        assertTrue(done.verified)
        assertEquals("abc", b.text("/env/a.txt"))
        assertTrue("/env/vide" in b.nodes)
    }
}
