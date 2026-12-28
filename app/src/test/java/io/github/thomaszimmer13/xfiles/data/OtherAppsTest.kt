package io.github.thomaszimmer13.xfiles.data

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.thomaszimmer13.xfiles.data.apps.OtherApp
import io.github.thomaszimmer13.xfiles.data.apps.OtherAppState
import io.github.thomaszimmer13.xfiles.data.apps.OtherApps
import io.github.thomaszimmer13.xfiles.data.update.ApkIdentity
import io.github.thomaszimmer13.xfiles.data.update.UpdateException.Reason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.Collections
import java.util.concurrent.Executors

/** Mes autres applications : redirections de GitHub, contrôles avant installation, réponses d'Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class OtherAppsTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private val threads = Executors.newCachedThreadPool()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val content = ByteArray(200_000) { it.toByte() }
    private val app = OtherApp.LISIO
    private var identity: ApkIdentity? = ApkIdentity(app.packageName, 1, setOf(app.signer))
    private val installed = mutableSetOf<OtherApp>()
    private var visible = true
    private val given = Collections.synchronizedList(mutableListOf<Pair<OtherApp, ByteArray>>())

    /** Dernière version au moment de la demande : elle peut changer entre la question et le téléchargement. */
    private var latest = "v1"
    private var asset: (HttpExchange) -> Unit = { reply(it, 200, content) }

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        // Comme GitHub : « latest/download » → version exacte → fichier sur un autre serveur.
        server.createContext("/") { x ->
            val path = x.requestURI.path
            requests += x.requestMethod + " " + path
            when {
                "/releases/latest/download/" in path -> redirect(x, path.replace("latest/download", "download/$latest"))
                "/releases/download/" in path -> redirect(x, "/assets/" + path.substringAfter("/releases/download/"))
                else -> asset(x)
            }
        }
        server.start()
    }

    @After fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun redirect(x: HttpExchange, to: String) = x.use {
        it.responseHeaders.add("Location", to)
        it.sendResponseHeaders(302, -1)
    }

    private fun reply(x: HttpExchange, code: Int, body: ByteArray, type: String = "application/vnd.android.package-archive") = x.use {
        it.responseHeaders.add("Content-Type", type)
        if (it.requestMethod == "HEAD") {
            it.responseHeaders.add("Content-Length", body.size.toString())
            it.sendResponseHeaders(code, -1)
        } else {
            it.sendResponseHeaders(code, body.size.toLong())
            it.responseBody.write(body)
        }
    }

    private fun apps() = OtherApps(
        dir = File(tmp.root, "apps"),
        present = { it in installed },
        inspect = { identity },
        installer = { file, which, onRequest -> onRequest(given.size + 1); given += which to file.readBytes() },
        visible = { visible },
        site = "http://127.0.0.1:${server.address.port}",
    )

    private fun OtherApps.waitFor(which: OtherApp = app, condition: (OtherAppState) -> Boolean): OtherAppState {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            states.value.getValue(which).let { if (condition(it)) return it }
            Thread.sleep(5)
        }
        throw AssertionError("état : ${states.value}")
    }

    private fun OtherApps.failure(): Reason {
        look(app)
        val first = waitFor { it is OtherAppState.Found || it is OtherAppState.Failed }
        if (first is OtherAppState.Failed) return first.reason
        install(app)
        return (waitFor { it is OtherAppState.Failed } as OtherAppState.Failed).reason
    }

    /** Afficher la liste, y revenir : rien n'est demandé au réseau. */
    @Test fun nothingIsAskedBeforeTheButton() {
        installed += OtherApp.INDEXNOTES
        val apps = apps()
        apps.refresh()
        Thread.sleep(100)
        assertEquals(emptyList<String>(), requests)
        assertEquals(OtherAppState.Installed, apps.states.value[OtherApp.INDEXNOTES])
        assertEquals(OtherAppState.Absent, apps.states.value[app])
    }

    @Test fun findsThenDownloadsTheAnnouncedVersion() {
        val apps = apps()
        apps.look(app)
        val found = apps.waitFor { it is OtherAppState.Found } as OtherAppState.Found
        assertEquals(content.size.toLong(), found.apk.size)
        assertTrue("téléchargé sans accord : $requests", requests.all { it.startsWith("HEAD ") })
        // Nouvelle version publiée pendant la question : le fichier reçu est celui dont la taille a été dite.
        latest = "v2"
        apps.install(app)
        apps.waitFor { it == OtherAppState.Installing && given.isNotEmpty() }
        assertEquals("GET /assets/v1/Lisio.apk", requests.last())
        assertTrue(given.single().second.contentEquals(content))
        assertFalse("aucune API", requests.any { "api" in it })
        // Android a sa copie : rien ne reste dans le cache.
        val end = System.currentTimeMillis() + 2_000
        while (File(tmp.root, "apps").list().orEmpty().isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(emptyList<String>(), File(tmp.root, "apps").list().orEmpty().toList())
        apps.onAnswer(app, 1, cancelled = false, problem = null)
        assertEquals(OtherAppState.Installed, apps.states.value[app])
    }

    @Test fun refusingTheQuestionDownloadsNothing() {
        val apps = apps()
        apps.look(app)
        apps.waitFor { it is OtherAppState.Found }
        apps.giveUp(app)
        assertEquals(OtherAppState.Absent, apps.states.value[app])
        apps.install(app)
        Thread.sleep(100)
        assertTrue(requests.none { it.startsWith("GET") })
    }

    /** Chaque refus a sa raison, et rien n'arrive jusqu'à Android. */
    @Test fun wrongFilesAreRefusedWithTheirReason() {
        identity = ApkIdentity("autre.paquet", 1, setOf(app.signer))
        assertEquals(Reason.WRONG_PACKAGE, apps().failure())
        identity = ApkIdentity(app.packageName, 1, setOf("autre"))
        assertEquals(Reason.NOT_OURS, apps().failure())
        identity = ApkIdentity(app.packageName, 1, setOf(app.signer, "autre"))
        assertEquals("signature en plus", Reason.NOT_OURS, apps().failure())
        identity = ApkIdentity(app.packageName, 1, emptySet())
        assertEquals(Reason.NOT_OURS, apps().failure())
        identity = null
        assertEquals(Reason.CORRUPT, apps().failure())
        identity = ApkIdentity(app.packageName, 1, setOf(app.signer))
        // Taille différente de celle annoncée.
        asset = { reply(it, 200, if (it.requestMethod == "HEAD") content else content + 1) }
        assertEquals(Reason.CORRUPT, apps().failure())
        asset = { reply(it, 200, if (it.requestMethod == "HEAD") content else content.copyOf(10)) }
        assertEquals(Reason.CORRUPT, apps().failure())
        asset = { reply(it, 404, ByteArray(1)) }
        assertEquals(Reason.NOT_FOUND, apps().failure())
        asset = { reply(it, 200, content, type = "text/html") }
        assertEquals("portail Wi-Fi", Reason.BAD_ANSWER, apps().failure())
        server.stop(0)
        assertEquals(Reason.OFFLINE, apps().failure())
        assertTrue(given.isEmpty())
        assertEquals(emptyList<String>(), File(tmp.root, "apps").list().orEmpty().toList())
    }

    @Test fun cancelStopsAtOnce() {
        asset = { x ->
            if (x.requestMethod == "HEAD") {
                reply(x, 200, content)
            } else {
                x.sendResponseHeaders(200, content.size.toLong())
                x.responseBody.write(content, 0, 110_000)
                x.responseBody.flush()
                Thread.sleep(20_000)
            }
        }
        val apps = apps()
        apps.look(app)
        apps.waitFor { it is OtherAppState.Found }
        apps.install(app)
        apps.waitFor { it is OtherAppState.Downloading && it.percent > 0 }
        val start = System.nanoTime()
        apps.cancel()
        apps.waitFor { it == OtherAppState.Absent }
        assertTrue(System.nanoTime() - start < 3_000_000_000)
        assertTrue(given.isEmpty())
    }

    /** En arrière-plan, Android interdit d'ouvrir sa fenêtre : la demande attend le retour dans l'app. */
    @Test fun theQuestionWaitsForTheAppToBeVisible() {
        visible = false
        val apps = apps()
        apps.look(app)
        apps.waitFor { it is OtherAppState.Found }
        apps.install(app)
        apps.waitFor { it == OtherAppState.Installing }
        Thread.sleep(500)
        assertTrue(given.isEmpty())
        visible = true
        apps.waitFor { given.isNotEmpty() }
    }

    @Test fun answersOfAndroidAreUnderstood() {
        fun asked() = apps().also { a ->
            given.clear()
            a.look(app)
            a.waitFor { it is OtherAppState.Found }
            a.install(app)
            a.waitFor { it == OtherAppState.Installing && given.isNotEmpty() }
        }
        val cancelled = asked()
        cancelled.onAnswer(app, 7, cancelled = true, problem = Reason.REFUSED)
        assertEquals("réponse à une demande abandonnée", OtherAppState.Installing, cancelled.states.value[app])
        cancelled.onAnswer(app, 1, cancelled = true, problem = Reason.REFUSED)
        assertEquals(OtherAppState.Absent, cancelled.states.value[app])
        val conflict = asked()
        conflict.onAnswer(app, 1, cancelled = false, problem = Reason.CONFLICT)
        assertEquals(OtherAppState.Failed(Reason.CONFLICT), conflict.states.value[app])
        // Installée autrement entre-temps, depuis la page GitHub par exemple.
        installed += app
        conflict.refresh()
        assertEquals(OtherAppState.Installed, conflict.states.value[app])
    }

    /** Liste, manifeste et adresses vont ensemble. */
    @Test fun theListMatchesTheManifest() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val queries = manifest.substringAfter("<queries>").substringBefore("</queries>")
        // Clé d'exemple de React Native : tout le monde la possède, elle ne prouve rien.
        assertTrue(OtherApp.entries.none { it.signer.startsWith("fac61745") })
        OtherApp.entries.forEach { a ->
            assertTrue("${a.label} absente de <queries>", "\"${a.packageName}\"" in queries)
            assertTrue(a.label, Regex("[0-9a-f]{64}").matches(a.signer))
            assertTrue(a.page, a.page.startsWith("https://github.com/THOMASZIMMER13/"))
        }
        assertEquals(
            listOf(
                "https://github.com/THOMASZIMMER13/indexnotes-android/releases/latest/download/IndexNotes.apk",
                "https://github.com/THOMASZIMMER13/lisio-android/releases/latest/download/Lisio.apk",
                "https://github.com/THOMASZIMMER13/jellyaccess/releases/download/android-latest/app-release.apk",
            ),
            OtherApp.entries.map { it.page + "/" + it.file },
        )
    }
}
