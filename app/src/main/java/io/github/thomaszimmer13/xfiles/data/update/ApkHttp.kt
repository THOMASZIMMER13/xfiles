package io.github.thomaszimmer13.xfiles.data.update

import android.content.pm.PackageInfo
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Ce qu'il faut savoir d'un APK pour décider de l'installer ; [signers] : empreintes SHA-256 de ses certificats. */
data class ApkIdentity(val packageName: String, val versionCode: Long, val signers: Set<String>) {
    companion object {
        /** [history] : aussi les anciens certificats, si la clé de signature a été changée dans les règles. */
        fun of(info: PackageInfo, history: Boolean): ApkIdentity {
            val signing = info.signingInfo
            val certificates = when {
                signing == null -> emptyList()
                history && !signing.hasMultipleSigners() -> signing.signingCertificateHistory.orEmpty().toList() + signing.apkContentsSigners.orEmpty()
                else -> signing.apkContentsSigners.orEmpty().toList()
            }
            val prints = certificates.map { ApkHttp.hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }
            return ApkIdentity(info.packageName, info.longVersionCode, prints.toSet())
        }
    }
}

/** Fichier trouvé : [url] est l'adresse de la version exacte, pour que le fichier annoncé soit celui reçu. */
data class RemoteApk(val url: String, val size: Long)

/**
 * Téléchargement d'un APK, commun aux mises à jour d'XFiles et à « Mes autres applications ». Les erreurs sont des
 * [UpdateException] ; une annulation coupe la connexion aussitôt.
 */
class ApkHttp {
    /** Jamais de passage de https à http par une redirection. */
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followSslRedirects(false).build()
    }

    /** GET ; [limit] : taille maximale acceptée. */
    suspend fun get(url: String, accept: String, limit: Long, sink: (ByteArray, Int) -> Unit) =
        answer(Request.Builder().url(url).header("Accept", accept)) { response ->
            val input = response.body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) throw UpdateException(UpdateException.Reason.CORRUPT)
                sink(buffer, n)
            }
        }

    /**
     * Taille de l'APK à [url], sans le télécharger. « latest/download » renvoie vers la version du moment : c'est
     * l'adresse de cette version, sous [releases], qui est gardée.
     */
    suspend fun find(url: String, releases: String): RemoteApk =
        answer(Request.Builder().url(url).header("Accept-Encoding", "identity").head()) { response ->
            val address = generateSequence(response) { it.priorResponse }.map { it.request.url.toString() }.firstOrNull { it.startsWith(releases) }
            val size = response.header("Content-Length")?.toLongOrNull() ?: -1
            // Une page web à la place du fichier : portail d'un Wi-Fi public, par exemple.
            val page = response.header("Content-Type").orEmpty().startsWith("text/")
            if (address == null || size <= 0 || page) throw UpdateException(UpdateException.Reason.BAD_ANSWER)
            RemoteApk(address, size)
        }

    /**
     * Télécharge [url] dans [target], d'abord sous un nom provisoire. [verify] reçoit ce fichier et son empreinte,
     * et lève une [UpdateException] pour le refuser. En cas d'échec ou d'annulation, rien ne reste.
     */
    suspend fun download(url: String, target: File, size: Long, progress: (Long, Long) -> Unit, verify: (File, String) -> Unit) {
        val dir = target.parentFile!!.apply { mkdirs() }
        // L'installeur d'Android en fait une copie à son tour.
        if (dir.usableSpace in 1 until size * 2) throw UpdateException(UpdateException.Reason.NO_SPACE)
        val tmp = File(dir, target.name + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            var done = 0L
            tmp.outputStream().use { out ->
                get(url, "application/octet-stream", size) { buffer, n ->
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    done += n
                    progress(done, size)
                }
                out.fd.sync()
            }
            if (done != size) throw UpdateException(UpdateException.Reason.CORRUPT)
            verify(tmp, hex(digest.digest()))
            if (!tmp.renameTo(target)) throw IOException("rename")
        } catch (e: IOException) {
            if (e !is UpdateException && DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE) {
                throw UpdateException(UpdateException.Reason.NO_SPACE, e)
            }
            throw e
        } finally {
            tmp.delete()
        }
    }

    private suspend fun <T> answer(request: Request.Builder, read: CoroutineScope.(Response) -> T): T = coroutineScope {
        val call = client.newCall(request.header("User-Agent", "XFiles-Android").build())
        val watcher = launch(Dispatchers.Default) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                when (response.code) {
                    in 200..299 -> read(response)
                    403, 429 -> throw UpdateException(UpdateException.Reason.LIMITED)
                    404, 410 -> throw UpdateException(UpdateException.Reason.NOT_FOUND)
                    else -> throw UpdateException(UpdateException.Reason.BAD_ANSWER)
                }
            }
        } catch (e: IOException) {
            // Connexion coupée par l'annulation : ce n'est pas une panne.
            ensureActive()
            if (e is UpdateException || DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE) throw e
            throw UpdateException(UpdateException.Reason.OFFLINE, e)
        } finally {
            watcher.cancel()
        }
    }

    companion object {
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return hex(digest.digest())
        }
    }
}
