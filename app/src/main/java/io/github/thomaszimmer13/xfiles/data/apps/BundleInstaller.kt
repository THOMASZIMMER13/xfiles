package io.github.thomaszimmer13.xfiles.data.apps

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.source.FileOperationException
import java.io.File
import java.io.InterruptedIOException
import java.util.zip.ZipFile

/**
 * Installe un fichier .apks : tous ses APK sont donnés ensemble à Android, qui vérifie leurs signatures, demande
 * l'accord de l'utilisateur, puis répond à [BundleReceiver].
 */
class BundleInstaller(private val context: Context) {

    fun install(file: File, progress: (Long, Long) -> Unit) {
        ZipFile(file).use { zip ->
            // Seulement les APK posés à la racine : aucun nom venu de l'archive ne sert de chemin.
            val apks = zip.entries().asSequence().filter { !it.isDirectory && '/' !in it.name && it.name.endsWith(".apk", ignoreCase = true) && it.size > 0 }.toList()
            if (apks.isEmpty()) throw FileOperationException(FileOperationException.Reason.BAD_ARCHIVE, file.name)
            val total = apks.sumOf { it.size }
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setSize(total) }
            val id = installer.createSession(params)
            try {
                installer.openSession(id).use { session ->
                    var done = 0L
                    apks.forEachIndexed { index, apk ->
                        session.openWrite("$index.apk", 0, apk.size).use { out ->
                            zip.getInputStream(apk).use { input ->
                                val buffer = ByteArray(256 * 1024)
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                    done += n
                                    progress(done, total)
                                }
                            }
                            session.fsync(out)
                        }
                    }
                    // Android ajoute son résultat à cette réponse : seule raison de la laisser modifiable.
                    val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                    val answer = Intent(context, BundleReceiver::class.java).setPackage(context.packageName).putExtra(BundleReceiver.EXTRA_NAME, file.name)
                    session.commit(PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
                }
            } catch (e: Exception) {
                runCatching { installer.abandonSession(id) }
                throw e
            }
        }
    }
}

/** Réponses d'Android : d'abord sa question, à montrer, puis le résultat, annoncé où que l'on soit dans XFiles. */
class BundleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val transfers = (context.applicationContext as XFilesApplication).container.transfers
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val message = when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (question != null && runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
                R.string.bundle_refused
            }
            PackageInstaller.STATUS_SUCCESS -> R.string.bundle_installed
            PackageInstaller.STATUS_FAILURE_ABORTED -> R.string.other_app_cancelled
            PackageInstaller.STATUS_FAILURE_CONFLICT -> R.string.bundle_conflict
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.bundle_incompatible
            PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.remote_error_no_space
            else -> R.string.bundle_refused
        }
        transfers.say(context.getString(message, name))
    }

    companion object {
        const val EXTRA_NAME = "io.github.thomaszimmer13.xfiles.BUNDLE"
    }
}
