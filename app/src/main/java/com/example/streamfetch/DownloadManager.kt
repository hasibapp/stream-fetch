package com.example.streamfetch

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

data class DownloadItem(
  val id: String,
  val title: String,
  val label: String,
  val option: VideoExtractor.FormatOption,
  val status: Status,
  val progress: Int = 0,
  val downloaded: Long = 0L,
  val total: Long = 0L,
  val speedBps: Long = 0L,
  val error: String? = null,
  val savedUri: String? = null,
  val createdAt: Long = System.currentTimeMillis(),
  val connections: Int = 6,
  val wifiOnly: Boolean = false
) {
  enum class Status { QUEUED, DOWNLOADING, MUXING, PAUSED, COMPLETED, FAILED }
}

object DownloadManager {
  private const val PREFS_NAME = "download_history"
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val lock = Mutex()
  private val items = ConcurrentHashMap<String, DownloadItem>()
  private val jobs = ConcurrentHashMap<String, Job>()
  private val pausedIds = ConcurrentHashMap.newKeySet<String>()

  private lateinit var context: Context
  private val _state = MutableStateFlow<List<DownloadItem>>(emptyList())
  val state: StateFlow<List<DownloadItem>> = _state

  fun init(appContext: Context) {
    context = appContext.applicationContext
    scope.launch { loadHistory() }
  }

  fun enqueue(option: VideoExtractor.FormatOption, title: String, connections: Int, wifiOnly: Boolean) {
    val id = UUID.randomUUID().toString().take(12)
    val item = DownloadItem(
      id = id,
      title = title,
      label = option.title,
      option = option,
      status = DownloadItem.Status.QUEUED,
      connections = connections.coerceIn(1, 8),
      wifiOnly = wifiOnly
    )
    scope.launch {
      lock.withLock {
        items[id] = item
        publishLocked()
        persistLocked()
      }
      DownloadService.start(context)
      startJob(item)
    }
  }

  fun pause(id: String) {
    pausedIds.add(id)
    jobs[id]?.cancel()
    scope.launch {
      lock.withLock {
        items[id]?.let {
          items[id] = it.copy(status = DownloadItem.Status.PAUSED, speedBps = 0L)
          publishLocked()
          persistLocked()
        }
      }
      stopServiceIfIdle()
    }
  }

  fun resume(id: String) {
    scope.launch {
      val item = lock.withLock {
        val current = items[id] ?: return@withLock null
        val restored = current.copy(status = DownloadItem.Status.QUEUED, error = null, speedBps = 0L)
        items[id] = restored
        publishLocked()
        persistLocked()
        restored
      } ?: return@launch
      DownloadService.start(context)
      startJob(item)
    }
  }

  fun cancel(id: String) {
    pausedIds.add(id)
    jobs[id]?.cancel()
    jobs.remove(id)
    scope.launch {
      lock.withLock {
        items.remove(id)
        publishLocked()
        persistLocked()
      }
      cleanParts(id)
      stopServiceIfIdle()
    }
  }

  /** Called on Android 15+ when the dataSync foreground service hits its time quota. */
  fun pauseAll() {
    scope.launch {
      val active = lock.withLock { items.values.filter { isActiveStatus(it.status) }.map { it.id } }
      active.forEach { pause(it) }
    }
  }

  fun hasActiveDownloads(): Boolean =
    items.values.any { isActiveStatus(it.status) }

  private fun isActiveStatus(status: DownloadItem.Status) =
    status == DownloadItem.Status.QUEUED ||
      status == DownloadItem.Status.DOWNLOADING ||
      status == DownloadItem.Status.MUXING

  private fun startJob(item: DownloadItem) {
    pausedIds.remove(item.id)
    val job = scope.launch {
      execute(item)
    }
    jobs[item.id] = job
    job.invokeOnCompletion { jobs.remove(item.id) }
  }

  private suspend fun execute(item: DownloadItem) {
    val parts = StorageHelper.partsDir(context)
    val partFile = File(parts, "${item.id}.part")
    val stateFile = File(parts, "${item.id}.json")
    val stageFile = File(parts, "${item.id}.stage")
    val audioPart = File(parts, "${item.id}.audio.part")
    val audioState = File(parts, "${item.id}.audio.json")
    val audioFile = File(parts, "${item.id}.audio")
    val muxedFile = File(parts, "${item.id}.mux.mp4")
    val client = (context as App).extractorDownloader.client

    val cancelled = { pausedIds.contains(item.id) || jobs[item.id]?.isCancelled == true }

    suspend fun runPart(
      url: String,
      part: File,
      state: File,
      out: File,
      connections: Int,
      progressStart: Long = 0L,
      progressSpan: Long = 0L
    ) {
      val downloader = ParallelRangeDownloader(
        client = client,
        maxConnections = connections,
        isCancelled = cancelled,
        onProgress = { downloaded, total, speed ->
          val mappedDone = if (progressSpan > 0L && total > 0L) {
            progressStart + downloaded * progressSpan / total
          } else downloaded
          val mappedTotal = if (progressSpan > 0L) progressStart + progressSpan else total
          updateProgress(item.id, mappedDone, mappedTotal, speed)
        }
      )
      downloader.download(url, part, state, out)
    }

    try {
      if (item.wifiOnly && !isWifiConnected()) {
        throw IOException("Wi-Fi সংযোগ নেই; সেটিং বন্ধ করে আবার চেষ্টা করুন")
      }

      updateStatus(item.id, DownloadItem.Status.DOWNLOADING)

      val finalStage = if (item.option.kind == VideoExtractor.Kind.DASH_MUX) {
        val audioUrl = item.option.audioUrl
          ?: throw IOException("অডিও স্ট্রিম পাওয়া যায়নি")
        val conn = maxOf(2, item.connections / 2)
        val estVideo = item.option.approxBytes.coerceAtLeast(1L)
        runPart(item.option.url, partFile, stateFile, stageFile, conn, 0L, estVideo)
        runPart(audioUrl, audioPart, audioState, audioFile, conn, estVideo, 1L)
        updateStatus(item.id, DownloadItem.Status.MUXING)
        Mp4Muxer.mux(stageFile, audioFile, muxedFile)
        muxedFile
      } else {
        runPart(item.option.url, partFile, stateFile, stageFile, item.connections)
        stageFile
      }

      val safeTitle = item.title.replace(Regex("[^\\w\\-. ]"), "_").trim().take(80)
        .ifEmpty { "video" }
      val displayName = "$safeTitle.${item.option.ext}"
      val savedUri = StorageHelper.saveToDownloads(context, finalStage, displayName)
      cleanParts(item.id)

      lock.withLock {
        items[item.id]?.let {
          items[item.id] = it.copy(
            status = DownloadItem.Status.COMPLETED,
            progress = 100,
            speedBps = 0L,
            error = null,
            savedUri = savedUri
          )
          publishLocked()
          persistLocked()
        }
      }
    } catch (e: CancellationException) {
      // Pause or cancel: .part + .json checkpoints remain for resume.
      lock.withLock {
        items[item.id]?.let {
          if (it.status != DownloadItem.Status.PAUSED) {
            items[item.id] = it.copy(status = DownloadItem.Status.PAUSED, speedBps = 0L)
          }
          publishLocked()
          persistLocked()
        }
      }
    } catch (e: Exception) {
      val message = friendlyError(e)
      lock.withLock {
        items[item.id]?.let {
          items[item.id] = it.copy(
            status = DownloadItem.Status.FAILED,
            speedBps = 0L,
            error = message
          )
          publishLocked()
          persistLocked()
        }
      }
    } finally {
      stopServiceIfIdle()
    }
  }

  private fun friendlyError(e: Exception): String = when {
    e.message?.contains("429", ignoreCase = true) == true ->
      "YouTube বট-চেক (429)। কিছুক্ষণ পর আবার চেষ্টা করুন বা অন্য লিংক দিন।"
    e.message?.contains("403", ignoreCase = true) == true ->
      "স্ট্রিম লিংকের মেয়াদ শেষ (403)। আবার ফরম্যাট লোড করে চেষ্টা করুন।"
    e is IOException -> e.message ?: "নেটওয়ার্ক ত্রুটি"
    else -> e.message ?: "অজানা ত্রুটি"
  }

  private fun isWifiConnected(): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
      as? android.net.ConnectivityManager ?: return false
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
  }

  private suspend fun updateStatus(id: String, status: DownloadItem.Status) {
    lock.withLock {
      items[id]?.let {
        items[id] = it.copy(status = status)
        publishLocked()
        if (status == DownloadItem.Status.DOWNLOADING || status == DownloadItem.Status.MUXING) {
          persistLocked()
        }
      }
    }
  }

  private fun updateProgress(id: String, downloaded: Long, total: Long, speedBps: Long) {
    val percent = if (total > 0) min(99, (downloaded * 100 / total).toInt()) else 0
    scope.launch {
      lock.withLock {
        items[id]?.let {
          items[id] = it.copy(
            status = DownloadItem.Status.DOWNLOADING,
            progress = percent,
            downloaded = downloaded,
            total = total,
            speedBps = speedBps
          )
          publishLocked()
        }
      }
    }
  }

  private fun publishLocked() {
    _state.value = items.values.sortedByDescending { it.createdAt }
  }

  private fun cleanParts(id: String) {
    val parts = StorageHelper.partsDir(context)
    listOf(
      "$id.part", "$id.json", "$id.stage",
      "$id.audio.part", "$id.audio.json", "$id.audio", "$id.mux.mp4"
    ).forEach { runCatching { File(parts, it).delete() } }
  }

  private fun stopServiceIfIdle() {
    if (!hasActiveDownloads()) DownloadService.stop(context)
  }

  private fun persistLocked() {
    runCatching {
      val array = JSONArray()
      items.values.forEach { item ->
        val opt = JSONObject()
          .put("id", item.option.id)
          .put("title", item.option.title)
          .put("detail", item.option.detail)
          .put("kind", item.option.kind.name)
          .put("url", item.option.url)
          .put("ext", item.option.ext)
          .put("audioUrl", item.option.audioUrl ?: JSONObject.NULL)
          .put("approxBytes", item.option.approxBytes)
        array.put(
          JSONObject()
            .put("id", item.id)
            .put("title", item.title)
            .put("label", item.label)
            .put("option", opt)
            .put("status", item.status.name)
            .put("savedUri", item.savedUri ?: JSONObject.NULL)
            .put("error", item.error ?: JSONObject.NULL)
            .put("createdAt", item.createdAt)
            .put("connections", item.connections)
            .put("wifiOnly", item.wifiOnly)
        )
      }
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit().putString("items", array.toString()).apply()
    }
  }

  private suspend fun loadHistory() {
    val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getString("items", null) ?: return
    runCatching {
      val array = JSONArray(raw)
      lock.withLock {
        for (i in 0 until array.length()) {
          val j = array.getJSONObject(i)
          val o = j.getJSONObject("option")
          val option = VideoExtractor.FormatOption(
            id = o.getString("id"),
            title = o.getString("title"),
            detail = o.getString("detail"),
            kind = VideoExtractor.Kind.valueOf(o.getString("kind")),
            url = o.getString("url"),
            ext = o.getString("ext"),
            audioUrl = o.optString("audioUrl").takeIf { it.isNotBlank() && it != "null" },
            approxBytes = o.optLong("approxBytes", -1L)
          )
          val rawStatus = DownloadItem.Status.valueOf(j.getString("status"))
          val status = if (isActiveStatus(rawStatus)) DownloadItem.Status.PAUSED else rawStatus
          items[j.getString("id")] = DownloadItem(
            id = j.getString("id"),
            title = j.getString("title"),
            label = j.getString("label"),
            option = option,
            status = status,
            error = j.optString("error").takeIf { it.isNotBlank() && it != "null" },
            savedUri = j.optString("savedUri").takeIf { it.isNotBlank() && it != "null" },
            createdAt = j.optLong("createdAt", 0L),
            connections = j.optInt("connections", 6),
            wifiOnly = j.optBoolean("wifiOnly", false)
          )
        }
        publishLocked()
      }
    }
  }
}
