package com.example.streamfetch

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import org.schabi.newpipe.extractor.NewPipe

class App : Application() {
  lateinit var extractorDownloader: OkHttpDownloader
    private set

  override fun onCreate() {
    super.onCreate()
    extractorDownloader = OkHttpDownloader(this)
    NewPipe.init(extractorDownloader)
    DownloadManager.init(this)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        DownloadService.CHANNEL_ID,
        getString(R.string.channel_name),
        NotificationManager.IMPORTANCE_LOW
      ).apply { description = getString(R.string.channel_desc) }
      getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
  }
}
