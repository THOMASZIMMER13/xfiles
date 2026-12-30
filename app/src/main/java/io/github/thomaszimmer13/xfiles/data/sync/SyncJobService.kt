package io.github.thomaszimmer13.xfiles.data.sync

import android.app.job.JobParameters
import android.app.job.JobService
import io.github.thomaszimmer13.xfiles.XFilesApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lance les tâches à leur heure. Android accorde une dizaine de minutes : au-delà, ou si le Wi-Fi disparaît, la tâche
 * s'arrête proprement et reprend plus tard, là où elle en était.
 */
class SyncJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val waiting = HashMap<Int, Job>()
    private val sync get() = (application as XFilesApplication).container.sync

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId - SyncManager.JOB_BASE
        val task = sync.store.get(id)
        if (task == null || task.paused || task.every == SyncEvery.MANUAL) return false
        // Déjà lancée à la main : ce passage-là suffit.
        if (!sync.run(id, manual = false)) return false
        waiting[params.jobId] = scope.launch {
            while (sync.isActive(id)) delay(500)
            waiting.remove(params.jobId)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        waiting.remove(params.jobId)?.cancel()
        sync.stop(params.jobId - SyncManager.JOB_BASE)
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
