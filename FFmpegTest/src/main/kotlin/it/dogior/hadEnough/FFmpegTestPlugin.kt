package it.dogior.hadEnough

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FFmpegTestPlugin : Plugin() {
    override fun load(context: Context) {
        openSettings = { ctx ->
            Toast.makeText(ctx, "Test FFmpeg in corso...", Toast.LENGTH_SHORT).show()
            Thread {
                val report = try {
                    FFmpegProbe.run(ctx, resources)
                } catch (t: Throwable) {
                    "ERRORE IMPREVISTO\n${t.stackTraceToString().take(2000)}"
                }
                Handler(Looper.getMainLooper()).post {
                    AlertDialog.Builder(ctx)
                        .setTitle("Test FFmpeg")
                        .setMessage(report)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }.start()
        }
    }
}
