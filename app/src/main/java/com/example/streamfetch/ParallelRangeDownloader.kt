package com.example.streamfetch

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Fast multi-connection HTTP Range downloader with pause/resume checkpoints.
 *
 * - Probes Content-Length + Range support (HEAD, fallback GET Range: bytes=0-0).
 * - Splits the file into N chunks (>= 512 KB each) and downloads them in parallel.
 * - Each chunk writes directly at its absolute offset in a pre-allocated .part file,
 *   so there is no extra merge copy.
 * - Chunk offsets are checkpointed to a small JSON file; cancelling keeps the .part file
 *   so calling download() again resumes only the unfinished byte ranges.
 */
class ParallelRangeDownloader(
  private val client: OkHttpClient,
  private val maxConnections: Int,
  private val onProgress: (downloaded: Long, total: Long, speedBps: Long) -> Unit,
  private val isCancelled: () -> Boolean
) {
  private data class Probe(val url: String, val total: Long, val supportsRange: Boolean)
  private data class State(val url: String, val total: Long, val chunks: MutableList<Chunk>)

  data class Chunk(var start: Long, var end: Long, var done: Long = 0L) {
    val length: Long get() = end - start + 1
  }

  class RangeNotSupportedException : IOException("Range requests not supported")

  suspend fun download(url: String, partFile: File, stateFile: File, finalFile: File) {
    val saved = loadState(stateFile, partFile)
    val probe = saved?.let { Probe(it.url, it.total, true) } ?: probe(url)
    val total = probe.total
    partFile.parentFile?.mkdirs()

    val chunks = saved?.chunks ?: split(total, maxConnections).also {
      saveState(stateFile, probe.url, total, it)
    }

    if (!partFile.exists() || partFile.length() != total) {
      RandomAccessFile(partFile, "rw").use { it.setLength(total) }
    }

    val doneCounter = AtomicLong(chunks.sumOf { it.done })
    onProgress(minOf(doneCounter.get(), total), total, 0L)

    coroutineScope {
      val reporter = launch(Dispatchers.Default) {
        var lastTime = System.currentTimeMillis()
        var lastBytes = doneCounter.get()
        while (isActive) {
          delay(250)
          val now = System.currentTimeMillis()
          val bytes = minOf(doneCounter.get(), total)
          val speed = (bytes - lastBytes) * 1000L / max(1L, now - lastTime)
          onProgress(bytes, total, speed)
          lastBytes = bytes
          lastTime = now
        }
      }

      try {
        if (saved == null && !probe.supportsRange) {
          downloadSingle(probe.url, partFile, 0L, total - 1L, doneCounter, stateFile, probe.url, total, chunks)
        } else {
          try {
            chunks.map { chunk ->
              async(Dispatchers.IO) {
                downloadChunk(probe.url, chunk, partFile, stateFile, probe.url, total, chunks, doneCounter)
              }
            }.awaitAll()
          } catch (e: RangeNotSupportedException) {
            // Server ignored Range mid-download: reset and fall back to a single stream.
            chunks.forEach { it.done = 0L }
            doneCounter.set(0L)
            saveState(stateFile, probe.url, total, chunks)
            downloadSingle(probe.url, partFile, 0L, total - 1L, doneCounter, stateFile, probe.url, total, chunks)
          }
        }
      } finally {
        reporter.cancel()
      }
    }

    if (partFile.length() != total) {
      throw IOException("ডাউনলোড করা ফাইল অসম্পূর্ণ (${partFile.length()}/${total})")
    }
    if (!partFile.renameTo(finalFile)) {
      partFile.copyTo(finalFile, overwrite = true)
      partFile.delete()
    }
    stateFile.delete()
    onProgress(total, total, 0L)
  }

  private fun probe(url: String): Probe {
    try {
      client.newCall(
        okhttp3.Request.Builder().url(url).head().header("User-Agent", OkHttpDownloader.USER_AGENT).build()
      ).execute().use { res ->
        val len = res.header("Content-Length")?.toLongOrNull()
        if (res.isSuccessful && len != null && len > 0 &&
          res.header("Accept-Ranges")?.contains("none", ignoreCase = true) != true
        ) {
          return Probe(res.request.url.toString(), len, true)
        }
      }
    } catch (_: IOException) {
      // Some CDNs reject HEAD; try a 1-byte Range GET below.
    }

    client.newCall(
      okhttp3.Request.Builder().url(url).get()
        .header("Range", "bytes=0-0")
        .header("User-Agent", OkHttpDownloader.USER_AGENT)
        .build()
    ).execute().use { res ->
      val effectiveUrl = res.request.url.toString()
      val contentRange = res.header("Content-Range")
      if (res.code == 206 && contentRange != null) {
        val total = contentRange.substringAfterLast('/').toLongOrNull()
        if (total != null && total > 0) return Probe(effectiveUrl, total, true)
      }
      val len = res.body?.contentLength()?.takeIf { it > 0 }
      if (res.isSuccessful && len != null) return Probe(effectiveUrl, len, false)
    }
    throw IOException("সার্ভার থেকে ফাইলের তথ্য পাওয়া যায়নি")
  }

  private fun split(total: Long, connections: Int): MutableList<Chunk> {
    val minChunk = 512L * 1024
    val n = minOf(max(1, connections), max(1, (total / minChunk).toInt()))
    val base = total / n
    val remainder = total % n
    val result = mutableListOf<Chunk>()
    var position = 0L
    for (i in 0 until n) {
      val size = base + if (i < remainder) 1L else 0L
      result += Chunk(position, position + size - 1)
      position += size
    }
    return result
  }

  private suspend fun downloadChunk(
    effectiveUrl: String,
    chunk: Chunk,
    partFile: File,
    stateFile: File,
    stateUrl: String,
    total: Long,
    chunks: MutableList<Chunk>,
    doneCounter: AtomicLong
  ) {
    var retries = 0
    while (chunk.done < chunk.length) {
      if (isCancelled()) throw CancellationException()
      val from = chunk.start + chunk.done
      val request = Request.Builder().url(effectiveUrl).get()
        .header("Range", "bytes=$from-${chunk.end}")
        .header("Accept-Encoding", "identity")
        .header("User-Agent", OkHttpDownloader.USER_AGENT)
        .build()

      try {
        client.newCall(request).execute().use { res ->
          if (res.code == 200) throw RangeNotSupportedException()
          if (res.code != 206) throw IOException("HTTP ${res.code}")
          val body = res.body ?: throw IOException("খালি রেসপন্স")
          body.byteStream().use { input ->
            RandomAccessFile(partFile, "rw").use { raf ->
              raf.seek(from)
              val buffer = ByteArray(64 * 1024)
              var lastCheckpoint = chunk.done
              while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (isCancelled()) throw CancellationException()
                raf.write(buffer, 0, read)
                chunk.done += read
                doneCounter.addAndGet(read.toLong())
                if (chunk.done - lastCheckpoint >= 512L * 1024) {
                  saveState(stateFile, stateUrl, total, chunks)
                  lastCheckpoint = chunk.done
                }
              }
            }
          }
        }
        retries = 0
        saveState(stateFile, stateUrl, total, chunks)
      } catch (e: CancellationException) {
        saveState(stateFile, stateUrl, total, chunks)
        throw e
      } catch (e: RangeNotSupportedException) {
        saveState(stateFile, stateUrl, total, chunks)
        throw e
      } catch (e: IOException) {
        retries++
        if (retries > 3) {
          saveState(stateFile, stateUrl, total, chunks)
          throw e
        }
        delay(500L * retries)
      }
    }
  }

  private suspend fun downloadSingle(
    effectiveUrl: String,
    partFile: File,
    start: Long,
    end: Long,
    doneCounter: AtomicLong,
    stateFile: File,
    stateUrl: String,
    total: Long,
    chunks: MutableList<Chunk>
  ) {
    var retries = 0
    while (true) {
      val from = start + doneCounter.get()
      if (from > end) return
      val request = Request.Builder().url(effectiveUrl).get()
        .header("Range", "bytes=$from-$end")
        .header("Accept-Encoding", "identity")
        .header("User-Agent", OkHttpDownloader.USER_AGENT)
        .build()
      try {
        client.newCall(request).execute().use { res ->
          if (res.code != 200 && res.code != 206) throw IOException("HTTP ${res.code}")
          val body = res.body ?: throw IOException("খালি রেসপন্স")
          body.byteStream().use { input ->
            RandomAccessFile(partFile, "rw").use { raf ->
              raf.seek(from)
              val buffer = ByteArray(64 * 1024)
              var lastCheckpoint = doneCounter.get()
              while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (isCancelled()) throw CancellationException()
                raf.write(buffer, 0, read)
                doneCounter.addAndGet(read.toLong())
                if (doneCounter.get() - lastCheckpoint >= 512L * 1024) {
                  chunks.firstOrNull()?.done = doneCounter.get()
                  saveState(stateFile, stateUrl, total, chunks)
                  lastCheckpoint = doneCounter.get()
                }
              }
            }
          }
        }
        chunks.firstOrNull()?.done = doneCounter.get()
        saveState(stateFile, stateUrl, total, chunks)
        return
      } catch (e: CancellationException) {
        chunks.firstOrNull()?.done = doneCounter.get()
        saveState(stateFile, stateUrl, total, chunks)
        throw e
      } catch (e: IOException) {
        retries++
        if (retries > 3) throw e
        delay(500L * retries)
      }
    }
  }

  private fun saveState(stateFile: File, url: String, total: Long, chunks: MutableList<Chunk>) {
    runCatching {
      val json = JSONObject().put("url", url).put("total", total)
      val array = JSONArray()
      synchronized(chunks) {
        chunks.forEach { c ->
          array.put(JSONArray().put(c.start).put(c.end).put(c.done))
        }
      }
      json.put("chunks", array)
      stateFile.writeText(json.toString())
    }
  }

  private fun loadState(stateFile: File, partFile: File): State? {
    if (!stateFile.exists() || !partFile.exists()) return null
    return runCatching {
      val json = JSONObject(stateFile.readText())
      val total = json.getLong("total")
      if (partFile.length() != total) return null
      val array = json.getJSONArray("chunks")
      val chunks = mutableListOf<Chunk>()
      for (i in 0 until array.length()) {
        val c = array.getJSONArray(i)
        chunks += Chunk(c.getLong(0), c.getLong(1), c.getLong(2))
      }
      State(json.getString("url"), total, chunks)
    }.getOrNull()
  }
}
