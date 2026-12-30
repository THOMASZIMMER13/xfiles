package io.github.thomaszimmer13.xfiles.data.sync

import io.github.thomaszimmer13.xfiles.data.remote.MemoryRemote
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.remote.RemoteSessions
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** Sauvegarde et synchronisation : rien n'est jamais perdu, et une panne se rattrape au passage suivant. */
class SyncEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private var remote = MemoryRemote().dir("/nas")
    private val server = RemoteServer("a", Protocol.SMB, "NAS", "a")
    private val local by lazy { tmp.newFolder("Documents") }
    private val state by lazy { File(tmp.root, "etat") }
    private var store: SyncStore? = null
    private var localClock = 1_600_000_000_000L
    private val sessions = RemoteSessions(CoroutineScope(Dispatchers.Default)).apply { connector = { remote.client() } }
    private val engine by lazy {
        SyncEngine(sessions, LocalTransfer(), LocalTrash({ listOf(tmp.root.path) }), File(tmp.root, "passage"), { n -> n.substringBeforeLast('.') + " (autre version)." + n.substringAfterLast('.') })
    }

    private fun write(path: String, text: String) = File(local, path).run {
        parentFile!!.mkdirs()
        writeText(text)
        localClock += 60_000
        setLastModified(localClock)
    }

    private fun read(path: String) = File(local, path).takeIf { it.isFile }?.readText()
    private fun locals() = local.walkTopDown().filter { it.isFile }.map { it.relativeTo(local).path }.sorted().toList()
    private fun task(direction: SyncDirection, deletes: Boolean = false) = SyncTask(1, "Test", local.path, "a", "/nas", direction, deletes)
    private fun pass(direction: SyncDirection, deletes: Boolean = false, allow: Boolean = false) =
        runBlocking { engine.run(task(direction, deletes), server, SyncStore(state).manifest(1), allow) { _, _ -> } }

    @Test fun backsUpThenOnlySendsWhatChanged() {
        write("notes.txt", "un")
        write("Photos/ete/a.jpg", "photo")
        write(".cache/x", "caché")
        assertEquals(2, pass(SyncDirection.BACKUP).uploaded)
        assertEquals(listOf("/nas/Photos/ete/a.jpg", "/nas/notes.txt"), remote.files())
        remote.calls.clear()
        assertTrue(pass(SyncDirection.BACKUP).changedNothing)
        assertTrue("rien n'est renvoyé", remote.calls.all { it.startsWith("list") })
        write("notes.txt", "deux")
        assertEquals(1, pass(SyncDirection.BACKUP).uploaded)
        assertEquals("deux", remote.text("/nas/notes.txt"))
        // Supprimé sur le téléphone : la sauvegarde le garde, et ne le ramène pas.
        File(local, "notes.txt").delete()
        assertTrue(pass(SyncDirection.BACKUP).changedNothing)
        assertEquals("deux", remote.text("/nas/notes.txt"))
        assertNull(read("notes.txt"))
    }

    @Test fun createsTheRemoteFolder() {
        remote = MemoryRemote()
        write("a.txt", "a")
        val t = task(SyncDirection.BACKUP).copy(remoteDir = "/Sauvegardes/Téléphone")
        runBlocking { engine.run(t, server, SyncStore(state).manifest(1), false) { _, _ -> } }
        assertEquals(listOf("/Sauvegardes/Téléphone/a.txt"), remote.files())
    }

    @Test fun fetchesWithDates() {
        remote.file("/nas/liste.txt", "pain", 1_650_000_000_000)
        assertEquals(1, pass(SyncDirection.FETCH).downloaded)
        assertEquals("pain", read("liste.txt"))
        assertEquals(1_650_000_000_000, File(local, "liste.txt").lastModified())
        write("à moi.txt", "local")
        assertTrue(pass(SyncDirection.FETCH).changedNothing)
        assertEquals(1, remote.files().size)
    }

    /** Deux versions différentes : aucune n'écrase l'autre, et les deux finissent des deux côtés. */
    @Test fun aConflictKeepsBothVersions() {
        write("a.txt", "base")
        pass(SyncDirection.BOTH)
        write("a.txt", "ici !")
        remote.clock += 60_000
        remote.file("/nas/a.txt", "là-bas")
        assertEquals(1, pass(SyncDirection.BOTH).conflicts)
        assertEquals("ici !", read("a.txt"))
        assertEquals("là-bas", read("a (autre version).txt"))
        assertEquals("ici !", remote.text("/nas/a.txt"))
        assertEquals("là-bas", remote.text("/nas/a (autre version).txt"))
        assertTrue(pass(SyncDirection.BOTH).changedNothing)
    }

    @Test fun aFetchConflictKeepsMyVersion() {
        remote.file("/nas/a.txt", "un")
        pass(SyncDirection.FETCH)
        write("a.txt", "le mien")
        remote.clock += 60_000
        remote.file("/nas/a.txt", "deux!")
        assertEquals(1, pass(SyncDirection.FETCH).conflicts)
        assertEquals("deux!", read("a.txt"))
        assertEquals("le mien", read("a (autre version).txt"))
    }

    /** Déjà copié à la main des deux côtés, avec d'autres dates : comparé, rien n'est transféré ni dupliqué. */
    @Test fun recognisesFilesAlreadyThere() {
        write("a.txt", "pareil")
        write("b.txt", "abc")
        remote.file("/nas/a.txt", "pareil").file("/nas/b.txt", "xyz")
        val report = pass(SyncDirection.BOTH)
        assertEquals(0, report.failed)
        assertEquals(1, report.conflicts)
        assertEquals(listOf("a.txt", "b (autre version).txt", "b.txt"), locals())
    }

    @Test fun deletionsFollowOnlyWhenAsked() {
        write("a.txt", "a"); write("b.txt", "b"); write("c.txt", "c")
        pass(SyncDirection.BOTH)
        File(local, "a.txt").delete()
        remote.nodes.remove("/nas/b.txt")
        assertTrue(pass(SyncDirection.BOTH).changedNothing)
        assertEquals(2, pass(SyncDirection.BOTH, deletes = true).deleted)
        assertEquals(listOf("/nas/c.txt"), remote.files())
        assertEquals(listOf("c.txt"), locals())
        // Supprimé là-bas : récupérable ici.
        assertEquals("b", LocalTrash({ listOf(tmp.root.path) }).list().single().let { e -> tmp.root.walkTopDown().first { it.isFile && it.readText() == "b" }.readText().also { assertTrue(e.originalPath.endsWith("b.txt")) } })
    }

    /** Un dossier vidé d'un coup (stockage absent, dossier déplacé) n'efface pas l'autre côté sans accord. */
    @Test fun aMassDeletionWaitsForAnAgreement() {
        repeat(30) { write("f$it.txt", "$it") }
        pass(SyncDirection.BACKUP, deletes = true)
        repeat(20) { File(local, "f$it.txt").delete() }
        write("neuf.txt", "neuf")
        val report = pass(SyncDirection.BACKUP, deletes = true)
        assertEquals(20, report.held)
        assertEquals("le reste est fait", 1, report.uploaded)
        assertEquals(31, remote.files().size)
        assertEquals(20, pass(SyncDirection.BACKUP, deletes = true, allow = true).deleted)
        assertEquals(11, remote.files().size)
        local.listFiles()!!.forEach { it.delete() }
        assertEquals(11, pass(SyncDirection.BACKUP, deletes = true).held)
    }

    @Test fun refusesAMissingSide() {
        write("a.txt", "a")
        pass(SyncDirection.BOTH)
        remote.nodes.remove("/nas/a.txt"); remote.nodes.remove("/nas")
        try { pass(SyncDirection.BOTH, deletes = true); fail() } catch (e: SyncRefused) { assertEquals(SyncRefused.Reason.REMOTE_MISSING, e.reason) }
        remote.dir("/nas")
        local.deleteRecursively()
        try { pass(SyncDirection.BOTH, deletes = true); fail() } catch (e: SyncRefused) { assertEquals(SyncRefused.Reason.LOCAL_MISSING, e.reason) }
        assertFalse(local.exists())
    }

    /** Un sous-dossier que le serveur refuse de lire n'est pas un sous-dossier vide. */
    @Test fun anUnreadableFolderIsNotEmpty() {
        write("a.txt", "a"); write("d/b.txt", "b"); write("d/c.txt", "c")
        pass(SyncDirection.BOTH, deletes = true)
        remote.before = { if (it == "list /nas/d") throw RemoteException(RemoteException.Reason.DENIED, "d") }
        val report = pass(SyncDirection.BOTH, deletes = true)
        assertEquals(0, report.deleted)
        assertEquals(1, report.failed)
        assertEquals("d", report.example)
        assertEquals(3, locals().size)
    }

    @Test fun leavesWhatWouldCollide() {
        write("a.txt", "a"); write("Photo", "fichier")
        remote.file("/nas/A.txt", "A").file("/nas/Photo/x.jpg", "x")
        val report = pass(SyncDirection.BACKUP)
        assertEquals(2, report.collisions)
        assertEquals("A", remote.text("/nas/A.txt"))
        assertEquals(listOf("/nas/A.txt", "/nas/Photo/x.jpg"), remote.files())
    }

    /** Un échec ne touche que son fichier ; réseau coupé, tout s'arrête et reprend sans rien renvoyer. */
    @Test fun resumesWhereItStopped() {
        write("a/1.txt", "1"); write("b/2.txt", "2"); write("c/3.txt", "3")
        remote.before = { if (it.startsWith("upload /nas/b/")) throw RemoteException(RemoteException.Reason.DENIED, "non") }
        pass(SyncDirection.BACKUP).let { assertEquals(2, it.uploaded); assertEquals(1, it.failed); assertEquals("b/2.txt", it.example) }
        write("a/1.txt", "11")
        remote.before = { if (it.startsWith("upload /nas/b")) throw RemoteException(RemoteException.Reason.UNREACHABLE, "coupé") }
        try { pass(SyncDirection.BACKUP); fail() } catch (e: RemoteException) { assertEquals(RemoteException.Reason.UNREACHABLE, e.reason) }
        remote.before = {}
        remote.calls.clear()
        assertEquals(1, pass(SyncDirection.BACKUP).uploaded)
        assertEquals("2", remote.text("/nas/b/2.txt"))
        assertEquals(1, remote.calls.count { it.startsWith("upload") })
    }

    /** Arrêt par Android au milieu d'un gros dossier : ce qui est parti est noté, rien n'est relu ni renvoyé ensuite. */
    @Test fun aStoppedBackupGoesOnWhereItWas() {
        repeat(130) { write("f%03d.txt".format(it), "texte $it") }
        val stopped = java.util.concurrent.CountDownLatch(1)
        remote.before = { if (it.startsWith("upload") && remote.calls.count { c -> c.startsWith("upload") } == 121) { stopped.countDown(); Thread.sleep(60_000) } }
        runBlocking {
            val job = launch(Dispatchers.IO) { engine.run(task(SyncDirection.BACKUP), server, SyncStore(state).manifest(1), false) { _, _ -> } }
            stopped.await()
            job.cancel()
            job.join()
        }
        remote.before = {}
        remote.calls.clear()
        assertEquals(10, pass(SyncDirection.BACKUP).uploaded)
        assertEquals(0, remote.calls.count { it.startsWith("download") })
        assertEquals(130, remote.files().size)
    }

    /** OneDrive change la taille des documents reçus ; Google Drive accepte deux fois le même nom. */
    @Test fun cloudOddities() {
        remote.cloud = true
        write("a.docx", "document")
        assertEquals(0, pass(SyncDirection.BACKUP).failed)
        assertTrue(pass(SyncDirection.BACKUP).changedNothing)
        write("a.docx", "document 2")
        assertEquals(1, pass(SyncDirection.BACKUP).uploaded)
        assertEquals("document 2", remote.text("/nas/a.docx"))
        remote.twins += "/nas/a.docx"
        write("a.docx", "document 3")
        pass(SyncDirection.BACKUP).let { assertEquals(1, it.collisions); assertEquals("a.docx", it.example) }
        assertEquals("document 2", remote.text("/nas/a.docx"))
    }

    /**
     * Des milliers de situations au hasard : modifications et suppressions des deux côtés, pannes, arrêts brutaux.
     * Toujours : ce que l'utilisateur a écrit et n'a ni remplacé ni supprimé existe encore quelque part ; aucun fichier
     * tronqué n'arrive sur le téléphone ; et une fois les pannes finies, tout se stabilise.
     */
    @Test fun neverLosesAnything() {
        val names = listOf("a.txt", "b.txt", "d/a.txt", "d/c.txt", "d/e/f.txt")
        for (seed in 1..400) {
            val r = Random(seed)
            local.deleteRecursively(); local.mkdirs(); state.deleteRecursively()
            File(tmp.root, "passage").deleteRecursively()
            remote.nodes.clear()
            remote.calls.clear()
            remote.dir("/nas")
            val direction = SyncDirection.entries[r.nextInt(3)]
            val deletes = r.nextBoolean()
            val alive = HashMap<String, String>()
            val everything = HashSet<String>()
            var n = 0
            fun contents() = local.walkTopDown().filter { it.isFile }.map { it.readText() }.toSet() + remote.files().map { remote.text(it)!! }
            val story = ArrayList<String>()
            repeat(12) {
                repeat(r.nextInt(4)) {
                    val name = names[r.nextInt(names.size)]
                    val here = r.nextBoolean()
                    val old = if (here) read(name) else remote.text("/nas/$name")
                    old?.let(alive::remove)
                    if (r.nextInt(4) == 0) {
                        if (here) File(local, name).delete() else remote.nodes.remove("/nas/$name")
                        story += "suppr ${if (here) "ici" else "là"} $name ($old)"
                    } else {
                        // Souvent la même taille, pour que seule la date (ou le contenu) les distingue.
                        val text = "v" + (1000 + n++) + if (r.nextInt(3) == 0) "x" else ""
                        everything += text
                        alive[text] = name
                        if (here) write(name, text) else { remote.clock += 60_000; remote.file("/nas/$name", text) }
                        story += "écrit ${if (here) "ici" else "là"} $name $text"
                    }
                }
                var countdown = if (r.nextInt(3) == 0) r.nextInt(14) else -1
                val brutal = r.nextBoolean()
                val reason = if (r.nextBoolean()) RemoteException.Reason.DENIED else RemoteException.Reason.UNREACHABLE
                var snapshot: Map<String, ByteArray>? = null
                val before = state.listFiles().orEmpty().associate { it.name to it.readBytes() }
                remote.before = { action ->
                    if (countdown >= 0 && countdown-- == 0 || snapshot != null && brutal) {
                        story += "panne $reason sur $action"
                        if (snapshot == null) snapshot = before
                        throw RemoteException(if (brutal) RemoteException.Reason.UNREACHABLE else reason, action)
                    }
                }
                try {
                    story += "passage " + pass(direction, deletes, allow = true)
                } catch (e: java.io.IOException) {
                    story += "arrêt $e"
                }
                if (brutal && snapshot != null) {
                    // Arrêt brutal : seul ce qui était écrit au moment de la panne reste.
                    state.deleteRecursively(); state.mkdirs()
                    snapshot!!.forEach { (name, bytes) -> File(state, name).writeBytes(bytes) }
                }
                remote.before = {}
                val now = contents()
                alive.forEach { (text, name) -> assertTrue("graine $seed $direction $deletes : $text ($name) perdu\n${story.joinToString("\n")}", text in now) }
                local.walkTopDown().filter { it.isFile }.forEach { assertTrue("graine $seed : ${it.name} tronqué (${it.readText()})\n${story.joinToString("\n")}", it.readText() in everything) }
            }
            repeat(3) { story += "fin " + pass(direction, deletes, allow = true) }
            val last = pass(direction, deletes, allow = true)
            assertTrue("graine $seed $direction $deletes : jamais stable $last\n${story.joinToString("\n")}", last.changedNothing)
            if (direction == SyncDirection.BOTH) for (path in locals()) remote.text("/nas/$path")?.let { assertEquals("graine $seed $path\n${story.joinToString("\n")}", read(path), it) }
        }
    }
}
