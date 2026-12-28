package io.github.thomaszimmer13.xfiles.data.apps

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.update.UpdateException
import java.io.File
import java.io.IOException

/** Confie un APK contrôlé à Android, qui demande l'accord de l'utilisateur puis répond à [InstallReceiver]. */
class AndroidInstaller(private val context: Context) {

    /** [onRequest] reçoit le numéro de la demande, avant toute réponse d'Android. */
    fun install(apk: File, app: OtherApp, onRequest: (Int) -> Unit) {
        val installer = context.packageManager.packageInstaller
        // Question précédente restée sans réponse.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        params.setSize(apk.length())
        val id = installer.createSession(params)
        onRequest(id)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Android ajoute son résultat à cette réponse : seule raison de la laisser modifiable.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val answer = Intent(context, InstallReceiver::class.java).setPackage(context.packageName)
                    .putExtra(InstallReceiver.EXTRA_APP, app.name).putExtra(InstallReceiver.EXTRA_REQUEST, id)
                session.commit(PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
            }
        } catch (e: IOException) {
            runCatching { installer.abandonSession(id) }
            throw e
        } catch (e: RuntimeException) {
            // Installation interdite par l'administrateur du téléphone, par exemple.
            runCatching { installer.abandonSession(id) }
            throw UpdateException(UpdateException.Reason.REFUSED, e)
        }
    }
}

/** Réponses d'Android à une installation : d'abord sa question, à montrer, puis le résultat. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = OtherApp.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_APP) } ?: return
        val apps = (context.applicationContext as XFilesApplication).container.otherApps
        val request = intent.getIntExtra(EXTRA_REQUEST, 0)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            val shown = question != null && runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (!shown) apps.onAnswer(app, request, cancelled = false, UpdateException.Reason.REFUSED)
            return
        }
        apps.onAnswer(app, request, cancelled = status == PackageInstaller.STATUS_FAILURE_ABORTED, problem(status))
    }

    private fun problem(status: Int): UpdateException.Reason? = when (status) {
        PackageInstaller.STATUS_SUCCESS -> null
        PackageInstaller.STATUS_FAILURE_CONFLICT -> UpdateException.Reason.CONFLICT
        PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateException.Reason.NO_SPACE
        else -> UpdateException.Reason.REFUSED
    }

    companion object {
        const val EXTRA_APP = "io.github.thomaszimmer13.xfiles.APP"
        const val EXTRA_REQUEST = "io.github.thomaszimmer13.xfiles.REQUEST"
    }
}
