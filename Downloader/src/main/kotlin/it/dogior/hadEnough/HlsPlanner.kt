package it.dogior.hadEnough

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlin.math.abs

/** Decide quali playlist passare a FFmpeg: una per il video e, se serve, una per ogni traccia audio. */
object HlsPlanner {
    class Track(val url: String, val language: String?, val name: String?)
    class Plan(val video: String, val audio: List<Track>, val seconds: Double)

    internal class Variant(val uri: String, val bandwidth: Long, val height: Int, val audioGroup: String?)
    internal class Media(val group: String?, val uri: String?, val language: String?, val name: String?, val isDefault: Boolean)
    internal class Master(val variants: List<Variant>, val audio: List<Media>)

    private val ATTRIBUTES = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
    private const val MAX_AUDIO_TRACKS = 8

    suspend fun plan(link: ExtractorLink, allAudio: Boolean): Plan {
        val headers = link.getAllHeaders()
        val text = fetch(link.url, headers)
        if (!text.contains("#EXT-X-STREAM-INF")) {
            return Plan(link.url, emptyList(), totalSeconds(text))
        }

        val master = parseMaster(text)
        val variant = chooseVariant(master.variants, link.quality)
            ?: throw IllegalStateException("Nessuna variante video nella playlist")
        val videoUrl = resolveUrl(link.url, variant.uri)
        val audio = chooseAudio(master.audio, variant.audioGroup, allAudio).map {
            Track(resolveUrl(link.url, checkNotNull(it.uri)), it.language, it.name)
        }
        val seconds = runCatching { totalSeconds(fetch(videoUrl, headers)) }.getOrDefault(0.0)
        return Plan(videoUrl, audio, seconds)
    }

    private suspend fun fetch(url: String, headers: Map<String, String>): String {
        val response = app.get(url, headers = headers)
        check(response.isSuccessful) { "Playlist non scaricabile (HTTP ${response.code})" }
        return response.text
    }

    internal fun parseMaster(text: String): Master {
        val variants = mutableListOf<Variant>()
        val audio = mutableListOf<Media>()
        var pending: Map<String, String>? = null

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> pending = attributes(line)

                line.startsWith("#EXT-X-MEDIA:") -> {
                    val a = attributes(line)
                    if (a["TYPE"] == "AUDIO") {
                        audio += Media(
                            group = a["GROUP-ID"],
                            uri = a["URI"],
                            language = a["LANGUAGE"],
                            name = a["NAME"],
                            isDefault = a["DEFAULT"] == "YES",
                        )
                    }
                }

                line.isEmpty() || line.startsWith("#") -> Unit

                else -> {
                    val a = pending ?: continue
                    variants += Variant(
                        uri = line,
                        bandwidth = a["BANDWIDTH"]?.toLongOrNull() ?: 0L,
                        height = a["RESOLUTION"]?.substringAfter('x', "")?.toIntOrNull() ?: 0,
                        audioGroup = a["AUDIO"],
                    )
                    pending = null
                }
            }
        }
        return Master(variants, audio)
    }

    internal fun chooseVariant(variants: List<Variant>, wantedQuality: Int): Variant? {
        if (variants.isEmpty()) return null
        val canMatchHeight = wantedQuality > 0 && variants.any { it.height > 0 }
        return if (canMatchHeight) {
            variants.sortedWith(compareBy({ abs(it.height - wantedQuality) }, { -it.bandwidth })).first()
        } else {
            variants.maxByOrNull { it.bandwidth }
        }
    }

    internal fun chooseAudio(media: List<Media>, group: String?, all: Boolean): List<Media> {
        val candidates = media.filter { it.group == group && it.uri != null }
        if (candidates.isEmpty()) return emptyList()
        if (all) return candidates.take(MAX_AUDIO_TRACKS)
        return listOf(candidates.firstOrNull { it.isDefault } ?: candidates.first())
    }

    internal fun totalSeconds(playlist: String): Double =
        playlist.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("#EXTINF:") }
            .sumOf { it.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0 }

    private fun attributes(line: String): Map<String, String> =
        ATTRIBUTES.findAll(line.substringAfter(':')).associate {
            it.groupValues[1] to it.groupValues[2].removeSurrounding("\"")
        }
}
