package it.dogior.hadEnough

import android.content.Context
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.actions.VideoClickAction
import com.lagradost.cloudstream3.ui.result.LinkLoadingResult
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.txt

/** Voce "Scarica" nel menu delle azioni di un episodio o film. */
object DownloadAction : VideoClickAction() {
    override val name = txt("Scarica (Downloader)")

    override val oneSource = true

    override val sourceTypes = setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8)

    override fun shouldShow(context: Context?, video: ResultEpisode?) = true

    override suspend fun runAction(
        context: Context?,
        video: ResultEpisode,
        result: LinkLoadingResult,
        index: Int?,
    ) {
        val link = result.links.getOrNull(index ?: return) ?: return
        val appContext = context?.applicationContext ?: return
        Downloads.enqueue(appContext, titleOf(video), link)
    }

    private fun titleOf(video: ResultEpisode): String {
        val isMovie = video.tvType == TvType.Movie || video.tvType == TvType.AnimeMovie
        val numbering = when {
            isMovie || video.episode <= 0 -> ""
            video.season != null -> " S%02dE%02d".format(video.season, video.episode)
            else -> " E%02d".format(video.episode)
        }
        val episodeName = video.name?.takeIf { it.isNotBlank() && !isMovie }?.let { " - $it" }.orEmpty()
        return video.headerName + numbering + episodeName
    }
}
