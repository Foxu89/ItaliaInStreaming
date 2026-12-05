package it.dogior.hadEnough

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class DownloaderPlugin : Plugin() {
    override fun load(context: Context) {
        NativeFfmpeg.resources = resources
        registerVideoClickAction(DownloadAction)
        openSettings = { ctx -> Settings.showMenu(ctx) }
    }
}
