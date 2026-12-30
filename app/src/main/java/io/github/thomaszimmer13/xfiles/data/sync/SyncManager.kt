package io.github.thomaszimmer13.xfiles.data.sync

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.media.MediaScannerConnection
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.thomaszimmer13.xfiles.AppContainer
import io.github.thomaszimmer13.xfiles.MainActivity
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.ui.remote.transferErrorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Sauvegardes et synchronisations : lancées à la main ou par Android ([SyncJobService]), elles passent toutes par la
 * file d'attente commune. Une tâche lancée toute seule ne dit rien, sauf si elle échoue.
 */
class SyncManager(private val app: Application, private val container: AppContainer) {
    val store = SyncStore(File(app.filesDir, "synchronisation"))
    private val engine by lazy { SyncEngine(container.remote, container.transfer, container.trash, File(app.cacheDir, "comparaisons"), ::versionName) }

    private val _running = MutableStateFlow<Int?>(null)

    /** Tâche en cours. */
    val running: StateFlow<Int?> = _running.asStateFlow()

    /** Tâche qui vient d'être enregistrée : la liste y pose le focus. */
    var justSaved: Int? = null

    private fun key(id: Int) = listOf("synchronisation", id)

    /** « Rapport (autre version du 30-12-2026).pdf ». */
    private fun versionName(name: String): String {
        val stem = name.substringBeforeLast('.', name).ifEmpty { name }
        return app.getString(R.string.sync_other_version, stem, LocalDate.now().format(DateTimeFormatter.ofPattern("dd-MM-yyyy"))) + name.removePrefix(stem)
    }

    /**
     * Lance la tâche [id], ou la met en attente.
     * @param manual demandée par l'utilisateur : début et bilan sont annoncés.
     * @param allowDeletes accord donné pour des suppressions nombreuses.
     * @return faux si elle est déjà en cours ou en attente.
     */
    fun run(id: Int, manual: Boolean, allowDeletes: Boolean = false): Boolean {
        val asked = store.get(id) ?: return false
        var cloud = false
        fun describe(e: Throwable) = if (e is SyncRefused) {
            app.getString(if (e.reason == SyncRefused.Reason.LOCAL_MISSING) R.string.sync_local_missing else R.string.sync_remote_missing)
        } else {
            transferErrorText(app, container, e, cloud, asked.name)
        }
        return container.transfers.launchRemote(
            app.getString(R.string.sync_started, asked.name),
            onError = { "${asked.name} : ${describe(it)}" },
            owners = setOf(asked.serverId),
            key = key(id),
            quiet = !manual,
        ) { report ->
            // Relue maintenant : elle a pu changer pendant l'attente.
            val task = store.get(id) ?: return@launchRemote null
            _running.value = id
            try {
                if (container.servers.servers.value.isEmpty()) container.servers.load()
                val server = container.servers.get(task.serverId) ?: throw RemoteException(RemoteException.Reason.NOT_FOUND, "serveur")
                cloud = server.protocol.cloud
                val done = withContext(Dispatchers.IO) { engine.run(task, server, store.manifest(id), allowDeletes, report) }
                if (done.touched.isNotEmpty()) MediaScannerConnection.scanFile(app, done.touched.toTypedArray(), null, null)
                val message = message(done)
                finish(task, SyncResult(System.currentTimeMillis(), done.failed == 0, message, if (done.failed == 0) 0 else (task.last?.failures ?: 0) + 1, done.held), manual, away = false)
                if (manual) "${task.name} : $message" else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val failure = SyncResult(System.currentTimeMillis(), false, describe(e), (task.last?.failures ?: 0) + 1, task.last?.held ?: 0)
                finish(task, failure, manual, away = e is RemoteException && e.reason == RemoteException.Reason.UNREACHABLE)
                if (manual) throw e
                null
            } finally {
                _running.update { null }
            }
        }
    }

    private fun finish(task: SyncTask, result: SyncResult, manual: Boolean, away: Boolean) {
        store.setResult(task.id, result)
        if (manual) return
        // Une fois par panne, pas à chaque essai ; serveur injoignable (on n'est pas chez soi) : au troisième échec.
        val failing = !result.ok && result.failures == if (away) AWAY_FAILURES else 1
        val waiting = result.held > 0 && result.held != task.last?.held
        if (failing || waiting) notify(task, result.message)
    }

    /** Vrai si la tâche [id] est en cours ou en attente. */
    fun isActive(id: Int) = container.transfers.holds(key(id))

    /** Android arrête la tâche (temps écoulé, Wi-Fi perdu) : elle reprendra plus tard où elle en était. */
    fun stop(id: Int) = container.transfers.stopQuietly(key(id))

    private fun message(r: SyncReport): String {
        fun plural(id: Int, n: Int) = if (n == 0) null else app.resources.getQuantityString(id, n, n)
        if (r.changedNothing) return app.getString(R.string.sync_nothing)
        val moved = listOfNotNull(plural(R.plurals.sync_uploaded, r.uploaded), plural(R.plurals.sync_downloaded, r.downloaded), plural(R.plurals.sync_deleted, r.deleted))
        val example = r.example?.substringAfterLast('/').orEmpty()
        fun of(id: Int, n: Int) = if (n == 0) null else app.resources.getQuantityString(id, n, n, example)
        return listOfNotNull(
            moved.joinToString(", ").ifEmpty { null }?.let { "$it." },
            plural(R.plurals.sync_conflicts, r.conflicts),
            of(R.plurals.sync_failures, r.failed),
            of(R.plurals.sync_collisions, r.collisions),
            plural(R.plurals.sync_held, r.held),
        ).joinToString(" ")
    }

    // --- Tâches et horaires ---

    fun save(task: SyncTask) {
        val old = store.get(task.id)
        store.save(task)
        justSaved = task.id
        if (old == null || schedule(old) != schedule(task)) reschedule(task)
    }

    fun delete(id: Int) {
        container.transfers.stopQuietly(key(id))
        jobs.cancel(JOB_BASE + id)
        store.delete(id)
    }

    fun forgetServer(serverId: String) = store.tasks.value.filter { it.serverId == serverId }.forEach { delete(it.id) }

    private val jobs by lazy { app.getSystemService(JobScheduler::class.java) }

    private fun schedule(t: SyncTask) = listOf(if (t.paused) SyncEvery.MANUAL else t.every, t.wifiOnly, t.chargingOnly)

    private fun reschedule(task: SyncTask) {
        jobs.cancel(JOB_BASE + task.id)
        if (task.every == SyncEvery.MANUAL || task.paused) return
        jobs.schedule(
            JobInfo.Builder(JOB_BASE + task.id, ComponentName(app, SyncJobService::class.java))
                .setPeriodic(task.every.hours * 3_600_000L)
                .setRequiredNetworkType(if (task.wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setRequiresCharging(task.chargingOnly)
                .setPersisted(true)
                .build(),
        )
    }

    /** Au démarrage : Android a pu perdre des horaires (« Forcer l'arrêt »), ou en garder d'une tâche supprimée. */
    fun checkSchedules() {
        val planned = jobs.allPendingJobs.map { it.id }.filter { it >= JOB_BASE }.toSet()
        val wanted = store.tasks.value.filter { it.every != SyncEvery.MANUAL && !it.paused }
        (planned - wanted.map { JOB_BASE + it.id }.toSet()).forEach(jobs::cancel)
        wanted.filter { JOB_BASE + it.id !in planned }.forEach(::reschedule)
    }

    private fun notify(task: SyncTask, message: String) {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, app.getString(R.string.sync_title), NotificationManager.IMPORTANCE_DEFAULT))
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            CHANNEL_ID, task.id,
            NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_server)
                .setContentTitle(task.name)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        const val JOB_BASE = 7_000
        private const val AWAY_FAILURES = 3
        private const val CHANNEL_ID = "synchronisation"
    }
}
