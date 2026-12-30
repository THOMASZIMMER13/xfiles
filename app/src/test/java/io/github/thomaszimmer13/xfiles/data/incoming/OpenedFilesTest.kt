package io.github.thomaszimmer13.xfiles.data.incoming

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.OpenFileActivity
import io.github.thomaszimmer13.xfiles.data.incoming.OpenedFiles.Kind
import io.github.thomaszimmer13.xfiles.data.open.FileOpener
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** « Ouvrir avec XFiles » : ce qui est accepté, sous quel nom, et ce qui reste ensuite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenedFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private var time = System.currentTimeMillis()
    private val opened by lazy { OpenedFiles(app, { listOf(tmp.root.path) }) { time } }

    private fun offer(uri: String, text: String): Uri = Uri.parse(uri).also { u ->
        shadowOf(app.contentResolver).registerInputStreamSupplier(u) { text.byteInputStream() }
    }

    @Test fun anAttachmentIsCopiedThenForgotten() = runBlocking {
        val got = opened.receive(offer("content://mail/pieces/contrat.pdf", "abc"), "application/pdf")
        assertTrue(got.copied)
        assertEquals("contrat.pdf", got.file.name)
        assertEquals("abc", got.file.readText())
        assertTrue(io.github.thomaszimmer13.xfiles.data.fs.Ephemeral.isEphemeral(got.file.path, app.cacheDir))
        // Le ménage du démarrage ne touche pas à ce qui vient d'arriver.
        opened.purge(all = true)
        assertTrue(got.file.exists())
        opened.forget(got)
        assertFalse(got.file.parentFile!!.exists())
    }

    @Test fun oldCopiesAreSwept() = runBlocking {
        val got = opened.receive(offer("content://mail/a.txt", "x"), "text/plain")
        opened.purge()
        assertTrue(got.file.exists())
        time += 2 * 24 * 3600 * 1000L
        opened.purge()
        assertFalse(got.file.exists())
        // Un nouveau lancement n'a rien à garder.
        val next = OpenedFiles(app, { emptyList() })
        val kept = opened.receive(offer("content://mail/b.txt", "x"), "text/plain")
        next.purge(all = true)
        assertFalse(kept.file.exists())
    }

    /** H-02 : ni file://, ni une adresse servie par XFiles. */
    @Test fun ourOwnFilesAreRefused() = runBlocking {
        for (uri in listOf("file:///data/data/x/secret", "content://${app.packageName}.fileprovider/cache/x", "content://0@${app.packageName}.fileprovider/x")) {
            try {
                opened.receive(offer(uri, "secret"), "text/plain")
                fail(uri)
            } catch (e: FileOperationException) {
                assertEquals(FileOperationException.Reason.DENIED, e.reason)
            }
        }
    }

    @Test fun names() {
        assertEquals("rapport.pdf", opened.usableName("rapport", "application/pdf"))
        assertEquals("a.7z", opened.usableName("a.7z", "application/octet-stream"))
        assertEquals("notes.bak.txt", opened.usableName("notes.bak", "text/plain; charset=utf-8"))
        assertEquals("_.._x.zip", opened.usableName("/../x.zip", "application/zip"))
        assertEquals("Fichier.zip", opened.usableName("..", "application/zip"))
        assertEquals("Fichier", opened.usableName(null, null))
        assertEquals("photo.jpg", opened.usableName("photo.jpg", "image/jpeg"))
    }

    @Test fun kinds() {
        assertEquals(Kind.ARCHIVE, OpenedFiles.kindOf("a.tar.gz"))
        assertEquals(Kind.DOCUMENT, OpenedFiles.kindOf("a.epub"))
        assertEquals(Kind.MEDIA, OpenedFiles.kindOf("a.m4b"))
        assertEquals(Kind.PLAYLIST, OpenedFiles.kindOf("a.m3u"))
        assertNull(OpenedFiles.kindOf("photo.jpg"))
    }

    /** Ouvert à sa place seulement dans le stockage partagé, hors des dossiers des apps, liens résolus. */
    @Test fun onlySharedFilesAreOpenedInPlace() {
        val file = File(tmp.root, "Films/a.mkv").apply { parentFile!!.mkdirs(); writeText("x") }
        assertEquals(file.canonicalFile, opened.shared(file.path))
        assertNull(opened.shared("/etc/passwd"))
        assertNull(opened.shared("${tmp.root.path}/../${tmp.root.name}x/a"))
        val private = File(tmp.root, "Android/data/app/f.txt").apply { parentFile!!.mkdirs(); writeText("x") }
        assertNull(opened.shared(private.path))
        val link = File(tmp.root, "lien.txt")
        java.nio.file.Files.createSymbolicLink(link.toPath(), File("/etc/hostname").toPath())
        assertNull(opened.shared(link.path))
        assertNull(opened.shared("pipe:[123]"))
    }

    /** XFiles ne se propose pas à lui-même quand il ouvre un fichier avec une autre app. */
    @Test fun xfilesNeverOffersItself() {
        val own = ComponentName(app, OpenFileActivity::class.java)
        val file = File(app.cacheDir, "recus/1/a.pdf").apply { parentFile!!.mkdirs(); writeText("x") }
        shadowOf(android.webkit.MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("pdf", "application/pdf")
        val packages = shadowOf(app.packageManager)
        val other = ComponentName("lecteur", "lecteur.Main")
        packages.addOrUpdateActivity(ActivityInfo().apply { packageName = other.packageName; name = other.className })
        val filter = IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("content"); addDataType("application/pdf") }
        packages.addIntentFilterForActivity(other, filter)
        FileOpener.open(org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).get(), file.path, file.name)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        if (started.action == Intent.ACTION_CHOOSER) {
            assertTrue(started.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.contains(own))
        } else {
            assertFalse(started.component == own)
        }
    }

    @Test fun theSettingTurnsTheOfferOff() {
        assertTrue(OpenFileActivity.isOffered(app))
        OpenFileActivity.setOffered(app, false)
        assertFalse(OpenFileActivity.isOffered(app))
        OpenFileActivity.setOffered(app, true)
        assertTrue(OpenFileActivity.isOffered(app))
    }

}
