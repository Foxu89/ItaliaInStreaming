package it.dogior.hadEnough

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** File singoli (mp4, mkv...): scaricati direttamente, senza FFmpeg. */
object DirectDownload {
    fun run(job: Downloads.Job, dir: File): File {
        val link = job.link
        val headers = link.getAllHeaders()
        val client = app.baseClient.newBuilder()
            .cache(null)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        val request = Request.Builder().url(link.url).apply {
            headers.forEach { (name, value) -> header(name, value) }
            if (headers.keys.none { it.equals("user-agent", ignoreCase = true) }) header("User-Agent", USER_AGENT)
        }.build()

        val out = File(dir, "${job.id}.${extensionOf(link.url)}").apply { delete() }
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Server: HTTP ${response.code}")
                val body = response.body ?: throw IOException("Risposta vuota")
                val total = body.contentLength()
                var done = 0L
                body.byteStream().use { input ->
                    out.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (job.cancelled) throw JobCancelled()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (total > 0) Downloads.report(job, (done * 100 / total).toInt().coerceAtMost(99))
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            out.delete()
            throw t
        }
        return out
    }

    private fun extensionOf(url: String): String {
        val extension = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return if (extension in setOf("mp4", "mkv", "webm", "mov", "avi", "ts")) extension else "mp4"
    }
}
