package it.dogior.hadEnough

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build

/** Una notifica per download, con il pulsante Annulla. */
object Notifier {
    private const val CHANNEL = "downloader_plugin"
    private const val ACTION_CANCEL = "it.dogior.hadEnough.downloader.CANCEL"
    private const val EXTRA_ID = "job"
    private const val ID_BASE = 7000

    private var context: Context? = null
    private val lastShown = HashMap<Int, String>()

    @Synchronized
    fun init(appContext: Context) {
        if (context != null) return
        context = appContext

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL, "Download", NotificationManager.IMPORTANCE_LOW)
            manager(appContext).createNotificationChannel(channel)
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val id = intent?.getIntExtra(EXTRA_ID, -1) ?: return
                Downloads.jobs.firstOrNull { it.id == id }?.let(Downloads::cancel)
            }
        }
        val filter = IntentFilter(ACTION_CANCEL)
        if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else appContext.registerReceiver(receiver, filter)
    }

    fun update(job: Downloads.Job) {
        val ctx = context ?: return
        val key = "${job.state}/${job.percent}/${job.detail}"
        synchronized(lastShown) {
            if (lastShown[job.id] == key) return
            lastShown[job.id] = key
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(ctx, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(ctx)

        builder.setContentTitle(job.title).setOnlyAlertOnce(true)

        when (job.state) {
            Downloads.State.QUEUED -> builder
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentText("In coda")
                .setOngoing(true)
                .addAction(cancelAction(ctx, job))

            Downloads.State.RUNNING -> builder
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentText(if (job.percent >= 0) "${job.percent}%" else "Download in corso")
                .setProgress(100, job.percent.coerceAtLeast(0), job.percent < 0)
                .setOngoing(true)
                .addAction(cancelAction(ctx, job))

            Downloads.State.DONE -> {
                builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentText("Completato (Download/CloudStream)")
                    .setAutoCancel(true)
                job.savedUri?.let { uri ->
                    val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    builder.setContentIntent(PendingIntent.getActivity(ctx, job.id, open, PendingIntent.FLAG_IMMUTABLE))
                }
            }

            Downloads.State.FAILED -> builder
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentText("Errore: ${job.detail.orEmpty().take(200)}")
                .setStyle(Notification.BigTextStyle().bigText(job.detail.orEmpty()))
                .setAutoCancel(true)

            Downloads.State.CANCELLED -> builder
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentText("Annullato")
                .setAutoCancel(true)
        }

        try {
            manager(ctx).notify(ID_BASE + job.id, builder.build())
        } catch (e: SecurityException) {
            // permesso notifiche negato: il download continua comunque
        }
    }

    fun dismiss(job: Downloads.Job) {
        val ctx = context ?: return
        manager(ctx).cancel(ID_BASE + job.id)
        synchronized(lastShown) { lastShown.remove(job.id) }
    }

    private fun cancelAction(ctx: Context, job: Downloads.Job): Notification.Action {
        val intent = Intent(ACTION_CANCEL).setPackage(ctx.packageName).putExtra(EXTRA_ID, job.id)
        val pending = PendingIntent.getBroadcast(ctx, job.id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(0, "Annulla", pending).build()
    }

    private fun manager(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
}
