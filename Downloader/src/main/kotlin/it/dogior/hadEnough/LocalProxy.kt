package it.dogior.hadEnough

import android.util.Base64
import com.lagradost.cloudstream3.USER_AGENT
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Piccolo server HTTP su 127.0.0.1. FFmpeg (compilato senza TLS) legge da qui e noi andiamo su https
 * con OkHttp: così valgono DNS di CloudStream, header e referer del link. Scarica in anticipo i
 * segmenti successivi in parallelo, perché FFmpeg li chiederebbe uno alla volta.
 */
class LocalProxy(
    private val client: OkHttpClient,
    private val headers: Map<String, String>,
) : Closeable {
    private class Prefetched(val bytes: ByteArray, val contentType: String?)

    private val token = UUID.randomUUID().toString().replace("-", "")
    private val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    private val connections: ExecutorService = Executors.newCachedThreadPool(::daemon)
    private val prefetcher: ExecutorService = Executors.newFixedThreadPool(PREFETCH_THREADS, ::daemon)
    private val following = ConcurrentHashMap<String, List<String>>()
    private val prefetched = ConcurrentHashMap<String, Future<Prefetched?>>()

    @Volatile
    private var closed = false

    init {
        connections.execute { acceptLoop() }
    }

    fun urlFor(upstream: String): String {
        val encoded = Base64.encodeToString(upstream.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "http://127.0.0.1:${server.localPort}/$token/$encoded${extensionOf(upstream)}"
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        prefetched.values.forEach { it.cancel(true) }
        prefetched.clear()
        connections.shutdownNow()
        prefetcher.shutdownNow()
    }

    private fun acceptLoop() {
        while (!closed) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                return
            }
            try {
                connections.execute { handle(socket) }
            } catch (e: Exception) {
                runCatching { socket.close() }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use {
            try {
                socket.soTimeout = REQUEST_TIMEOUT_MS
                val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestLine = input.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                var range: String? = null
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("range:", ignoreCase = true)) range = line.substringAfter(':').trim()
                }

                val out = socket.getOutputStream().buffered()
                val segments = parts[1].trimStart('/').split('/')
                if (segments.size < 2 || segments[0] != token) {
                    respond(out, 403, "Forbidden", null, ByteArray(0))
                    return
                }
                val upstream = try {
                    String(Base64.decode(segments[1].substringBefore('.'), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
                } catch (e: IllegalArgumentException) {
                    respond(out, 400, "Bad Request", null, ByteArray(0))
                    return
                }
                serve(parts[0], upstream, range, out)
                out.flush()
            } catch (e: IOException) {
                // FFmpeg ha chiuso la connessione: normale a fine download o in caso di annullamento
            }
        }
    }

    private fun serve(method: String, upstream: String, range: String?, out: OutputStream) {
        if (range == null && method == "GET") {
            val cached = take(upstream)
            if (cached != null) {
                prefetchAfter(upstream)
                respond(out, 200, "OK", cached.contentType, cached.bytes)
                return
            }
        }

        val response = open(upstream, range, method == "HEAD")
        if (response == null) {
            respond(out, 502, "Bad Gateway", null, ByteArray(0))
            return
        }

        response.use { r ->
            val type = r.header("Content-Type")
            val isPlaylist = r.isSuccessful && method == "GET" && range == null && looksLikePlaylist(upstream, type)
            if (isPlaylist) {
                val text = r.body?.string().orEmpty()
                if (text.trimStart().startsWith("#EXTM3U")) {
                    val rewritten = rewritePlaylist(text, r.request.url.toString())
                    respond(out, 200, "OK", type ?: "application/vnd.apple.mpegurl", rewritten.toByteArray())
                } else {
                    respond(out, 200, "OK", type, text.toByteArray())
                }
                return
            }

            if (range == null) prefetchAfter(upstream)
            val head = StringBuilder("HTTP/1.1 ${r.code} ${r.message.ifBlank { "OK" }}\r\n")
            for (name in FORWARDED_HEADERS) r.header(name)?.let { head.append("$name: $it\r\n") }
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            if (method == "HEAD") return
            r.body?.byteStream()?.use { it.copyTo(out, BUFFER_SIZE) }
        }
    }

    private fun respond(out: OutputStream, code: Int, message: String, type: String?, body: ByteArray) {
        val head = StringBuilder("HTTP/1.1 $code $message\r\n")
        if (type != null) head.append("Content-Type: $type\r\n")
        head.append("Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(body)
    }

    private fun open(url: String, range: String?, head: Boolean): Response? {
        val request = try {
            Request.Builder().url(url).apply {
                headers.forEach { (name, value) -> header(name, value) }
                if (headers.keys.none { it.equals("user-agent", ignoreCase = true) }) header("User-Agent", USER_AGENT)
                if (range != null) header("Range", range)
                if (head) head()
            }.build()
        } catch (e: IllegalArgumentException) {
            return null
        }

        for (attempt in 0 until RETRIES) {
            if (closed) return null
            try {
                val response = client.newCall(request).execute()
                if (response.code < 500 || attempt == RETRIES - 1) return response
                response.close()
            } catch (e: IOException) {
                if (attempt == RETRIES - 1) return null
            }
            try {
                Thread.sleep(RETRY_DELAY_MS * (attempt + 1))
            } catch (e: InterruptedException) {
                return null
            }
        }
        return null
    }

    private fun take(url: String): Prefetched? {
        val future = prefetched.remove(url) ?: return null
        return try {
            future.get(PREFETCH_WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            future.cancel(true)
            null
        }
    }

    private fun prefetchAfter(url: String) {
        following[url]?.forEach { next ->
            if (!prefetched.containsKey(next)) {
                val future = prefetcher.submit(Callable { download(next) })
                if (prefetched.putIfAbsent(next, future) != null) future.cancel(true)
            }
        }
    }

    private fun download(url: String): Prefetched? {
        val response = open(url, null, false) ?: return null
        return response.use { r ->
            val length = r.body?.contentLength() ?: -1L
            if (!r.isSuccessful || length > MAX_PREFETCH_BYTES) return@use null
            val bytes = r.body?.bytes() ?: return@use null
            if (bytes.size > MAX_PREFETCH_BYTES) null else Prefetched(bytes, r.header("Content-Type"))
        }
    }

    /** Riscrive ogni URL della playlist perché passi dal proxy, e ricorda l'ordine dei segmenti. */
    internal fun rewritePlaylist(text: String, base: String): String {
        val segmentUrls = mutableListOf<String>()
        val hasByteRanges = text.contains("#EXT-X-BYTERANGE")

        val rewritten = text.lineSequence().joinToString("\n") { rawLine ->
            val line = rawLine.trim()
            when {
                line.isEmpty() -> line
                line.startsWith("#") -> URI_ATTRIBUTE.replace(line) { match ->
                    val reference = match.groupValues[1]
                    if (reference.startsWith("data:")) match.value else "URI=\"${urlFor(resolveUrl(base, reference))}\""
                }
                else -> {
                    val absolute = resolveUrl(base, line)
                    segmentUrls += absolute
                    urlFor(absolute)
                }
            }
        }

        if (!hasByteRanges) {
            segmentUrls.forEachIndexed { index, url ->
                following[url] = segmentUrls.subList(index + 1, minOf(segmentUrls.size, index + 1 + PREFETCH_AHEAD))
            }
        }
        return rewritten
    }

    private fun daemon(runnable: Runnable) = Thread(runnable, "downloader-proxy").apply { isDaemon = true }

    private companion object {
        const val PREFETCH_THREADS = 6
        const val PREFETCH_AHEAD = 8
        const val PREFETCH_WAIT_SECONDS = 90L
        const val MAX_PREFETCH_BYTES = 24L * 1024 * 1024
        const val REQUEST_TIMEOUT_MS = 30_000
        const val BUFFER_SIZE = 64 * 1024
        const val RETRIES = 4
        const val RETRY_DELAY_MS = 600L
        val URI_ATTRIBUTE = Regex("""URI="([^"]*)"""")
        val FORWARDED_HEADERS = listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")
    }
}

internal fun resolveUrl(base: String, reference: String): String {
    if (reference.startsWith("http://") || reference.startsWith("https://")) return reference
    return try {
        URI(base).resolve(reference).toString()
    } catch (e: Exception) {
        if (reference.startsWith("/")) {
            val root = Regex("^(https?://[^/]+)").find(base)?.value.orEmpty()
            root + reference
        } else {
            base.substringBefore('?').substringBeforeLast('/') + "/" + reference
        }
    }
}

private fun looksLikePlaylist(url: String, contentType: String?): Boolean =
    url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
        contentType?.contains("mpegurl", ignoreCase = true) == true

private fun extensionOf(url: String): String {
    val extension = try {
        URI(url).path.orEmpty().substringAfterLast('/').substringAfterLast('.', "")
    } catch (e: Exception) {
        ""
    }
    return if (Regex("[A-Za-z0-9]{1,5}").matches(extension)) ".$extension" else ""
}
