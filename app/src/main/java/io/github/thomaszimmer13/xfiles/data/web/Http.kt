package io.github.thomaszimmer13.xfiles.data.web

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/** Demande refusée avant même d'être comprise ; [status] est renvoyé tel quel. */
class HttpException(val status: Int) : IOException("HTTP $status")

/** Demande HTTP/1.1 : première ligne et en-têtes, bornés ; le corps reste à lire dans [body]. */
class HttpRequest(
    val method: String,
    /** Adresse découpée et décodée : « /d/0/Mes%20docs » → [d, 0, Mes docs]. */
    val path: List<String>,
    private val headers: Map<String, String>,
    val body: InputStream,
) {
    fun header(name: String): String? = headers[name.lowercase()]

    /** Taille du corps ; -1 s'il n'est pas annoncé. */
    val length: Long get() = header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: -1

    fun cookie(name: String): String? = header("Cookie")?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    /** Champs d'un petit formulaire. */
    fun form(): Map<String, String> {
        val n = length
        if (n < 0) throw HttpException(411)
        if (n > MAX_FORM) throw HttpException(413)
        val bytes = ByteArray(n.toInt())
        var read = 0
        while (read < bytes.size) {
            val r = body.read(bytes, read, bytes.size - read)
            if (r < 0) throw HttpException(400)
            read += r
        }
        return String(bytes, Charsets.UTF_8).split('&').filter { it.isNotEmpty() }.associate { part ->
            decode(part.substringBefore('=').replace("+", " ")) to decode(part.substringAfter('=', "").replace("+", " "))
        }
    }

    companion object {
        private const val MAX_LINE = 8 * 1024
        private const val MAX_HEADERS = 64
        private const val MAX_FORM = 64 * 1024

        /** Lit une demande ; null si l'autre côté a fermé sans rien dire. */
        fun read(input: InputStream): HttpRequest? {
            val first = line(input) ?: return null
            val parts = first.split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw HttpException(400)
            val headers = HashMap<String, String>()
            while (true) {
                val line = line(input) ?: throw HttpException(400)
                if (line.isEmpty()) break
                if (headers.size >= MAX_HEADERS) throw HttpException(431)
                val colon = line.indexOf(':')
                if (colon <= 0) throw HttpException(400)
                val name = line.substring(0, colon).lowercase()
                // Deux fois le même en-tête sensible : demande ambiguë, refusée.
                if (name in headers && name in setOf("content-length", "host", "transfer-encoding")) throw HttpException(400)
                headers[name] = line.substring(colon + 1).trim()
            }
            if ("transfer-encoding" in headers) throw HttpException(411)
            val target = parts[1]
            if (!target.startsWith("/")) throw HttpException(400)
            val path = target.substringBefore('?').split('/').filter { it.isNotEmpty() }.map(::decode)
            return HttpRequest(parts[0], path, headers, input)
        }

        private fun line(input: InputStream): String? {
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0) null else throw HttpException(400)
                if (b == '\n'.code) break
                if (out.size() >= MAX_LINE) throw HttpException(414)
                out.write(b)
            }
            return out.toString("UTF-8").trimEnd('\r')
        }

        /** « %C3%A9 » → « é » ; « + » reste « + » dans un chemin. */
        fun decode(s: String): String = try {
            URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            throw HttpException(400)
        }
    }
}

/** Réponse : une seule par connexion, que l'on ferme ensuite. */
class HttpResponse(private val out: OutputStream, private val head: Boolean) {
    /** Vrai dès que la première ligne est partie : il est trop tard pour répondre une erreur. */
    var started = false
        private set

    fun start(status: Int, headers: List<Pair<String, String>>) {
        started = true
        val text = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(REASONS[status] ?: "OK").append("\r\n")
            (headers + SAFE).forEach { (name, value) -> append(name).append(": ").append(value.replace("\r", "").replace("\n", "")).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(text.toByteArray(Charsets.UTF_8))
    }

    fun send(status: Int, type: String, body: ByteArray, vararg headers: Pair<String, String>) {
        start(status, listOf("Content-Type" to type, "Content-Length" to body.size.toString()) + headers)
        if (!head) out.write(body)
        out.flush()
    }

    fun html(status: Int, body: String, vararg headers: Pair<String, String>) = send(status, "text/html; charset=utf-8", body.toByteArray(), *headers)

    fun text(status: Int, body: String) = send(status, "text/plain; charset=utf-8", body.toByteArray())

    fun redirect(to: String, vararg headers: Pair<String, String>) = send(303, "text/plain", ByteArray(0), "Location" to to, *headers)

    /** Corps écrit directement, sa taille ayant été annoncée. */
    fun raw(write: (OutputStream) -> Unit) = write(out)

    /** Corps dont la taille n'est pas connue d'avance ; une coupure se voit (le dernier morceau manque). */
    fun chunked(): OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            out.write(len.toString(16).toByteArray())
            out.write(CRLF)
            out.write(b, off, len)
            out.write(CRLF)
        }

        override fun close() {
            out.write("0\r\n\r\n".toByteArray())
            out.flush()
        }
    }

    private companion object {
        val CRLF = "\r\n".toByteArray()
        val REASONS = mapOf(
            100 to "Continue", 200 to "OK", 201 to "Created", 206 to "Partial Content", 303 to "See Other", 400 to "Bad Request", 401 to "Unauthorized",
            403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed", 409 to "Conflict", 411 to "Length Required", 413 to "Content Too Large",
            414 to "URI Too Long", 416 to "Range Not Satisfiable", 429 to "Too Many Requests", 431 to "Request Header Fields Too Large",
            500 to "Internal Server Error", 507 to "Insufficient Storage",
        )

        /** Rien n'est gardé par le navigateur, rien d'extérieur n'est chargé, aucun fichier du téléphone n'est exécuté. */
        val SAFE = listOf(
            "Cache-Control" to "no-store",
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "X-Frame-Options" to "DENY",
            "Content-Security-Policy" to "default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
        )
    }
}
