package io.github.thomaszimmer13.xfiles.data.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.drawable.toBitmap
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import io.github.thomaszimmer13.xfiles.data.transfer.DiskLimits
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.domain.NameMatcher
import io.github.thomaszimmer13.xfiles.domain.NameValidator
import java.io.File
import java.io.InterruptedIOException
import java.io.OutputStream
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Une application installée. [apks] : son APK, et ses morceaux si Android l'a reçue en plusieurs fichiers. */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val version: String,
    val versionCode: Long,
    val system: Boolean,
    /** Application d'origine du téléphone, mise à jour depuis : seules ses mises à jour se désinstallent. */
    val updatedSystem: Boolean,
    val enabled: Boolean,
    val launchable: Boolean,
    val apks: List<String>,
    val bytes: Long,
    val installedAt: Long,
    val updatedAt: Long,
    val targetSdk: Int,
) {
    val canUninstall: Boolean get() = !system || updatedSystem
}

enum class AppScope { MINE, SYSTEM, ALL }

enum class AppSort { NAME, SIZE, RECENT }

/** Applications du téléphone : liste, ouverture, copie de l'APK. Désinstaller passe toujours par la question d'Android. */
class InstalledApps(private val context: Context, private val local: LocalTransfer) {
    private val packages: PackageManager get() = context.packageManager

    /** Lire un nom demande d'ouvrir les ressources de l'app : gardé tant qu'elle n'est pas mise à jour. */
    private val labels = ConcurrentHashMap<String, Pair<Long, String>>()

    fun list(): List<InstalledApp> {
        val launchable = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .mapTo(HashSet()) { it.activityInfo.packageName }
        return packages.getInstalledPackages(0).mapNotNull { info -> info.applicationInfo?.let { read(info, it, info.packageName in launchable) } }
    }

    fun isInstalled(packageName: String): Boolean = runCatching { packages.getPackageInfo(packageName, 0) }.isSuccess

    private fun read(info: PackageInfo, app: ApplicationInfo, launchable: Boolean): InstalledApp {
        val label = labels[info.packageName]?.takeIf { it.first == info.lastUpdateTime }?.second
            ?: runCatching { app.loadLabel(packages).toString().trim() }.getOrNull().orEmpty().ifEmpty { info.packageName }
                .also { labels[info.packageName] = info.lastUpdateTime to it }
        val apks = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()
        return InstalledApp(
            packageName = info.packageName,
            label = label,
            version = info.versionName.orEmpty(),
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            system = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
            updatedSystem = app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
            enabled = app.enabled,
            launchable = launchable,
            apks = apks,
            bytes = apks.sumOf { File(it).length() },
            installedAt = info.firstInstallTime,
            updatedAt = info.lastUpdateTime,
            targetSdk = app.targetSdkVersion,
        )
    }

    fun icon(packageName: String, size: Int): Bitmap? = runCatching { packages.getApplicationIcon(packageName).toBitmap(size, size) }.getOrNull()

    fun launchIntent(packageName: String): Intent? = packages.getLaunchIntentForPackage(packageName)

    /** Page de l'application dans les réglages d'Android : autorisations, cache, arrêt forcé. */
    fun settingsIntent(packageName: String): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

    fun uninstallIntent(packageName: String): Intent = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null))

    /** Nom de l'application qui l'a installée (« Play Store »…), ou null si Android ne le sait pas. */
    fun installedBy(packageName: String): String? = runCatching {
        val source = packages.getInstallSourceInfo(packageName).installingPackageName ?: return null
        runCatching { packages.getApplicationLabel(packages.getApplicationInfo(source, 0)).toString() }.getOrDefault(source)
    }.getOrNull()

    /**
     * Copie l'APK de [app] dans [dir] : un seul fichier .apk, ou un .apks (ses morceaux réunis, sans les recompresser)
     * qu'XFiles sait réinstaller. Rien d'incomplet ne reste en cas d'erreur ou d'annulation.
     */
    fun export(app: InstalledApp, dir: File, progress: (Long, Long) -> Unit): File {
        val sources = app.apks.map(::File)
        val total = sources.sumOf { it.length() }
        if (total <= 0) throw FileOperationException(FileOperationException.Reason.NOT_FOUND, app.packageName)
        dir.mkdirs()
        if (total + DiskLimits.MARGIN > dir.usableSpace && dir.usableSpace > 0) throw FileOperationException(FileOperationException.Reason.NO_SPACE, dir.path)
        val target = File(dir, NameValidator.uniqueName(fileName(app), dir.list()?.toList().orEmpty(), keepExtension = true))
        local.writeSafely(target) { tmp ->
            tmp.outputStream().buffered().use { out ->
                var done = 0L
                fun pour(from: File, to: OutputStream) = from.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        to.write(buffer, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
                if (sources.size == 1) {
                    pour(sources.single(), out)
                } else {
                    ZipOutputStream(out).use { zip ->
                        zip.setMethod(ZipOutputStream.STORED)
                        sources.forEach { source ->
                            zip.putNextEntry(ZipEntry(source.name).apply { size = source.length(); compressedSize = size; crc = crcOf(source) })
                            pour(source, zip)
                            zip.closeEntry()
                        }
                    }
                }
            }
        }
        return target
    }

    private fun crcOf(file: File): Long = CRC32().also { crc ->
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                val n = input.read(buffer)
                if (n < 0) break
                crc.update(buffer, 0, n)
            }
        }
    }.value

    /** Dossier de passage des APK à partager ; vidé au démarrage. */
    val shareDir: File get() = File(context.cacheDir, "applications")

    fun cleanUp() {
        deleteRecursivelyNoFollow(shareDir)
    }

    companion object {
        /** « Signal 7.2.apk », sans caractère interdit ; « .apks » pour une application en plusieurs morceaux. */
        fun fileName(app: InstalledApp): String {
            val name = "${app.label} ${app.version}".map { if (it in NameValidator.FORBIDDEN || it.code < 32) '_' else it }.joinToString("").trim().take(80)
            return name.trimEnd('.', ' ').ifEmpty { app.packageName } + if (app.apks.size > 1) ".apks" else ".apk"
        }

        fun arrange(apps: List<InstalledApp>, scope: AppScope, sort: AppSort, query: String): List<InstalledApp> {
            val matcher = NameMatcher(query)
            val collator = Collator.getInstance(Locale.FRENCH).apply { strength = Collator.SECONDARY }
            val byName = compareBy<InstalledApp, String>(collator) { it.label }.thenBy { it.packageName }
            return apps.filter {
                when (scope) {
                    AppScope.MINE -> !it.system
                    AppScope.SYSTEM -> it.system
                    AppScope.ALL -> true
                } && (matcher.matches(it.label) || matcher.matches(it.packageName))
            }.sortedWith(
                when (sort) {
                    AppSort.NAME -> byName
                    AppSort.SIZE -> compareByDescending<InstalledApp> { it.bytes }.then(byName)
                    AppSort.RECENT -> compareByDescending<InstalledApp> { it.updatedAt }.then(byName)
                },
            )
        }

        /** Application en plusieurs morceaux enregistrée par XFiles (ou par une app comparable). */
        fun isBundle(name: String): Boolean = name.endsWith(".apks", ignoreCase = true)
    }
}
