package com.example.streamfetch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.VideoStream

object VideoExtractor {

  enum class Kind { VIDEO_WITH_AUDIO, AUDIO_ONLY, DASH_MUX }

  data class FormatOption(
    val id: String,
    val title: String,
    val detail: String,
    val kind: Kind,
    val url: String,
    val ext: String,
    val audioUrl: String? = null,
    val approxBytes: Long = -1L
  )

  data class Result(
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val formats: List<FormatOption>
  )

  suspend fun extract(rawUrl: String): Result = withContext(Dispatchers.IO) {
    val url = normalizeUrl(rawUrl)
    val extractor = ServiceList.YouTube.getStreamExtractor(url)
    extractor.fetchPage()

    val title = runCatching { extractor.name }.getOrDefault("Video")
    val uploader = runCatching { extractor.uploaderName }.getOrDefault("")
    val duration = runCatching { extractor.length }.getOrDefault(0L)

    val progressive = runCatching { extractor.videoStreams }.getOrDefault(emptyList())
      .filter { it.isDirectHttp() }
      .sortedByDescending { it.height }

    val videoOnly = runCatching { extractor.videoOnlyStreams }.getOrDefault(emptyList())
      .filter { it.isDirectHttp() }
      .sortedByDescending { it.height }

    val audios = runCatching { extractor.audioStreams }.getOrDefault(emptyList())
      .filter { it.isDirectHttp() }
      .sortedByDescending { maxOf(it.bitrate, it.averageBitrate) }

    val formats = mutableListOf<FormatOption>()

    progressive.forEach { v ->
      val ext = v.format?.suffix ?: "mp4"
      val size = estimateSize(v.bitrate.toLong(), duration)
      formats += FormatOption(
        id = "v-${v.id}",
        title = v.resolution.ifBlank { v.quality ?: "Video" },
        detail = buildString {
          append(ext.uppercase())
          if (v.fps > 0) append(" • ${v.fps} fps")
          append(" • ভিডিও+অডিও")
          if (size > 0) append(" • ~${formatSize(size)}")
        },
        kind = Kind.VIDEO_WITH_AUDIO,
        url = v.content,
        ext = ext,
        approxBytes = size
      )
    }

    // High-resolution MP4 (AVC + AAC) DASH pair, muxed locally with Android MediaMuxer.
    val maxProgressiveHeight = progressive.maxOfOrNull { it.height } ?: 0
    val bestMuxVideo = videoOnly.firstOrNull {
      it.format == MediaFormat.MPEG_4 &&
        it.height > maxProgressiveHeight &&
        (it.codec == null || it.codec.startsWith("avc", ignoreCase = true))
    }
    val bestMuxAudio = audios.firstOrNull {
      it.format == MediaFormat.M4A &&
        (it.codec == null || it.codec.startsWith("mp4a", ignoreCase = true))
    }
    if (bestMuxVideo != null && bestMuxAudio != null) {
      val audioBitrate = maxOf(bestMuxAudio.bitrate, bestMuxAudio.averageBitrate).toLong()
      val size = estimateSize(bestMuxVideo.bitrate.toLong() + audioBitrate, duration)
      formats += FormatOption(
        id = "mux-${bestMuxVideo.id}",
        title = "${bestMuxVideo.resolution.ifBlank { "${bestMuxVideo.height}p" }} (HD)",
        detail = buildString {
          append("MP4 • ভিডিও+অডিও (Merge)")
          if (size > 0) append(" • ~${formatSize(size)}")
        },
        kind = Kind.DASH_MUX,
        url = bestMuxVideo.content,
        ext = "mp4",
        audioUrl = bestMuxAudio.content,
        approxBytes = size
      )
    }

    audios.take(6).forEach { a ->
      val ext = a.format?.suffix ?: "m4a"
      val bitrate = maxOf(a.bitrate, a.averageBitrate)
      val size = estimateSize(bitrate.toLong(), duration)
      formats += FormatOption(
        id = "a-${a.id}",
        title = "অডিও ${bitrate / 1000} kbps",
        detail = buildString {
          append(ext.uppercase())
          if (size > 0) append(" • ~${formatSize(size)}")
        },
        kind = Kind.AUDIO_ONLY,
        url = a.content,
        ext = ext,
        approxBytes = size
      )
    }

    Result(title, uploader, duration, formats)
  }

  private fun normalizeUrl(input: String): String {
    val trimmed = input.trim()
    require(trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
      "সঠিক YouTube লিংক দিন (https://...)"
    }
    return trimmed
  }

  private fun Stream.isDirectHttp(): Boolean =
    isUrl && deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && content.startsWith("http")

  private fun estimateSize(bitrateBps: Long, durationSec: Long): Long =
    if (bitrateBps > 0 && durationSec > 0) bitrateBps * durationSec / 8 else -1L

  fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
  }
}
