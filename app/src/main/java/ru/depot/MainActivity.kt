package ru.depot

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*
import ru.depot.data.DepotRepository
import ru.depot.data.ReleaseUpdates
import ru.depot.ui.DepotScreen
import ru.depot.ui.DepotViewModel

internal const val showReleaseUpdateAction = "ru.depot.SHOW_RELEASE_UPDATE"

class MainActivity : ComponentActivity() {
    private lateinit var model: DepotViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model = ViewModelProvider(this)[DepotViewModel::class.java]
        if (savedInstanceState == null && intent.action == showReleaseUpdateAction) model.showReleaseUpdate()
        setContent {
            DepotScreen(model) { dark ->
                val bars = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == showReleaseUpdateAction) model.showReleaseUpdate()
    }

    override fun onStart() {
        super.onStart()
        model.onForeground()
    }
}

class DepotApp : Application() {
    val repository by lazy { DepotRepository(this) }
    internal val releaseUpdates by lazy { ReleaseUpdates(this) }

    override fun onCreate() {
        super.onCreate()
        val scheduler = getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(RefreshService.PERIODIC) == null) {
            scheduler.schedule(RefreshService.request(this, RefreshService.PERIODIC)
                .setPersisted(true).setPeriodic(60 * 60_000L).build())
        }
    }

    fun scheduleSync() {
        getSystemService(JobScheduler::class.java).schedule(
            RefreshService.request(this, RefreshService.SYNC).setMinimumLatency(5000).build()
        )
    }
}

class RefreshService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        jobs[params.jobId]?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val depot = application as DepotApp
            val repo = depot.repository
            val retry = try {
                supervisorScope {
                    if (params.jobId == PERIODIC) {
                        launch { attempt { repo.refresh(false, params.network) } }
                        launch { attempt { depot.releaseUpdates.check(network = params.network) } }
                    }
                    !attempt { repo.sync(params.network) }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            }
            jobs.remove(params.jobId)
            jobFinished(params, retry && params.jobId == SYNC)
        }
        jobs[params.jobId] = job
        job.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun attempt(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        false
    }

    companion object {
        const val PERIODIC = 101
        const val SYNC = 102

        fun request(context: Context, id: Int): JobInfo.Builder =
            JobInfo.Builder(id, ComponentName(context, RefreshService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
    }
}
