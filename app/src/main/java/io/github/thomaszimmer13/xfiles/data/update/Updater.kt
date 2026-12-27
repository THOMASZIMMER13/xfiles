package io.github.thomaszimmer13.xfiles.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinks
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Ce qu'il faut savoir d'un APK pour décider de l'installer ; [signers] : empreintes de ses certificats. */
data class ApkIdentity(val packageName: String, val versionCode: Long, val signers: Set<String>)

/** XFiles tel qu'il est installé. */
data class InstalledApp(val identity: ApkIdentity, val versionName: String, val installedAt: Long)

/**
 * Mises à jour d'XFiles, prises sur les versions publiées de son dépôt GitHub. Rien n'est envoyé sur l'utilisateur.
 * Un APK n'est proposé à l'installation qu'après trois contrôles : taille et empreinte annoncées par GitHub, même
 * signature que l'XFiles installé, numéro plus récent. Android demande ensuite l'accord de l'utilisateur.
 */
class Updater(
    private val dir: File,
    private val installed: () -> InstalledApp,
    private val inspect: (File) -> ApkIdentity?,
    private val abis: List<String>,
    private val api: String = API,
    private val downloads: String = DOWNLOADS,
) {
    /** APK contrôlé, prêt à installer. */
    val apk = File(dir, "XFiles.apk")

    /** Dernière version publiée si elle est plus récente que celle installée, sinon null. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val body = ByteArrayOutputStream()
        get(api, "application/vnd.github+json", MAX_ANSWER) { buffer, n -> body.write(buffer, 0, n) }
        val app = installed()
        Releases.read(body.toString("UTF-8"), abis, downloads).takeIf { Releases.isNewer(it, app.versionName, app.installedAt) }
    }

    /** L'APK de [release] est-il déjà téléchargé et valable ? */
    suspend fun isReady(release: Release): Boolean = withContext(Dispatchers.IO) {
        apk.length() == release.size && sha256(apk) == release.sha256 && runCatching { verify(apk) }.isSuccess
    }

    /** Télécharge et contrôle l'APK de [release] ; en cas d'échec ou d'annulation, rien ne reste. */
    suspend fun download(release: Release, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "XFiles.apk.part")
        // L'installeur d'Android en fait une copie à son tour.
        if (dir.usableSpace in 1 until release.size * 2) throw UpdateException(UpdateException.Reason.NO_SPACE)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            apk.delete()
            var done = 0L
            tmp.outputStream().use { out ->
                get(release.url, "application/octet-stream", release.size) { buffer, n ->
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    done += n
                    progress(done, release.size)
                }
                out.fd.sync()
            }
            if (done != release.size || hex(digest.digest()) != release.sha256) throw UpdateException(UpdateException.Reason.CORRUPT)
            verify(tmp)
            if (!tmp.renameTo(apk)) throw IOException("rename")
        } catch (e: IOException) {
            if (e !is UpdateException && DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE) {
                throw UpdateException(UpdateException.Reason.NO_SPACE, e)
            }
            throw e
        } finally {
            tmp.delete()
        }
    }

    /** Même application, même signature, plus récente ; sinon [UpdateException]. */
    fun verify(file: File) {
        val mine = installed().identity
        val new = inspect(file) ?: throw UpdateException(UpdateException.Reason.CORRUPT)
        if (new.packageName != mine.packageName || mine.signers.isEmpty() || !new.signers.containsAll(mine.signers)) {
            throw UpdateException(UpdateException.Reason.NOT_OURS)
        }
        if (new.versionCode <= mine.versionCode) throw UpdateException(UpdateException.Reason.NOT_NEWER)
    }

    /**
     * Au démarrage : l'APK déjà installé, ou jamais installé, ne sert plus. Celui qui est plus récent est gardé :
     * l'installeur d'Android est peut-être en train de le lire.
     */
    fun cleanUp() {
        val keep = apk.isFile && System.currentTimeMillis() - apk.lastModified() < KEEP_MS && runCatching { verify(apk) }.isSuccess
        dir.childrenNoLinks().filterNot { keep && it == apk }.forEach { deleteRecursivelyNoFollow(it, dir) }
    }

    /** Jamais de passage de https à http par une redirection. */
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followSslRedirects(false).build()
    }

    /** GET ; [limit] : taille maximale acceptée. Une annulation coupe la connexion aussitôt. */
    private suspend fun get(url: String, accept: String, limit: Long, sink: (ByteArray, Int) -> Unit) = coroutineScope {
        val call = http.newCall(Request.Builder().url(url).header("Accept", accept).header("User-Agent", "XFiles-Android").build())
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
                    in 200..299 -> Unit
                    403, 429 -> throw UpdateException(UpdateException.Reason.LIMITED)
                    else -> throw UpdateException(UpdateException.Reason.BAD_ANSWER)
                }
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
        } catch (e: IOException) {
            // Connexion coupée par l'annulation : ce n'est pas une panne.
            ensureActive()
            if (e is UpdateException || DiskLimits.reasonOf(e) == FileOperationException.Reason.NO_SPACE) throw e
            throw UpdateException(UpdateException.Reason.OFFLINE, e)
        } finally {
            watcher.cancel()
        }
    }

    private fun sha256(file: File): String {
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

    companion object {
        const val API = "https://api.github.com/repos/THOMASZIMMER13/xfiles/releases/latest"
        const val DOWNLOADS = "https://github.com/THOMASZIMMER13/xfiles/releases/download/"
        private const val MAX_ANSWER = 2L * 1024 * 1024
        private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        fun create(context: Context): Updater {
            val app = context.applicationContext
            val packages = app.packageManager
            return Updater(
                dir = File(app.cacheDir, "update"),
                installed = {
                    val info = packages.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    InstalledApp(identity(info, history = false), info.versionName.orEmpty(), info.lastUpdateTime)
                },
                inspect = { file -> packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)?.let { identity(it, history = true) } },
                abis = Build.SUPPORTED_ABIS.toList(),
            )
        }

        /** [history] : aussi les anciens certificats, si la clé de signature a été changée dans les règles. */
        private fun identity(info: PackageInfo, history: Boolean): ApkIdentity {
            val signing = info.signingInfo
            val certificates = when {
                signing == null -> emptyList()
                history && !signing.hasMultipleSigners() -> signing.signingCertificateHistory.orEmpty().toList() + signing.apkContentsSigners.orEmpty()
                else -> signing.apkContentsSigners.orEmpty().toList()
            }
            val prints = certificates.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }
            return ApkIdentity(info.packageName, info.longVersionCode, prints.toSet())
        }
    }
}
