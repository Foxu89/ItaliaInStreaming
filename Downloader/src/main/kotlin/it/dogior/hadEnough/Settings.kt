package it.dogior.hadEnough

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper

object Settings {
    private const val PREFS = "downloader_plugin"
    private const val ALL_AUDIO = "all_audio"

    fun allAudio(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ALL_AUDIO, false)

    fun setAllAudio(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ALL_AUDIO, value).apply()
    }

    fun showMenu(context: Context) {
        val audioLabel = if (allAudio(context)) "tutte le tracce" else "solo la principale"
        val items = arrayOf(
            "Download (${Downloads.jobs.size})",
            "Tracce audio: $audioLabel (tocca per cambiare)",
            "Verifica FFmpeg",
        )
        AlertDialog.Builder(context)
            .setTitle("Downloader")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showJobs(context)
                    1 -> {
                        setAllAudio(context, !allAudio(context))
                        showMenu(context)
                    }
                    2 -> checkFfmpeg(context)
                }
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun showJobs(context: Context) {
        val jobs = Downloads.jobs.toList()
        if (jobs.isEmpty()) {
            AlertDialog.Builder(context).setTitle("Download").setMessage("Nessun download.")
                .setPositiveButton("OK") { _, _ -> showMenu(context) }.show()
            return
        }
        val labels = jobs.map { job ->
            val status = when (job.state) {
                Downloads.State.QUEUED -> "in coda"
                Downloads.State.RUNNING -> if (job.percent >= 0) "${job.percent}%" else "in corso"
                Downloads.State.DONE -> "completato"
                Downloads.State.FAILED -> "errore: ${job.detail.orEmpty().take(80)}"
                Downloads.State.CANCELLED -> "annullato"
            }
            "${job.title}\n$status"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("Download")
            .setItems(labels) { _, which ->
                val job = jobs[which]
                if (job.isActive) {
                    AlertDialog.Builder(context)
                        .setTitle(job.title)
                        .setMessage("Annullare il download?")
                        .setPositiveButton("Sì") { _, _ -> Downloads.cancel(job) }
                        .setNegativeButton("No", null)
                        .show()
                }
            }
            .setPositiveButton("Pulisci finiti") { _, _ -> Downloads.clearFinished() }
            .setNegativeButton("Indietro") { _, _ -> showMenu(context) }
            .show()
    }

    private fun checkFfmpeg(context: Context) {
        Thread {
            val message = try {
                NativeFfmpeg.prepare(context.applicationContext)
                val result = NativeFfmpeg.execute(listOf("-hide_banner", "-version"))
                if (result.code == 0) "FFmpeg funziona." else "FFmpeg ha risposto con codice ${result.code}.\n${result.log}"
            } catch (t: Throwable) {
                "FFmpeg non disponibile:\n${t.message ?: t.javaClass.simpleName}"
            }
            Handler(Looper.getMainLooper()).post {
                AlertDialog.Builder(context).setTitle("FFmpeg").setMessage(message)
                    .setPositiveButton("OK", null).show()
            }
        }.start()
    }
}
