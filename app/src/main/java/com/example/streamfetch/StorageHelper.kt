package com.example.streamfetch

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

object StorageHelper {
  /** Temporary download workspace (app-private external storage, no permission needed). */
  fun workDir(context: Context): File {
    val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "StreamFetch")
    return dir.apply { mkdirs() }
  }

  fun partsDir(context: Context): File =
    File(workDir(context), ".parts").apply { mkdirs() }

  /** Public Download/StreamFetch directory, only used below Android 10. */
  fun legacyDownloadsDir(): File? {
    if (Build.VERSION.SDK_INT >= 29) return null
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "StreamFetch")
    return if (dir.exists() || dir.mkdirs()) dir else null
  }

  fun mimeFor(ext: String): String = when (ext.lowercase()) {
    "m4a" -> "audio/mp4"
    "mp4" -> "video/mp4"
    "webm" -> "video/webm"
    "3gp" -> "video/3gpp"
    "mp3" -> "audio/mpeg"
    else -> "application/octet-stream"
  }

  /**
   * Publishes a finished file into public Downloads.
   * API 29+: MediaStore.Downloads with IS_PENDING, no storage permission required.
   * API <29: direct copy into Download/StreamFetch (WRITE_EXTERNAL_STORAGE granted).
   * @return a content:// Uri (API 29+) or absolute file path (API <29).
   */
  fun saveToDownloads(context: Context, source: File, displayName: String): String {
    val mime = mimeFor(source.extension)
    if (Build.VERSION.SDK_INT >= 29) {
      val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, displayName)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/StreamFetch")
        put(MediaStore.Downloads.IS_PENDING, 1)
      }
      val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("MediaStore এ ফাইল তৈরি করা যায়নি")
      return try {
        context.contentResolver.openOutputStream(uri)?.use { out ->
          source.inputStream().use { it.copyTo(out) }
        } ?: throw IOException("আউটপুট স্ট্রিম খোলা যায়নি")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        context.contentResolver.update(uri, values, null, null)
        uri.toString()
      } catch (e: Exception) {
        runCatching { context.contentResolver.delete(uri, null, null) }
        throw e
      }
    } else {
      val dir = legacyDownloadsDir() ?: throw IOException("ডাউনলোড ফোল্ডার খোলা যায়নি")
      val dest = File(dir, displayName)
      source.copyTo(dest, overwrite = true)
      source.delete()
      return dest.absolutePath
    }
  }

  fun uriFor(context: Context, pathOrUri: String): Uri =
    if (pathOrUri.startsWith("content://")) {
      Uri.parse(pathOrUri)
    } else {
      FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(pathOrUri))
    }
}
