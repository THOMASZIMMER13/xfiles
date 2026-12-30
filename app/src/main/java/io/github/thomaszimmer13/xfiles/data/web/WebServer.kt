package io.github.thomaszimmer13.xfiles.data.web

import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import io.github.thomaszimmer13.xfiles.domain.NameCheck
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Petit serveur web pour gérer les fichiers du téléphone depuis le navigateur d'un ordinateur du même réseau.
 *
 * Protections :
 * - il n'écoute que sur l'adresse locale donnée, jamais sur toutes ;
 * - rien n'est montré sans le [code] affiché sur le téléphone ; cinq erreurs bloquent les essais une minute ;
 * - la session est un cookie illisible par les pages ; une action exige en plus un en-tête qu'un autre site ne peut pas
 *   envoyer, et le nom d'hôte est vérifié (un site ne peut pas se faire passer pour cette adresse) ;
 * - [WebFiles] borne ce qui est visible ; supprimer met à la corbeille ; rien n'est jamais remplacé.
 */
class WebServer(
    private val address: InetAddress,
    val code: String,
    private val files: WebFiles,
    private val page: WebPage,
    private val transfer: LocalTransfer,
    private val trash: LocalTrash,
    private val canWrite: () -> Boolean,
    private val onChange: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var socket: ServerSocket? = null
    private val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue())
    private val acceptor = Executors.newSingleThreadExecutor()
    private val open: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val sessions: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val busy = AtomicInteger()
    private val reserved = HashSet<File>()
    private val random = SecureRandom()

    @Volatile var lastActivity = now()
        private set

    /** Un envoi ou un téléchargement est en cours. */
    val isBusy: Boolean get() = busy.get() > 0

    /** Navigateurs connectés avec le code. */
    val clients: Int get() = sessions.size

    val port: Int get() = socket?.localPort ?: 0
    private val host: String get() = "${address.hostAddress}:$port"

    /** Commence à écouter ; essaie les ports habituels, sinon un port libre quelconque. */
    fun start() {
        val server = (listOf(8080, 8081, 8082, 8888, 0)).firstNotNullOf { p ->
            val s = ServerSocket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(address, p), 20)
                s
            } catch (e: IOException) {
                s.close()
                if (p == 0) throw e
                null
            }
        }
        socket = server
        acceptor.execute {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                open += client
                try {
                    pool.execute { serve(client) }
                } catch (_: RejectedExecutionException) {
                    close(client)
                }
            }
        }
    }

    fun stop() {
        runCatching { socket?.close() }
        open.toList().forEach(::close)
        sessions.clear()
        pool.shutdownNow()
        acceptor.shutdownNow()
    }

    private fun close(client: Socket) {
        open -= client
        runCatching { client.close() }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = TIMEOUT_MS
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
            val out = client.getOutputStream().buffered(64 * 1024)
            var response = HttpResponse(out, head = false)
            try {
                val request = HttpRequest.read(input) ?: return
                response = HttpResponse(out, head = request.method == "HEAD")
                if (request.header("Expect")?.equals("100-continue", ignoreCase = true) == true) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                    out.flush()
                }
                handle(request, response)
            } catch (e: HttpException) {
                if (!response.started) response.text(e.status, page.errorText(e.status))
            } catch (e: FileOperationException) {
                if (!response.started) response.text(if (e.reason == FileOperationException.Reason.NO_SPACE) 507 else 403, page.errorText(if (e.reason == FileOperationException.Reason.NO_SPACE) 507 else 403))
            } catch (e: IOException) {
                if (!response.started) runCatching {
                    val status = if (DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE) 507 else 500
                    response.text(status, page.errorText(status))
                }
            } catch (e: RuntimeException) {
                // Nom que le stockage refuse, par exemple : une réponse, plutôt qu'une connexion coupée sans explication.
                if (!response.started) response.text(500, page.errorText(500)) else throw e
            }
            out.flush()
            // Fin propre : ce que le navigateur envoyait encore est lu un instant, sinon il perdrait la réponse.
            runCatching {
                client.shutdownOutput()
                client.soTimeout = 500
                val rest = ByteArray(16 * 1024)
                var n = 0
                while (n < 64 && input.read(rest) >= 0) n++
            }
        } catch (_: Exception) {
            // Connexion coupée par l'autre côté.
        } finally {
            close(client)
        }
    }

    // --- Accès ---

    private var failures = 0
    private var blockedUntil = 0L

    /** Vérifie le code ; null si les essais sont bloqués. */
    @Synchronized
    private fun tryCode(given: String): Boolean? {
        val t = now()
        if (t < blockedUntil) return null
        val ok = MessageDigest.isEqual(given.filter { it.isDigit() }.toByteArray(), code.toByteArray())
        if (ok) {
            failures = 0
        } else if (++failures >= MAX_FAILURES) {
            failures = 0
            blockedUntil = t + BLOCK_MS
        }
        return ok
    }

    private fun newSession(): String {
        val token = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        if (sessions.size >= MAX_SESSIONS) sessions.clear()
        sessions += token
        onChange()
        return token
    }

    private fun handle(request: HttpRequest, response: HttpResponse) {
        // Un site malveillant pourrait faire pointer son propre nom vers cette adresse : seul le vrai nom est servi.
        if (request.header("Host") != host) throw HttpException(403)
        val get = request.method == "GET" || request.method == "HEAD"
        val path = request.path
        when {
            get && path == listOf("style.css") -> return response.send(200, "text/css; charset=utf-8", page.css)
            get && path == listOf("app.js") -> return response.send(200, "text/javascript; charset=utf-8", page.js)
            request.method == "POST" && path == listOf("login") -> return login(request, response)
        }
        if (request.cookie(COOKIE)?.let { it in sessions } != true) {
            // Pas encore de code : la page de connexion, quelle que soit l'adresse demandée.
            if (get) return response.html(401, page.login(null))
            throw HttpException(401)
        }
        lastActivity = now()
        if (!get) {
            // En-tête posé par notre page ; un autre site ne peut pas l'ajouter sans une permission que l'on ne donne jamais.
            if (request.header("X-XFiles") != "1" || request.header("Origin").let { it != null && it != "http://$host" }) throw HttpException(403)
            if (!canWrite()) throw HttpException(403)
        }
        val place = path.drop(1)
        when (path.firstOrNull()) {
            null -> if (get) response.html(200, page.home(files.volumes())) else throw HttpException(405)
            "d" -> if (get) directory(place, response) else throw HttpException(405)
            "f" -> if (get) download(place, request, response) else throw HttpException(405)
            "z" -> if (get) zip(place, response, request.method == "HEAD") else throw HttpException(405)
            "u" -> if (request.method == "PUT") upload(place, request, response) else throw HttpException(405)
            "a" -> if (request.method == "POST") action(place, request, response) else throw HttpException(405)
            else -> throw HttpException(404)
        }
        lastActivity = now()
    }

    private fun login(request: HttpRequest, response: HttpResponse) {
        when (tryCode(request.form()["code"].orEmpty())) {
            true -> response.redirect("/", "Set-Cookie" to "$COOKIE=${newSession()}; Path=/; HttpOnly; SameSite=Strict")
            false -> response.html(401, page.login(WebPage.LoginProblem.WRONG))
            null -> response.html(429, page.login(WebPage.LoginProblem.BLOCKED))
        }
    }

    private fun find(segments: List<String>, directory: Boolean): WebFiles.Place =
        files.resolve(segments)?.takeIf { it.file.isDirectory == directory } ?: throw HttpException(404)

    // --- Lecture ---

    private fun directory(segments: List<String>, response: HttpResponse) {
        val place = find(segments, directory = true)
        response.html(200, page.directory(place, files.children(place), canWrite()))
    }

    private fun <T> working(block: () -> T): T {
        busy.incrementAndGet()
        try {
            return block()
        } finally {
            busy.decrementAndGet()
            lastActivity = now()
        }
    }

    private fun disposition(name: String) = "Content-Disposition" to "attachment; filename*=UTF-8''" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")

    private fun download(segments: List<String>, request: HttpRequest, response: HttpResponse) = working {
        val file = find(segments, directory = false).file
        val size = file.length()
        val range = request.header("Range")?.let { parseRange(it, size) ?: run {
            response.start(416, listOf("Content-Range" to "bytes */$size", "Content-Length" to "0"))
            return@working
        } }
        val from = range?.first ?: 0L
        val count = if (range == null) size else range.last - range.first + 1
        // Toujours un téléchargement, jamais un affichage : une page web du téléphone ne s'exécute pas ici.
        val headers = listOf("Content-Type" to "application/octet-stream", "Content-Length" to count.toString(), "Accept-Ranges" to "bytes", disposition(file.name)) +
            if (range != null) listOf("Content-Range" to "bytes $from-${range.last}/$size") else emptyList()
        response.start(if (range == null) 200 else 206, headers)
        if (request.method == "HEAD") return@working
        file.inputStream().use { input ->
            input.channel.position(from)
            response.raw { out -> pour(input, count, out) }
        }
    }

    /** Dossier entier en zip, préparé au fil de l'envoi ; un élément illisible est sauté. */
    private fun zip(segments: List<String>, response: HttpResponse, head: Boolean) = working {
        val place = find(segments, directory = true)
        response.start(200, listOf("Content-Type" to "application/zip", "Transfer-Encoding" to "chunked", disposition(place.name + ".zip")))
        if (head) return@working
        val body = response.chunked()
        val zip = ZipOutputStream(body.buffered(64 * 1024))
        zip.setLevel(1)
        fun add(folder: WebFiles.Place, prefix: String) {
            for (file in files.children(folder).sortedBy { it.name.lowercase() }) {
                val name = prefix + file.name
                if (file.isDirectory) {
                    zip.putNextEntry(ZipEntry("$name/").apply { time = file.lastModified() })
                    zip.closeEntry()
                    add(WebFiles.Place(folder.volume, folder.segments + file.name, file), "$name/")
                } else {
                    val input = try {
                        file.inputStream()
                    } catch (_: IOException) {
                        continue
                    }
                    input.use {
                        zip.putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
                        it.copyTo(zip, 256 * 1024)
                        zip.closeEntry()
                    }
                }
            }
        }
        add(place, "")
        // close() n'est appelé qu'ici : après une erreur, le navigateur voit un téléchargement interrompu.
        zip.close()
    }

    // --- Écriture ---

    private fun upload(segments: List<String>, request: HttpRequest, response: HttpResponse) = working {
        val dir = find(segments.dropLast(1), directory = true)
        val length = request.length
        if (length < 0) throw HttpException(411)
        val wanted = segments.last().map { if (it in NameValidator.FORBIDDEN || it.code < 32) '_' else it }.joinToString("").trim()
        if (NameValidator.check(wanted, emptyList()) !is NameCheck.Valid || !files.allowed(dir.segments + wanted)) throw HttpException(403)
        if (DiskLimits.isFat32(dir.file.path) && length > DiskLimits.FAT32_MAX_FILE) throw HttpException(507)
        if (length + DiskLimits.MARGIN > dir.file.usableSpace) throw HttpException(507)
        // Nom réservé dès maintenant : deux envois du même nom en même temps ne se remplacent pas.
        val target = synchronized(reserved) {
            val taken = dir.file.list()?.toList().orEmpty() + reserved.filter { it.parentFile == dir.file }.map { it.name }
            File(dir.file, NameValidator.uniqueName(wanted, taken, keepExtension = true)).also { reserved += it }
        }
        try {
            transfer.writeSafely(target) { tmp ->
                tmp.outputStream().use { out ->
                    pour(request.body, length, out)
                    out.fd.sync()
                }
            }
        } finally {
            synchronized(reserved) { reserved -= target }
        }
        onChange()
        response.text(201, target.name)
    }

    private fun action(what: List<String>, request: HttpRequest, response: HttpResponse) {
        val form = request.form()
        val place = files.resolve(form["p"].orEmpty().split('/').filter { it.isNotEmpty() }.map(HttpRequest::decode)) ?: throw HttpException(404)
        fun checked(existing: List<String>, current: String? = null): String {
            val name = when (val check = NameValidator.check(form["name"].orEmpty(), existing, current)) {
                is NameCheck.Valid -> check.name
                NameCheck.Unchanged -> current!!
                is NameCheck.Invalid -> throw HttpException(if (check.problem == io.github.thomaszimmer13.xfiles.domain.NameProblem.ALREADY_EXISTS) 409 else 400)
            }
            return name
        }
        when (what.singleOrNull()) {
            "mkdir" -> {
                if (!place.file.isDirectory) throw HttpException(404)
                val name = checked(place.file.list()?.toList().orEmpty())
                if (!files.allowed(place.segments + name) || !File(place.file, name).mkdir()) throw HttpException(403)
                response.text(201, name)
            }
            "rename" -> {
                if (place.isRoot) throw HttpException(403)
                val parent = place.file.parentFile ?: throw HttpException(403)
                val name = checked(parent.list()?.toList().orEmpty(), place.name)
                if (!files.allowed(place.segments.dropLast(1) + name) || (name != place.name && !place.file.renameTo(File(parent, name)))) throw HttpException(403)
                response.text(200, name)
            }
            "trash" -> {
                if (place.isRoot) throw HttpException(403)
                trash.moveToTrash(place.file.path)
                response.text(200, place.name)
            }
            else -> throw HttpException(404)
        }
        onChange()
    }

    private fun pour(input: InputStream, count: Long, out: java.io.OutputStream) {
        val buffer = ByteArray(256 * 1024)
        var left = count
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw IOException("connexion coupée")
            out.write(buffer, 0, n)
            left -= n
            lastActivity = now()
        }
    }

    companion object {
        private const val MAX_CONNECTIONS = 16
        private const val TIMEOUT_MS = 30_000
        private const val MAX_FAILURES = 5
        private const val BLOCK_MS = 60_000L
        private const val MAX_SESSIONS = 20
        private const val COOKIE = "xfiles"

        /** Six chiffres : assez, avec le blocage des essais, pour un réseau local ; et faciles à recopier. */
        fun newCode(): String = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')

        /** « bytes=0-99 », « bytes=100- », « bytes=-50 » ; null si on ne peut pas y répondre. */
        internal fun parseRange(header: String, size: Long): LongRange? {
            val m = Regex("""bytes=(\d*)-(\d*)""").matchEntire(header.trim()) ?: return null
            val (a, b) = m.destructured
            val from: Long
            val to: Long
            if (a.isEmpty()) {
                val n = b.toLongOrNull() ?: return null
                from = (size - n).coerceAtLeast(0)
                to = size - 1
                if (n == 0L) return null
            } else {
                from = a.toLongOrNull() ?: return null
                to = if (b.isEmpty()) size - 1 else (b.toLongOrNull() ?: return null).coerceAtMost(size - 1)
            }
            return if (from > to || from >= size) null else from..to
        }
    }
}
