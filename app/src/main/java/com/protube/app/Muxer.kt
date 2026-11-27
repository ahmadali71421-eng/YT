package com.protube.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Video-only + audio-only file ko ek file mein jodta hai (re-encode nahi hota, quality same rehti hai). */
object Muxer {

    fun mux(video: File, audio: File, out: File, webm: Boolean) {
        val fmt = if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        val muxer = MediaMuxer(out.absolutePath, fmt)
        val ve = MediaExtractor()
        val ae = MediaExtractor()
        try {
            ve.setDataSource(video.absolutePath)
            ae.setDataSource(audio.absolutePath)
            val vt = findTrack(ve, "video/")
            val at = findTrack(ae, "audio/")
            val vi = muxer.addTrack(ve.getTrackFormat(vt))
            val ai = muxer.addTrack(ae.getTrackFormat(at))
            ve.selectTrack(vt)
            ae.selectTrack(at)
            muxer.start()

            val buf = ByteBuffer.allocate(8 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val vTime = ve.sampleTime
                val aTime = ae.sampleTime
                if (vTime < 0 && aTime < 0) break
                val useVideo = aTime < 0 || (vTime in 0..aTime)
                val ex = if (useVideo) ve else ae
                val idx = if (useVideo) vi else ai
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                info.set(0, size, ex.sampleTime, ex.sampleFlags)
                muxer.writeSampleData(idx, buf, info)
                ex.advance()
            }
            muxer.stop()
        } finally {
            ve.release()
            ae.release()
            muxer.release()
        }
    }

    private fun findTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith(prefix)) return i
        }
        throw IllegalStateException("$prefix track nahi mila")
    }
}
