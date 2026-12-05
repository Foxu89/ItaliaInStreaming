package it.dogior.hadEnough

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/** Scarica una playlist HLS con FFmpeg, copiando i flussi senza ricodificarli. */
object HlsDownload {
    private class Container(val extension: String, val muxer: String)

    // Se un codec non entra nell'MP4 si riprova in MKV, che accetta quasi tutto.
    private val containers = listOf(Container("mp4", "mp4"), Container("mkv", "matroska"))

    fun run(job: Downloads.Job, dir: File, allAudio: Boolean): File {
        val link = job.link
        val plan = runBlocking { HlsPlanner.plan(link, allAudio) }
        val client = app.baseClient.newBuilder()
            .cache(null)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        LocalProxy(client, link.getAllHeaders()).use { proxy ->
            var lastError = ""
            for (container in containers) {
                val out = File(dir, "${job.id}.${container.extension}").apply { delete() }
                val progress = File(dir, "${job.id}.progress").apply { delete() }

                val result = watchProgress(progress, plan.seconds, job) {
                    NativeFfmpeg.execute(arguments(plan, proxy, container, progress, out))
                }
                progress.delete()

                if (job.cancelled) {
                    out.delete()
                    throw JobCancelled()
                }
                if (result.code == 0 && out.length() > 0) return out
                out.delete()
                lastError = result.log
            }
            throw IOException("FFmpeg ha fallito: $lastError")
        }
    }

    private fun arguments(
        plan: HlsPlanner.Plan,
        proxy: LocalProxy,
        container: Container,
        progress: File,
        out: File,
    ): List<String> {
        val args = mutableListOf(
            "-y", "-hide_banner", "-nostdin", "-loglevel", "warning",
            "-nostats", "-progress", progress.path,
        )
        val urls = listOf(plan.video) + plan.audio.map { it.url }
        for (url in urls) {
            args += listOf(
                "-allowed_extensions", "ALL",
                "-protocol_whitelist", "file,http,tcp,crypto,data",
                "-i", proxy.urlFor(url),
            )
        }

        args += listOf("-map", "0:v?", "-map", "0:a?")
        for (index in plan.audio.indices) args += listOf("-map", "${index + 1}:a:0")
        args += listOf("-c", "copy")

        plan.audio.forEachIndexed { index, track ->
            iso3(track.language)?.let { args += listOf("-metadata:s:a:$index", "language=$it") }
            track.name?.let { args += listOf("-metadata:s:a:$index", "title=$it") }
        }

        args += listOf("-f", container.muxer, out.path)
        return args
    }

    private fun iso3(language: String?): String? {
        if (language.isNullOrBlank()) return null
        return try {
            Locale.forLanguageTag(language).isO3Language.takeIf { it.length == 3 }
        } catch (e: Exception) {
            null
        }
    }

    /** Legge `out_time_us` dal file di progresso di FFmpeg e lo trasforma in percentuale. */
    private fun <T> watchProgress(file: File, totalSeconds: Double, job: Downloads.Job, block: () -> T): T {
        val running = AtomicBoolean(true)
        val watcher = Thread {
            while (running.get()) {
                val seconds = readSeconds(file)
                if (seconds != null && totalSeconds > 0) {
                    Downloads.report(job, min(99.0, seconds / totalSeconds * 100).toInt())
                }
                try {
                    Thread.sleep(1000)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            return block()
        } finally {
            running.set(false)
            watcher.interrupt()
        }
    }

    private fun readSeconds(file: File): Double? = try {
        if (!file.exists()) null else RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val start = maxOf(0L, length - 2048)
            val buffer = ByteArray((length - start).toInt())
            raf.seek(start)
            raf.readFully(buffer)
            String(buffer).lineSequence()
                .lastOrNull { it.startsWith("out_time_us=") }
                ?.substringAfter('=')?.trim()?.toLongOrNull()
                ?.let { it / 1_000_000.0 }
        }
    } catch (e: Exception) {
        null
    }
}
