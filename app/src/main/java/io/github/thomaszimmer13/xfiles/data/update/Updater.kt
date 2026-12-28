package io.github.thomaszimmer13.xfiles.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.github.thomaszimmer13.xfiles.data.fs.childrenNoLinks
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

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
    private val http: ApkHttp = ApkHttp(),
) {
    /** APK contrôlé, prêt à installer. */
    val apk = File(dir, "XFiles.apk")

    /** Dernière version publiée si elle est plus récente que celle installée, sinon null. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val body = ByteArrayOutputStream()
        http.get(api, "application/vnd.github+json", MAX_ANSWER) { buffer, n -> body.write(buffer, 0, n) }
        val app = installed()
        Releases.read(body.toString("UTF-8"), abis, downloads).takeIf { Releases.isNewer(it, app.versionName, app.installedAt) }
    }

    /** L'APK de [release] est-il déjà téléchargé et valable ? */
    suspend fun isReady(release: Release): Boolean = withContext(Dispatchers.IO) {
        apk.length() == release.size && ApkHttp.sha256(apk) == release.sha256 && runCatching { verify(apk) }.isSuccess
    }

    /** Télécharge et contrôle l'APK de [release] ; en cas d'échec ou d'annulation, rien ne reste. */
    suspend fun download(release: Release, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        apk.delete()
        http.download(release.url, apk, release.size, progress) { tmp, sha256 ->
            if (sha256 != release.sha256) throw UpdateException(UpdateException.Reason.CORRUPT)
            verify(tmp)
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

    companion object {
        const val API = "https://api.github.com/repos/THOMASZIMMER13/xfiles/releases/latest"
        const val DOWNLOADS = "https://github.com/THOMASZIMMER13/xfiles/releases/download/"
        private const val MAX_ANSWER = 2L * 1024 * 1024
        private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000

        fun create(context: Context): Updater {
            val app = context.applicationContext
            val packages = app.packageManager
            return Updater(
                dir = File(app.cacheDir, "update"),
                installed = {
                    val info = packages.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    InstalledApp(ApkIdentity.of(info, history = false), info.versionName.orEmpty(), info.lastUpdateTime)
                },
                inspect = { file -> packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)?.let { ApkIdentity.of(it, history = true) } },
                abis = Build.SUPPORTED_ABIS.toList(),
            )
        }
    }
}
