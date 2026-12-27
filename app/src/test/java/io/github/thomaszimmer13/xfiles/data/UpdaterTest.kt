package io.github.thomaszimmer13.xfiles.data

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.thomaszimmer13.xfiles.data.update.ApkIdentity
import io.github.thomaszimmer13.xfiles.data.update.InstalledApp
import io.github.thomaszimmer13.xfiles.data.update.NoteLine
import io.github.thomaszimmer13.xfiles.data.update.Release
import io.github.thomaszimmer13.xfiles.data.update.Releases
import io.github.thomaszimmer13.xfiles.data.update.UpdateException
import io.github.thomaszimmer13.xfiles.data.update.UpdateException.Reason
import io.github.thomaszimmer13.xfiles.data.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Mises à jour : lecture de la réponse de GitHub, téléchargement et contrôles, avec un vrai serveur HTTP local. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class UpdaterTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private val threads = Executors.newCachedThreadPool()
    private val content = ByteArray(300_000) { (it * 7).toByte() }
    private val mine = ApkIdentity("io.x", 41, setOf("cle"))
    private var found: ApkIdentity? = ApkIdentity("io.x", 42, setOf("cle"))
    private var answer: (HttpExchange) -> Unit = { send(it, 200, json("v1.1.0").toByteArray()) }
    private var file: (HttpExchange) -> Unit = { send(it, 200, content) }
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        server.createContext("/api") { answer(it) }
        server.createContext("/dl/") { file(it) }
        server.start()
    }

    @After fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun send(x: HttpExchange, code: Int, body: ByteArray) = x.use {
        it.sendResponseHeaders(code, body.size.toLong())
        it.responseBody.write(body)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun asset(name: String, url: String = "$base/dl/$name", digest: String = "sha256:" + sha(content)) =
        """{"name":"$name","size":${content.size},"digest":"$digest","browser_download_url":"$url"}"""

    private fun json(tag: String, vararg assets: String = arrayOf(asset("xfiles-1.1.0-arm64.apk"), asset("xfiles-1.1.0.apk"))) =
        """{"tag_name":"$tag","published_at":"2026-12-28T10:00:00Z","body":"### Nouveautés\r\n- **Mises à jour** depuis `XFiles`\r\n\r\n","assets":[${assets.joinToString()}]}"""

    private fun updater(version: String = "1.0.1", dir: File = File(tmp.root, "update")) =
        Updater(dir, { InstalledApp(mine, version, 1_000L) }, { found }, listOf("arm64-v8a", "armeabi-v7a"), "$base/api", "$base/dl/")

    private fun reason(block: suspend () -> Unit): Reason? = runBlocking {
        try {
            block()
            null
        } catch (e: UpdateException) {
            e.reason
        }
    }

    @Test fun findsDownloadsAndChecks() = runBlocking {
        val u = updater()
        val release = u.check()!!
        assertEquals("1.1.0", release.version)
        assertTrue(release.url, release.url.endsWith("arm64.apk"))
        assertEquals(listOf(NoteLine("Nouveautés", true), NoteLine("Mises à jour depuis XFiles", false)), release.notes)
        assertFalse(u.isReady(release))
        var last = 0L
        u.download(release) { done, total -> last = done; assertEquals(content.size.toLong(), total) }
        assertEquals(content.size.toLong(), last)
        assertTrue(u.isReady(release))
        assertTrue(u.apk.readBytes().contentEquals(content))
        // Au démarrage : gardé tant qu'il est plus récent, effacé une fois installé.
        u.cleanUp()
        assertTrue(u.apk.exists())
        found = ApkIdentity("io.x", 41, setOf("cle"))
        u.cleanUp()
        assertFalse(u.apk.exists())
    }

    @Test fun versionsAreComparedAsNumbers() {
        fun release(v: String, at: Long = 5_000) = Release(v, emptyList(), at, "", 1, "")
        assertTrue(Releases.isNewer(release("1.10.0"), "1.9.9", 0))
        assertTrue(Releases.isNewer(release("2.0.0"), "1.9.9", 0))
        assertFalse(Releases.isNewer(release("1.0.1"), "1.0.1", 0))
        assertFalse(Releases.isNewer(release("1.0.1"), "1.1.0", 0))
        // Version d'essai : seulement ce qui est publié après son installation.
        assertTrue(Releases.isNewer(release("1.1.0"), "dev-f5b855f", 4_000))
        assertFalse(Releases.isNewer(release("1.1.0"), "dev-f5b855f", 6_000))
        runBlocking { assertNull(updater("1.1.0").check()) }
    }

    @Test fun oddAnswersAreRefused() {
        answer = { send(it, 200, json("v1.1.0", asset("xfiles-1.1.0-x86_64.apk")).toByteArray()) }
        assertEquals(Reason.NO_FILE, reason { updater().check() })
        answer = { send(it, 200, json("v1.1.0", asset("xfiles-1.1.0-arm64.apk", url = "http://ailleurs.example/x.apk")).toByteArray()) }
        assertEquals(Reason.BAD_ANSWER, reason { updater().check() })
        answer = { send(it, 200, json("v1.1.0", asset("xfiles-1.1.0-arm64.apk", digest = "")).toByteArray()) }
        assertEquals("sans empreinte", Reason.BAD_ANSWER, reason { updater().check() })
        answer = { send(it, 200, "<html>Portail Wi-Fi</html>".toByteArray()) }
        assertEquals(Reason.BAD_ANSWER, reason { updater().check() })
        answer = { send(it, 403, ByteArray(0)) }
        assertEquals(Reason.LIMITED, reason { updater().check() })
        val u = updater()
        server.stop(0)
        assertEquals(Reason.OFFLINE, reason { u.check() })
    }

    /** Fichier abîmé, tronqué, trop long, d'une autre app, d'une autre signature ou plus ancien : refusé et effacé. */
    @Test fun badFilesAreNeverKept() {
        val u = updater()
        val release = runBlocking { u.check()!! }
        fun refused(expected: Reason) {
            assertEquals(expected, reason { u.download(release) { _, _ -> } })
            assertEquals(expected.name, emptyList<File>(), u.apk.parentFile!!.listFiles().orEmpty().toList())
        }
        file = { send(it, 200, content.clone().apply { this[1000] = 0 }) }
        refused(Reason.CORRUPT)
        file = { send(it, 200, content.copyOf(1000)) }
        refused(Reason.CORRUPT)
        file = { send(it, 200, content + 1) }
        refused(Reason.CORRUPT)
        file = { send(it, 200, content) }
        for ((apk, expected) in listOf(
            ApkIdentity("io.autre", 42, setOf("cle")) to Reason.NOT_OURS,
            ApkIdentity("io.x", 42, setOf("autre")) to Reason.NOT_OURS,
            ApkIdentity("io.x", 42, emptySet()) to Reason.NOT_OURS,
            ApkIdentity("io.x", 41, setOf("cle")) to Reason.NOT_NEWER,
            null to Reason.CORRUPT,
        )) {
            found = apk
            refused(expected)
        }
    }

    /** Annuler coupe la connexion aussitôt, même si le serveur ne répond plus, et n'est pas une erreur. */
    @Test fun cancelIsImmediate() = runBlocking {
        val sent = CountDownLatch(1)
        file = { x ->
            x.sendResponseHeaders(200, content.size.toLong())
            x.responseBody.write(content, 0, 70_000)
            x.responseBody.flush()
            sent.countDown()
            Thread.sleep(20_000)
        }
        val u = updater()
        val release = u.check()!!
        var error: Throwable? = null
        val job = launch(Dispatchers.Default) {
            try {
                u.download(release) { _, _ -> }
            } catch (e: Throwable) {
                error = e
                throw e
            }
        }
        launch(Dispatchers.IO) { sent.await(10, TimeUnit.SECONDS) }.join()
        val start = System.nanoTime()
        job.cancelAndJoin()
        assertTrue("trop long", System.nanoTime() - start < 5_000_000_000)
        assertTrue(error.toString(), error is kotlinx.coroutines.CancellationException)
        assertEquals(emptyList<File>(), u.apk.parentFile!!.listFiles().orEmpty().toList())
    }
}
