package io.github.thomaszimmer13.xfiles.data

import android.net.Uri
import io.github.thomaszimmer13.xfiles.data.archive.Archives
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.data.document.TextDrafts
import io.github.thomaszimmer13.xfiles.data.incoming.IncomingUris
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.remote.ServerStore
import io.github.thomaszimmer13.xfiles.data.remote.WebDavRemote
import io.github.thomaszimmer13.xfiles.data.rename.BatchRename
import io.github.thomaszimmer13.xfiles.data.rename.RenameJournal
import io.github.thomaszimmer13.xfiles.data.rename.RenameMode
import io.github.thomaszimmer13.xfiles.data.rename.RenameRules
import io.github.thomaszimmer13.xfiles.data.rename.RenameSource
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import kotlinx.coroutines.runBlocking
import io.github.thomaszimmer13.xfiles.data.media.PlaylistEntry
import io.github.thomaszimmer13.xfiles.data.media.Playlists
import io.github.thomaszimmer13.xfiles.data.source.FileItem
import io.github.thomaszimmer13.xfiles.data.transfer.ConflictChoice
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.transfer.TransferCancelledException
import io.github.thomaszimmer13.xfiles.data.transfer.TransferListener
import io.github.thomaszimmer13.xfiles.data.transfer.TransferMode
import io.github.thomaszimmer13.xfiles.domain.FileSorter
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Audit du 27 décembre 2026 : pertes de données et entrées piégées (couche données). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Audit3DataTest {

    @get:Rule val tmp = TemporaryFolder()

    private val cancelled = object : TransferListener { override val isCancelled = true }

    private fun file(rel: String, text: String = "x") = File(tmp.root, rel).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun zip(target: File) = target.also {
        it.parentFile!!.mkdirs()
        ZipOutputStream(it.outputStream()).use { out -> out.putNextEntry(ZipEntry("a.txt")); out.write("piege".toByteArray()); out.closeEntry() }
    }

    /** Archive nommée « ...zip » ou « .zip » : annuler l'extraction ne doit rien effacer autour. */
    @Test fun trappedArchiveNamesNeverTouchNeighbours() {
        for (name in listOf("...zip", "..zip", ".zip", "...tar", ".tar")) {
            val photo = file("sd/Photos/famille.jpg", "photo")
            val note = file("sd/Download/note.txt", "note")
            val archive = File(tmp.root, "sd/Download/$name")
            if (name.endsWith("zip")) zip(archive) else tar(archive, "a.txt")
            runCatching { Archives.extract(archive.path, null, archive.parentFile!!, cancelled) }
            assertTrue("$name a effacé Photos", photo.exists())
            assertTrue("$name a effacé Download", note.exists())
            archive.delete()
        }
    }

    private fun tar(target: File, vararg names: String) = target.also {
        it.parentFile!!.mkdirs()
        TarArchiveOutputStream(it.outputStream()).use { out ->
            for (n in names) {
                val data = "contenu".toByteArray()
                out.putArchiveEntry(TarArchiveEntry(n).apply { if (!n.endsWith("/")) size = data.size.toLong() })
                if (!n.endsWith("/")) out.write(data)
                out.closeArchiveEntry()
            }
        }
    }

    /** « tar -cf x.tar . » : tous les noms commencent par « ./ ». */
    @Test fun tarWithDotEntries() {
        val note = file("d/a.txt", "le mien")
        val archive = tar(File(tmp.root, "d/x.tar"), "./", "./a.txt", "./sous/", "./sous/b.txt")
        val roots = Archives.list(archive.path).filter { it.parent == "" }.map { it.path }.toSet()
        assertEquals(setOf("a.txt", "sous"), roots)
        runCatching { Archives.extract(archive.path, ".", archive.parentFile!!, cancelled) }
        assertTrue(note.exists())
        val out = File(Archives.extract(archive.path, null, archive.parentFile!!))
        assertEquals("le mien", note.readText())
        assertEquals("contenu", File(out, "sous/b.txt").readText())
    }

    /** Déplacement avec remplacement, app tuée à chaque étape possible : le contenu déplacé survit toujours. */
    @Test fun recoverKeepsTheOnlyCopyOfAMovedFile() {
        for (step in 1..4) {
            val root = File(tmp.root, "etape$step")
            val journal = File(root, "journal.txt")
            val src = file("etape$step/src/a.txt", "précieux")
            file("etape$step/dest/a.txt", "ancien")
            var calls = 0
            var saved: String? = null
            // Processus tué : plus aucun renommage ni nettoyage n'a d'effet, le journal reste tel quel.
            val crash = LocalTransfer(journal, rename = { from, to ->
                if (++calls >= step) { if (saved == null) saved = journal.readText(); throw Error("arrêt brutal") } else from.renameTo(to)
            })
            runCatching { crash.transfer(src.path, File(root, "dest").path, TransferMode.MOVE, ConflictChoice.REPLACE) }
            saved?.let { journal.writeText(it) }
            LocalTransfer(journal).recover()
            val survivors = root.walkTopDown().filter { it.isFile && it != journal }.associate { it.path to it.readText() }
            assertTrue("étape $step, contenu perdu : $survivors", "précieux" in survivors.values)
            assertTrue("étape $step, fichier caché : $survivors", survivors.keys.none { LocalTransfer.isReplaceTemp(File(it).name) })
        }
    }

    /** Dossier illisible (interdit, clé débranchée) : un déplacement par copie ne supprime pas l'original. */
    @Test fun movingAnUnreadableFolderKeepsTheOriginal() {
        file("src/Projet/a.txt", "a")
        val secret = file("src/Projet/Prive/b.txt", "b")
        val dest = File(tmp.root, "dest").apply { mkdirs() }
        val source = File(tmp.root, "src/Projet")
        // Autre volume simulé (renommage direct refusé), et « Prive » illisible.
        fun transfer() = LocalTransfer(null, rename = { from, to -> from != source && from.renameTo(to) }, children = { dir ->
            if (dir.name == "Prive") throw java.io.IOException("illisible") else dir.listFiles()!!.toList()
        })
        runCatching { transfer().transfer(source.path, dest.path, TransferMode.MOVE, null) }
        assertTrue("original supprimé", secret.exists())
        assertEquals("copie partielle laissée", 0, dest.list()!!.size)
        // En copie, le reste est copié et le manque est signalé.
        val done = transfer().transfer(source.path, dest.path, TransferMode.COPY, null) as io.github.thomaszimmer13.xfiles.data.transfer.TransferResult.Done
        assertEquals(1, done.unreadable)
        assertTrue(File(dest, "Projet/a.txt").exists())
    }

    /** Nom accentué de près de 255 octets : le remplacement passe, sans supprimer l'ancien d'avance. */
    @Test fun replaceWithAVeryLongAccentedName() {
        val name = "é".repeat(124) + ".txt"
        val src = file("src/$name", "nouveau")
        file("dest/$name", "ancien")
        LocalTransfer(null).transfer(src.path, File(tmp.root, "dest").path, TransferMode.COPY, ConflictChoice.REPLACE)
        assertEquals("nouveau", File(tmp.root, "dest/$name").readText())
        assertEquals(1, File(tmp.root, "dest").list()!!.size)
    }

    /** Carte retirée au démarrage : la réparation attend son retour. */
    @Test fun recoveryWaitsForAMissingVolume() {
        val journal = File(tmp.root, "j.txt").apply { writeText(File(tmp.root, "carte/Docs").path) }
        LocalTransfer(journal).recover()
        assertTrue(journal.exists())
        file("carte/Docs/.xfiles-remplace-1234abcd-a-lettre.txt", "ancien")
        LocalTransfer(journal).recover()
        assertEquals("ancien", File(tmp.root, "carte/Docs/lettre.txt").readText())
        assertFalse(journal.exists())
    }

    /** La réparation du démarrage laisse tranquille une copie qui vient de commencer. */
    @Test fun recoveryIgnoresOperationsOfThisSession() {
        val journal = File(tmp.root, "j2.txt")
        val transfer = LocalTransfer(journal)
        val target = File(tmp.root, "d").apply { mkdirs() }.let { File(it, "recu.txt") }
        transfer.writeSafely(target) { fresh ->
            fresh.writeText("reçu")
            transfer.recover()
            assertTrue("fichier en cours effacé", fresh.exists())
            assertTrue("note perdue", target.parent in journal.readText())
        }
        assertEquals("reçu", target.readText())
    }

    /** App tuée au milieu d'un renommage par lot : chaque fichier retrouve un nom lisible. */
    @Test fun interruptedBatchRenameGivesNamesBack() {
        val dir = File(tmp.root, "lot").apply { mkdirs() }
        val a = file("lot/a.txt", "A")
        val b = file("lot/b.txt", "B")
        val journalFile = File(tmp.root, "renommages.txt")
        val temps = listOf(a, b).mapIndexed { i, f -> f to File(dir, ".xfiles-renommage-1-$i") }
        RenameJournal(journalFile).begin(temps)
        temps.forEach { (from, to) -> from.renameTo(to) } // puis l'app est tuée
        RenameJournal(journalFile).recover()
        assertEquals(setOf("a.txt", "b.txt"), dir.list()!!.toSet())
        assertFalse(journalFile.exists())
        // Lot normal : le journal ne garde rien.
        val plan = listOf(a, b).map { RenameSource(it.path, it.name, 0, false) }
            .let { BatchRename.plan(it, dir.list()!!.toList(), RenameRules(mode = RenameMode.TEMPLATE, template = "x{n}")) }
        assertEquals(2, BatchRename.apply(plan, RenameJournal(journalFile)).size)
        assertEquals(setOf("x1.txt", "x2.txt"), dir.list()!!.toSet())
        assertFalse(journalFile.exists())
    }

    /** Fiche perdue ou vide (disque plein, coupure) : l'élément reste visible et restaurable. */
    @Test fun trashShowsItemsWhoseRecordIsLost() {
        val volume = File(tmp.root, "volume").apply { mkdirs() }
        val trash = LocalTrash({ listOf(volume.path) })
        val entry = trash.moveToTrash(file("volume/Docs/a.txt", "a").path)
        val other = trash.moveToTrash(file("volume/Docs/b.txt", "b").path)
        File(entry.trashDir, "info/${entry.id}.properties").delete()
        File(other.trashDir, "info/${other.id}.properties").writeText("")
        val listed = trash.list()
        assertEquals(2, listed.size)
        assertEquals(2, trash.count())
        assertEquals(setOf("a", "b"), listed.map { File(trash.restore(it)).readText() }.toSet())
        assertEquals(0, trash.count())
    }

    /** Clé de chiffrement momentanément indisponible : modifier un serveur n'efface pas les mots de passe des autres. */
    @Test fun keystoreFailureDoesNotEraseSavedPasswords() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var working = true
        fun store() = ServerStore(app, { "chiffré:$it" }, { if (working) it.removePrefix("chiffré:") else null })
        store().save(RemoteServer("s1", Protocol.SFTP, "NAS", "nas", password = "secret"))
        working = false
        store().save(RemoteServer("s2", Protocol.FTP, "Autre", "ftp"))
        working = true
        val again = store().apply { load() }
        assertEquals("secret", again.get("s1")!!.password)
        // Effacer volontairement un mot de passe marche toujours.
        again.save(again.get("s1")!!.copy(password = ""))
        assertEquals("", store().apply { load() }.get("s1")!!.password)
    }

    /** L'analyseur XML d'Android ne connaît pas « disallow-doctype-decl » et lance une erreur : WebDAV doit marcher quand même. */
    @Test fun webDavWorksWithAndroidXmlParser() {
        val key = "javax.xml.parsers.DocumentBuilderFactory"
        val before = System.getProperty(key)
        System.setProperty(key, AndroidLikeFactory::class.java.name)
        try {
            val xml = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/dav/</d:href></d:response>
                <d:response><d:href>/dav/note.txt</d:href></d:response></d:multistatus>"""
            assertEquals(listOf("note.txt"), WebDavRemote.parseMultistatus(xml.byteInputStream(), "/", "/dav/").map { it.name })
            val trap = """<?xml version="1.0"?><!DOCTYPE d [<!ENTITY x "y">]><d:multistatus xmlns:d="DAV:"/>"""
            assertTrue(runCatching { WebDavRemote.parseMultistatus(trap.byteInputStream(), "/", "/dav/") }.isFailure)
        } finally {
            if (before == null) System.clearProperty(key) else System.setProperty(key, before)
        }
    }

    /** Serveur FTP qui refuse de lister : une erreur, jamais un dossier vide. */
    @Test fun ftpListingFailureIsAnError() {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            Thread {
                runCatching {
                    server.accept().use { s ->
                        val out = s.getOutputStream()
                        fun say(t: String) { out.write((t + "\r\n").toByteArray()); out.flush() }
                        say("220 pret")
                        val data = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
                        s.getInputStream().bufferedReader().forEachLine { line ->
                            when (line.substringBefore(' ').uppercase()) {
                                "USER" -> say("331 mdp")
                                "PASS" -> say("230 ok")
                                "TYPE", "OPTS" -> say("200 ok")
                                "PASV" -> say("227 ok (127,0,0,1,${data.localPort / 256},${data.localPort % 256})")
                                "EPSV" -> say("500 non")
                                "MLSD" -> say("500 inconnu")
                                "LIST" -> say("425 connexion de données impossible")
                                "QUIT" -> say("221 bye")
                                else -> say("500 ?")
                            }
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
            val client = io.github.thomaszimmer13.xfiles.data.remote.FtpRemote(RemoteServer("f", Protocol.FTP, "ftp", "127.0.0.1", server.localPort, username = "u", password = "p"))
            val result = runCatching { client.list("/") }
            assertTrue("dossier vide annoncé : ${result.getOrNull()}", result.isFailure)
        }
    }

    /** Texte coupé à la limite au milieu d'un « é » : le reste n'est pas relu dans un mauvais encodage. */
    @Test fun truncatedTextKeepsItsAccents() {
        val bytes = "éé".toByteArray()
        assertEquals(2, io.github.thomaszimmer13.xfiles.data.document.DocumentReader.wholeUtf8Length(bytes, 3))
        assertEquals(4, io.github.thomaszimmer13.xfiles.data.document.DocumentReader.wholeUtf8Length(bytes, 4))
        assertEquals(1, io.github.thomaszimmer13.xfiles.data.document.DocumentReader.wholeUtf8Length("a€".toByteArray(), 3))
    }

    /** Brouillon de l'éditeur : gardé pour un fichier ordinaire, jamais pour une copie de coffre. */
    @Test fun draftsNeverKeepVaultText() {
        val cache = File(tmp.root, "cache").apply { mkdirs() }
        val drafts = TextDrafts(File(tmp.root, "brouillons"), cache)
        drafts.keep("/sdcard/note.txt", TextDrafts.Draft("été", 5))
        drafts.keep(File(cache, "remote/vault-1/code.txt").path, TextDrafts.Draft("secret", 5))
        assertEquals(TextDrafts.Draft("été", 5), drafts.find("/sdcard/note.txt"))
        assertEquals(1, File(tmp.root, "brouillons").list()!!.size)
        drafts.forget("/sdcard/note.txt")
        assertEquals(null, drafts.find("/sdcard/note.txt"))
    }

    /** Remise en place refusée après un échec : le seul exemplaire n'est pas supprimé. */
    @Test fun failedRollbackKeepsTheSource() {
        val src = file("src/a.txt", "précieux")
        file("dest/a.txt", "ancien")
        val target = File(tmp.root, "dest")
        val transfer = LocalTransfer(null, rename = { from, to -> if (to == src || to == File(target, "a.txt")) false else from.renameTo(to) })
        runCatching { transfer.transfer(src.path, target.path, TransferMode.MOVE, ConflictChoice.REPLACE) }
        val survivors = tmp.root.walkTopDown().filter { it.isFile }.map { it.readText() }.toSet()
        assertTrue("contenu perdu : $survivors", "précieux" in survivors)
    }

    /** Copie interrompue par un arrêt brutal : pas de fichier tronqué sous son nom définitif. */
    @Test fun interruptedCopyNeverLooksComplete() {
        val src = file("src/film.mkv", "x".repeat(2_000_000))
        val dest = File(tmp.root, "dest").apply { mkdirs() }
        var seen: List<String> = emptyList()
        LocalTransfer(null).transfer(src.path, dest.path, TransferMode.COPY, null, object : TransferListener {
            override fun onBytes(count: Long) { if (seen.isEmpty()) seen = dest.list()!!.toList() }
        })
        assertFalse("visible pendant la copie : $seen", "film.mkv" in seen)
        assertEquals(listOf("film.mkv"), dest.list()!!.toList())
    }

    /** « 0@paquet.fileprovider » désigne aussi le fournisseur d'XFiles. */
    @Test fun ownProviderWithUserIdIsRefused() {
        val pkg = "io.github.thomaszimmer13.xfiles"
        assertFalse(IncomingUris.acceptable(Uri.parse("content://0@$pkg.fileprovider/remote/vault-1/releve.pdf"), pkg))
        assertFalse(IncomingUris.acceptable(Uri.parse("content://$pkg.fileprovider/remote/x"), pkg))
        assertTrue(IncomingUris.acceptable(Uri.parse("content://10@com.android.providers.media.documents/x"), pkg))
    }

    /** Ajouter un titre ne doit pas effacer de la liste ceux qui sont absents pour l'instant (carte SD retirée). */
    @Test fun appendKeepsMissingEntriesAndStreams() {
        val song = file("m/b.mp3")
        val list = file("m/rock.m3u8", "#EXTM3U\n#EXTINF:12,Absent\n/storage/1234-ABCD/a.mp3\n")
        Playlists.append(list, listOf(PlaylistEntry(song.path)))
        assertTrue(list.readText(), "/storage/1234-ABCD/a.mp3" in list.readText())
        assertTrue("b.mp3" in list.readText())
        val stream = file("m/radio.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:10\nseg1.ts\n")
        runCatching { Playlists.append(stream, listOf(PlaylistEntry(song.path))) }
        assertTrue(stream.readText(), "seg1.ts" in stream.readText())
    }

    /** « Chapitre 10 » vient après « Chapitre 2 » (livres audio). */
    @Test fun numbersSortNaturally() {
        fun item(n: String) = FileItem("/d/$n", n, false, 1, 1, null)
        val names = listOf("Chapitre 10.mp3", "Chapitre 2.mp3", "Chapitre 1.mp3").map(::item)
        assertEquals(listOf("Chapitre 1.mp3", "Chapitre 2.mp3", "Chapitre 10.mp3"), FileSorter.sort(names, SortOptions()).map { it.name })
    }

    /** Archives compressées en plusieurs flux (pbzip2, cat a.gz b.gz) : rien ne manque. */
    @Test fun concatenatedTarGz() {
        val plain = tar(File(tmp.root, "t/x.tar"), "a.txt", "b.txt", "c.txt").readBytes()
        val multi = File(tmp.root, "t/x.tar.gz")
        multi.outputStream().use { out ->
            for (part in listOf(plain.copyOfRange(0, 1024), plain.copyOfRange(1024, plain.size))) {
                val b = java.io.ByteArrayOutputStream()
                java.util.zip.GZIPOutputStream(b).use { it.write(part) }
                out.write(b.toByteArray())
            }
        }
        assertEquals(setOf("a.txt", "b.txt", "c.txt"), Archives.list(multi.path).map { it.path }.toSet())
    }

    /** Une page de scan illisible fait échouer l'enregistrement, au lieu de disparaître du PDF (A-22). */
    @Test fun scanNeverDropsAPageSilently() {
        // Comme Android : une image absente donne null, pas une fausse image.
        org.robolectric.shadows.ShadowBitmapFactory.setAllowInvalidImageData(false)
        val missing = io.github.thomaszimmer13.xfiles.data.ocr.ScannedPage(File(tmp.root, "page-1.jpg"), 100, 100, emptyList(), emptyList())
        val pdf = File(tmp.root, "Scan.pdf")
        val result = runCatching {
            io.github.thomaszimmer13.xfiles.data.ocr.ScanPdf.write(ApplicationProvider.getApplicationContext(), listOf(missing), pdf, "Scan")
        }
        assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is java.io.IOException && "page-1.jpg" in result.exceptionOrNull()!!.message.orEmpty())
    }

    /** Photos d'un scan interrompu : effacées au démarrage suivant ; celles du scan en cours restent (A-22). */
    @Test fun orphanScansArePurged() {
        val old = file("scan/1000/page-1.jpg")
        val current = file("scan/5000/page-1.jpg")
        io.github.thomaszimmer13.xfiles.ui.scanner.ScannerViewModel.purgeOrphans(tmp.root, 5000)
        assertFalse(old.exists())
        assertTrue(current.exists())
    }
}

/** Fabrique XML qui, comme celle d'Android, refuse toute option inconnue. */
class AndroidLikeFactory : javax.xml.parsers.DocumentBuilderFactory() {
    private val real = javax.xml.parsers.DocumentBuilderFactory::class.java.getMethod("newDefaultInstance").invoke(null) as javax.xml.parsers.DocumentBuilderFactory
    override fun newDocumentBuilder(): javax.xml.parsers.DocumentBuilder = real.also { it.isNamespaceAware = isNamespaceAware }.newDocumentBuilder()
    override fun setAttribute(name: String?, value: Any?) = throw IllegalArgumentException(name)
    override fun getAttribute(name: String?): Any = throw IllegalArgumentException(name)
    override fun setFeature(name: String?, value: Boolean) = throw javax.xml.parsers.ParserConfigurationException(name)
    override fun getFeature(name: String?): Boolean = throw javax.xml.parsers.ParserConfigurationException(name)
}
