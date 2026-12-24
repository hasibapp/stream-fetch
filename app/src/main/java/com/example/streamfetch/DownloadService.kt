package com.example.streamfetch

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DownloadService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var collectorJob: Job? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    startForeground(NOTIFICATION_ID, buildNotification())
    if (collectorJob == null) {
      collectorJob = scope.launch {
        DownloadManager.state.collect {
          NotificationManagerCompat.from(this@DownloadService)
            .notify(NOTIFICATION_ID, buildNotification())
        }
      }
    }
    return START_STICKY
  }

  /** Android 15+ dataSync foreground service quota reached: pause jobs cleanly. */
  override fun onTimeout(startId: Int) {
    DownloadManager.pauseAll()
    stopSelf()
  }

  override fun onDestroy() {
    collectorJob?.cancel()
    collectorJob = null
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun buildNotification(): android.app.Notification {
    val items = DownloadManager.state.value
    val active = items.firstOrNull {
      it.status == DownloadItem.Status.DOWNLOADING || it.status == DownloadItem.Status.MUXING
    }
    val title = active?.title ?: getString(R.string.channel_name)
    val text = when {
      active == null -> "প্রস্তুত"
      active.status == DownloadItem.Status.MUXING -> getString(R.string.status_muxing)
      else -> {
        val speed = if (active.speedBps > 0) " • ${VideoExtractor.formatSize(active.speedBps)}/s" else ""
        "${active.progress}%$speed • ${active.label}"
      }
    }
    val intent = Intent(this, DownloadsActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pi = android.app.PendingIntent.getActivity(
      this, 0, intent,
      android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
    )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_stat_download)
      .setContentTitle(title)
      .setContentText(text)
      .setContentIntent(pi)
      .setOnlyAlertOnce(true)
      .setOngoing(true)
      .setCategory(NotificationCompat.CATEGORY_PROGRESS)
      .build()
  }

  companion object {
    const val CHANNEL_ID = "streamfetch_downloads"
    private const val NOTIFICATION_ID = 2026

    fun start(context: Context) {
      val intent = Intent(context, DownloadService::class.java)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, DownloadService::class.java))
    }
  }
}
