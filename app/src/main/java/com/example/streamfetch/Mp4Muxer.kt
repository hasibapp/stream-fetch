package com.example.streamfetch

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Muxes an MP4 (H.264/AVC) video-only stream and an M4A (AAC) audio stream into
 * a single MP4 using Android's built-in MediaMuxer — no FFmpeg dependency required.
 */
object Mp4Muxer {
  fun mux(video: File, audio: File, output: File) {
    val vExtractor = MediaExtractor()
    val aExtractor = MediaExtractor()
    val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
      vExtractor.setDataSource(video.absolutePath)
      aExtractor.setDataSource(audio.absolutePath)
      require(vExtractor.trackCount > 0 && aExtractor.trackCount > 0) { "কোনো মিডিয়া ট্র্যাক পাওয়া যায়নি" }

      val vIndex = muxer.addTrack(vExtractor.getTrackFormat(0))
      val aIndex = muxer.addTrack(aExtractor.getTrackFormat(0))
      muxer.start()

      val vInfo = MediaCodec.BufferInfo()
      val aInfo = MediaCodec.BufferInfo()
      val vBuffer = ByteBuffer.allocateDirect(256 * 1024)
      val aBuffer = ByteBuffer.allocateDirect(256 * 1024)
      var vEof = false
      var aEof = false

      while (!vEof || !aEof) {
        if (!vEof) {
          vBuffer.clear()
          val size = vExtractor.readSampleData(vBuffer, 0)
          if (size < 0) {
            vEof = true
          } else {
            vInfo.set(0, size, vExtractor.sampleTime, vExtractor.sampleFlags)
            muxer.writeSampleData(vIndex, vBuffer, vInfo)
            vExtractor.advance()
          }
        }
        if (!aEof) {
          aBuffer.clear()
          val size = aExtractor.readSampleData(aBuffer, 0)
          if (size < 0) {
            aEof = true
          } else {
            aInfo.set(0, size, aExtractor.sampleTime, aExtractor.sampleFlags)
            muxer.writeSampleData(aIndex, aBuffer, aInfo)
            aExtractor.advance()
          }
        }
      }
    } finally {
      runCatching { muxer.stop() }
      runCatching { muxer.release() }
      vExtractor.release()
      aExtractor.release()
    }
  }
}
