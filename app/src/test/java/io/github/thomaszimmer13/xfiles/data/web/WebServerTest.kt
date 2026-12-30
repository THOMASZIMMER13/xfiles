package io.github.thomaszimmer13.xfiles.data.web

import androidx.test.core.app.ApplicationProvider
import android.app.Application
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.zip.ZipInputStream

/** Accès depuis un ordinateur, avec de vraies connexions : qui entre, ce qui se voit, ce qui peut changer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WebServerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val root by lazy { File(tmp.root, "emulated").apply { mkdirs() } }
    private val trash by lazy { LocalTrash({ listOf(root.path) }) }
    private var write = true
    private var hidden = false
    private var time = 1_000_000L
    private lateinit var server: WebServer
    private val base get() = "127.0.0.1:${server.port}"

    @Before fun start() {
        File(root, "Docs").mkdirs()
        File(root, "Docs/a b & <c>.txt").writeText("0123456789")
        File(root, "Docs/sous/dedans.txt").apply { parentFile!!.mkdirs(); writeText("dedans") }
        File(root, "Docs/.cache").writeText("caché")
        File(root, "Android/data/app/secret.txt").apply { parentFile!!.mkdirs(); writeText("secret") }
        File(root, "Android/lisible.txt").writeText("ok")
        File(tmp.root, "dehors.txt").writeText("dehors")
        java.nio.file.Files.createSymbolicLink(File(root, "lien").toPath(), tmp.root.toPath())
        val page = WebPage({ id, args -> app.getString(id, *args) })
        server = WebServer(
            InetAddress.getByName("127.0.0.1"), "123456", WebFiles({ listOf("Mémoire interne" to root.path) }, { hidden }),
            page, LocalTransfer(), trash, { write }, now = { time },
        )
        server.start()
    }

    @After fun stop() = server.stop()

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = body.decodeToString()
    }

    /** Une demande brute, telle quelle : les bibliothèques corrigeraient les adresses piégées. */
    private fun raw(request: String, body: ByteArray = ByteArray(0)): Reply = Socket("127.0.0.1", server.port).use { s ->
        s.soTimeout = 10_000
        s.getOutputStream().run { write(request.toByteArray()); write(body); flush() }
        val all = s.getInputStream().readBytes()
        val split = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
        val head = String(all, 0, split, Charsets.UTF_8).split("\r\n")
        Reply(
            head[0].split(' ')[1].toInt(),
            head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() },
            all.copyOfRange(split + 4, all.size),
        )
    }

    private fun ask(method: String, path: String, cookie: String? = session, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): Reply {
        val lines = buildString {
            append("$method $path HTTP/1.1\r\nHost: ${headers["Host"] ?: base}\r\n")
            cookie?.let { append("Cookie: autre=1; xfiles=$it\r\n") }
            (headers - "Host").forEach { (k, v) -> append("$k: $v\r\n") }
            if (body != null) append("Content-Length: ${body.size}\r\n")
            append("\r\n")
        }
        return raw(lines, body ?: ByteArray(0))
    }

    private fun login(code: String) = ask("POST", "/login", cookie = null, body = "code=$code".toByteArray())
    private val session by lazy { login("123456").headers.getValue("set-cookie").substringAfter("xfiles=").substringBefore(';') }
    private val ours = mapOf("X-XFiles" to "1")
    private fun act(action: String, form: String, headers: Map<String, String> = ours) = ask("POST", "/a/$action", headers = headers, body = form.toByteArray())

    @Test fun nothingWithoutTheCode() {
        for (path in listOf("/", "/d/emulated", "/f/emulated/Docs/a%20b%20%26%20%3Cc%3E.txt", "/z/emulated/Docs", "/inconnu")) {
            for (cookie in listOf(null, "", "faux")) {
                val r = ask("GET", path, cookie)
                assertEquals(path, 401, r.status)
                assertFalse("dedans" in r.text || "0123" in r.text || "Docs" in r.text)
                assertTrue("<label for=\"code\">" in r.text)
            }
        }
        assertEquals(401, ask("PUT", "/u/emulated/Docs/x.txt", null, ours, "x".toByteArray()).status)
        assertEquals(401, ask("POST", "/a/trash", null, ours, "p=emulated/Docs".toByteArray()).status)
        assertFalse(File(root, "Docs/x.txt").exists())
        // Le code peut être tapé avec des espaces, comme il est affiché.
        val r = login("123+456")
        assertEquals(303, r.status)
        assertTrue(r.headers.getValue("set-cookie").let { "HttpOnly" in it && "SameSite=Strict" in it })
    }

    @Test fun guessingIsBlocked() {
        repeat(5) { assertEquals(401, login("00000$it").status) }
        // Même le bon code attend.
        assertEquals(429, login("123456").status)
        time += 61_000
        assertEquals(303, login("123456").status)
        assertTrue(WebServer.newCode().matches(Regex("\\d{6}")))
    }

    @Test fun pagesAreReadable() {
        val home = ask("GET", "/")
        assertEquals(200, home.status)
        assertTrue("<a href=\"/d/emulated\">Mémoire interne</a>" in home.text)
        val page = ask("GET", "/d/emulated/Docs").text
        // Titre, fil d'Ariane, tableau avec en-têtes ; les noms sont protégés, les boutons disent sur quoi ils agissent.
        assertTrue("<html lang=\"fr\">" in page && ">Docs</h1>" in page && "<nav aria-label=" in page && "aria-current=\"page\"" in page)
        assertTrue("<th scope=\"row\"><a href=\"/f/emulated/Docs/a%20b%20%26%20%3Cc%3E.txt\" download>a b &amp; &lt;c&gt;.txt</a></th>" in page)
        assertTrue("aria-label=\"Mettre a b &amp; &lt;c&gt;.txt à la corbeille\"" in page)
        assertTrue("role=\"status\"" in page)
        assertFalse(".cache" in page || "<c>" in page)
        // Aucun script ni style dans la page : la règle de sécurité les refuserait.
        assertFalse(Regex("<script(?! src)|style=|onclick").containsMatchIn(page))
        assertTrue("script-src 'self'" in home.headers.getValue("content-security-policy"))
        write = false
        val readOnly = ask("GET", "/d/emulated/Docs").text
        assertFalse("data-action" in readOnly || "type=\"file\"" in readOnly)
    }

    @Test fun downloadsWholeOrInParts() {
        val url = "/f/emulated/Docs/a%20b%20%26%20%3Cc%3E.txt"
        val whole = ask("GET", url)
        assertEquals("0123456789", whole.text)
        assertEquals("attachment; filename*=UTF-8''a%20b%20%26%20%3Cc%3E.txt", whole.headers["content-disposition"])
        val part = ask("GET", url, headers = mapOf("Range" to "bytes=3-5"))
        assertEquals(206, part.status)
        assertEquals("345", part.text)
        assertEquals("bytes 3-5/10", part.headers["content-range"])
        assertEquals("89", ask("GET", url, headers = mapOf("Range" to "bytes=-2")).text)
        assertEquals(416, ask("GET", url, headers = mapOf("Range" to "bytes=50-")).status)
        val head = ask("HEAD", url)
        assertEquals("10", head.headers["content-length"])
        assertEquals(0, head.body.size)
        assertEquals(1L..2L, WebServer.parseRange("bytes=1-2", 10))
        for (bad in listOf("bytes=5-2", "octets=1-2", "bytes=-", "bytes=1-2,4-5", "bytes=-0")) assertNull(bad, WebServer.parseRange(bad, 10))
    }

    @Test fun aFolderComesAsAZip() {
        val r = ask("GET", "/z/emulated/Docs")
        assertEquals("chunked", r.headers["transfer-encoding"])
        val names = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(unchunk(r.body))).use { zip ->
            generateSequence { zip.nextEntry }.forEach { names[it.name] = zip.readBytes().decodeToString() }
        }
        assertEquals(setOf("a b & <c>.txt", "sous/", "sous/dedans.txt"), names.keys)
        assertEquals("dedans", names["sous/dedans.txt"])
    }

    private fun unchunk(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (true) {
            val end = (i until b.size).first { b[it] == '\r'.code.toByte() }
            val n = String(b, i, end - i).toInt(16)
            if (n == 0) return out.toByteArray()
            out.write(b, end + 2, n)
            i = end + 2 + n + 2
        }
    }

    /** Rien de ce que l'adresse contient ne mène hors du stockage visible. */
    @Test fun trickyPathsLeadNowhere() {
        val paths = listOf(
            "/f/emulated/../dehors.txt", "/f/emulated/%2e%2e/dehors.txt", "/f/emulated/Docs/..%2f..%2fdehors.txt", "/f/emulated/lien/dehors.txt",
            "/d/emulated/lien", "/d/emulated/Android/data", "/f/emulated/android/DATA/app/secret.txt", "/f/emulated/Docs/.cache", "/f/autre/etc/passwd",
            "/f/emulated//etc/passwd", "/f/emulated/Docs/a%00.txt", "/f/emulated/Docs", "/d/emulated/Docs/sous/dedans.txt", "/f", "/d/emulated/.xfiles-corbeille",
        )
        for (path in paths) {
            val r = ask("GET", path)
            assertTrue("$path : ${r.status}", r.status in listOf(400, 404))
            assertFalse(path, "dehors" == r.text || "secret" == r.text)
        }
        assertEquals("ok", ask("GET", "/f/emulated/Android/lisible.txt").text)
        for (bad in listOf("GET /%zz HTTP/1.1", "GET http://ailleurs/ HTTP/1.1", "GET / FTP", "x")) assertEquals(bad, 400, raw("$bad\r\nHost: $base\r\n\r\n").status)
        assertEquals(414, raw("GET /${"a".repeat(9000)} HTTP/1.1\r\n\r\n").status)
        assertEquals(431, raw("GET / HTTP/1.1\r\n" + (0..70).joinToString("") { "h$it: x\r\n" } + "\r\n").status)
        assertEquals(400, raw("POST /login HTTP/1.1\r\nHost: $base\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nab").status)
    }

    /** Une page d'un autre site ne peut ni agir, ni se faire passer pour le téléphone. */
    @Test fun otherSitesCannotAct() {
        assertEquals(403, ask("GET", "/", headers = mapOf("Host" to "piege.example")).status)
        val form = "p=emulated/Docs"
        assertEquals(403, act("trash", form, emptyMap()).status)
        assertEquals(403, act("trash", form, ours + ("Origin" to "http://piege.example")).status)
        assertTrue(File(root, "Docs").exists())
        assertEquals(405, ask("GET", "/a/trash").status)
        write = false
        assertEquals(403, act("trash", form).status)
        assertEquals(403, ask("PUT", "/u/emulated/Docs/x.txt", headers = ours, body = "x".toByteArray()).status)
        assertTrue(File(root, "Docs").exists())
        assertFalse(File(root, "Docs/x.txt").exists())
    }

    @Test fun uploadsNeverReplaceAndNeverStayHalfWritten() {
        val bytes = ByteArray(700_000) { it.toByte() }
        val first = ask("PUT", "/u/emulated/Docs/%C3%A9t%C3%A9%201.bin".replace("%C3%A9", "e"), headers = ours, body = bytes)
        assertEquals(201, first.status)
        assertEquals("ete 1.bin", first.text)
        assertArrayEquals(bytes, File(root, "Docs/ete 1.bin").readBytes())
        assertEquals("ete 1 2.bin", ask("PUT", "/u/emulated/Docs/ete%201.bin", headers = ours, body = "x".toByteArray()).text)
        assertEquals(700_000, File(root, "Docs/ete 1.bin").length())
        assertEquals("vide.txt", ask("PUT", "/u/emulated/Docs/vide.txt", headers = ours, body = ByteArray(0)).text)
        assertEquals("a_b.txt", ask("PUT", "/u/emulated/Docs/a%3Ab.txt", headers = ours, body = "x".toByteArray()).text)
        // Coupé en route : rien ne reste.
        Socket("127.0.0.1", server.port).use { s ->
            s.getOutputStream().write("PUT /u/emulated/Docs/coupe.bin HTTP/1.1\r\nHost: $base\r\nCookie: xfiles=$session\r\nX-XFiles: 1\r\nContent-Length: 1000\r\n\r\nabc".toByteArray())
        }
        val limit = System.currentTimeMillis() + 5000
        while (server.isBusy && System.currentTimeMillis() < limit) Thread.sleep(20)
        Thread.sleep(100)
        assertFalse(File(root, "Docs").list()!!.any { "coupe" in it || "remplace" in it })
        assertEquals(403, ask("PUT", "/u/emulated/Docs/.cachette", headers = ours, body = "x".toByteArray()).status)
        assertEquals(403, ask("PUT", "/u/emulated/Docs/..", headers = ours, body = "x".toByteArray()).status)
        assertEquals(404, ask("PUT", "/u/emulated/Android/data/x", headers = ours, body = "x".toByteArray()).status)
        assertEquals(411, ask("PUT", "/u/emulated/Docs/x", headers = ours).status)
        assertEquals(507, ask("PUT", "/u/emulated/Docs/enorme", headers = ours + ("Content-Length" to "9000000000000000")).status)
    }

    @Test fun createRenameTrash() {
        assertEquals(201, act("mkdir", "p=emulated/Docs&name=Nouveau+dossier").status)
        assertTrue(File(root, "Docs/Nouveau dossier").isDirectory)
        assertEquals(409, act("mkdir", "p=emulated/Docs&name=nouveau dossier").status)
        assertEquals(400, act("mkdir", "p=emulated/Docs&name=a/b").status)
        assertEquals(200, act("rename", "p=emulated/Docs/Nouveau%2520dossier&name=Projets").status)
        assertTrue(File(root, "Docs/Projets").isDirectory)
        assertEquals(409, act("rename", "p=emulated/Docs/Projets&name=SOUS").status)
        assertEquals(200, act("trash", "p=emulated/Docs/sous").status)
        assertFalse(File(root, "Docs/sous").exists())
        assertEquals("sous", trash.list().single().name)
        // Ni la racine, ni la corbeille, ni les données des apps.
        for (p in listOf("emulated", "emulated/.xfiles-corbeille", "emulated/Android/data", "")) assertTrue(act("trash", "p=$p").status in listOf(403, 404))
        assertTrue(File(root, "Android/data/app/secret.txt").exists())
        assertNotNull(root.list())
    }

    @Test fun stoppingClosesEverything() {
        val cookie = session
        assertEquals(200, ask("GET", "/", cookie).status)
        assertEquals(1, server.clients)
        val port = server.port
        server.stop()
        // Le système finit de fermer dès que le fil qui attendait se réveille.
        val limit = System.currentTimeMillis() + 3000
        while (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) {
            if (System.currentTimeMillis() > limit) throw AssertionError("encore ouvert")
            Thread.sleep(20)
        }
        assertEquals(0, server.clients)
    }
}
