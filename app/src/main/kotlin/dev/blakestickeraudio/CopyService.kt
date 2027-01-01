package dev.blakestickeraudio

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Brings the automatic copy up to date once the user leaves the app. Android runs it, so it gets to the end even if the
 * app is closed meanwhile.
 */
class CopyService : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = graph.scope.launch {
            val again = try {
                graph.automaticCopy.update()
                false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Something changed while it was being copied, for instance. The previous copy is still there.
                true
            }
            jobFinished(params, again)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private const val ID = 1

        /** Leaves it for a little later: the user may only have gone to look at something. */
        fun schedule(context: Context) {
            val job = JobInfo.Builder(ID, ComponentName(context, CopyService::class.java)).setMinimumLatency(3_000).setOverrideDeadline(30_000)
            context.getSystemService(JobScheduler::class.java).schedule(job.build())
        }
    }
}
