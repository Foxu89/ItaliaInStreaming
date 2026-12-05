package it.dogior.hadEnough

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class JobCancelled : Exception()

/** Coda dei download: uno alla volta, in ordine di richiesta. */
object Downloads {
    enum class State { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

    class Job(val id: Int, val title: String, val link: ExtractorLink) {
        @Volatile var state = State.QUEUED
        @Volatile var percent = -1
        @Volatile var detail: String? = null
        @Volatile var cancelled = false
        @Volatile var savedUri: android.net.Uri? = null

        val isActive get() = state == State.QUEUED || state == State.RUNNING
    }

    val jobs = CopyOnWriteArrayList<Job>()

    private val counter = AtomicInteger()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "downloader-worker").apply { isDaemon = true } }
    private lateinit var appContext: Context

    fun enqueue(context: Context, title: String, link: ExtractorLink) {
        appContext = context.applicationContext
        Notifier.init(appContext)

        val job = Job(counter.incrementAndGet(), title, link)
        jobs += job
        Notifier.update(job)
        toast("Download aggiunto: $title")
        worker.execute { run(job) }
    }

    fun cancel(job: Job) {
        if (!job.isActive) return
        job.cancelled = true
        when (job.state) {
            State.RUNNING -> NativeFfmpeg.cancel()
            State.QUEUED -> finish(job, State.CANCELLED, null)
            else -> Unit
        }
    }

    fun clearFinished() {
        jobs.filter { !it.isActive }.forEach { jobs.remove(it); Notifier.dismiss(it) }
    }

    fun report(job: Job, percent: Int) {
        if (percent == job.percent) return
        job.percent = percent
        Notifier.update(job)
    }

    private fun run(job: Job) {
        if (job.cancelled) return finish(job, State.CANCELLED, null)

        job.state = State.RUNNING
        Notifier.update(job)
        val wakeLock = acquireWakeLock()
        val dir = File(appContext.cacheDir, "downloader").apply { mkdirs() }
        var file: File? = null
        try {
            file = if (isHls(job.link)) {
                NativeFfmpeg.prepare(appContext)
                HlsDownload.run(job, dir, Settings.allAudio(appContext))
            } else {
                DirectDownload.run(job, dir)
            }
            val saved = MediaSaver.save(appContext, file, job.title)
            job.savedUri = saved
            finish(job, State.DONE, null)
        } catch (e: JobCancelled) {
            finish(job, State.CANCELLED, null)
        } catch (t: Throwable) {
            finish(job, if (job.cancelled) State.CANCELLED else State.FAILED, t.message ?: t.javaClass.simpleName)
        } finally {
            file?.delete()
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }
    }

    private fun finish(job: Job, state: State, detail: String?) {
        job.detail = detail
        if (state == State.DONE) job.percent = 100
        job.state = state
        Notifier.update(job)
    }

    private fun isHls(link: ExtractorLink) =
        link.type == ExtractorLinkType.M3U8 || link.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    private fun acquireWakeLock(): PowerManager.WakeLock? = try {
        val power = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "downloader:job").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    } catch (t: Throwable) {
        null
    }

    fun toast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }
}
