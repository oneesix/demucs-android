package com.androidemucs.stemtest

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/** Decodes any audio file Android can play into raw interleaved float32 PCM. */
object AudioDecoder {
    class Result(val sampleRate: Int, val channels: Int, val seconds: Double)

    fun decodeToRawFloat(
        context: Context,
        uri: Uri,
        out: File,
        onProgress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): Result {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            var inFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    inFormat = f
                    break
                }
            }
            if (track < 0 || inFormat == null) throw IllegalStateException("File ini tidak punya trek audio")
            extractor.selectTrack(track)

            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            var rate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false

            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(inFormat, null, null, 0)
            c.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var frames = 0L
            var lastReport = -1
            var conv = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)

            BufferedOutputStream(FileOutputStream(out), 1 shl 16).use { os ->
                var arr = ByteArray(0)
                while (!outputDone) {
                    if (cancelled()) throw CancellationException("cancelled")
                    // Never wait while work is ready; wait 5 ms only when stuck.
                    var moved = false
                    if (!inputDone) {
                        val ii = c.dequeueInputBuffer(0)
                        if (ii >= 0) {
                            moved = true
                            val buf = c.getInputBuffer(ii)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                c.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    while (!outputDone) {
                        val oi = c.dequeueOutputBuffer(info, if (moved) 0L else 5_000L)
                        if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        moved = true
                        if (oi >= 0) {
                            if (info.size > 0) {
                                val ob = c.getOutputBuffer(oi)!!
                                ob.position(info.offset)
                                ob.limit(info.offset + info.size)
                                ob.order(ByteOrder.LITTLE_ENDIAN)
                                if (isFloat) {
                                    if (arr.size < info.size) arr = ByteArray(info.size)
                                    ob.get(arr, 0, info.size)
                                    os.write(arr, 0, info.size)
                                    frames += info.size / (4L * channels)
                                } else {
                                    val sb = ob.asShortBuffer()
                                    val n = sb.remaining()
                                    if (conv.capacity() < n * 4) conv = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
                                    conv.clear()
                                    for (k in 0 until n) conv.putFloat(sb.get() / 32768f)
                                    os.write(conv.array(), 0, n * 4)
                                    frames += n / channels
                                }
                            }
                            if (durationUs > 0) {
                                val pct = (info.presentationTimeUs * 100 / durationUs).toInt().coerceIn(0, 100)
                                if (pct != lastReport) {
                                    lastReport = pct
                                    onProgress(pct / 100f)
                                }
                            }
                            c.releaseOutputBuffer(oi, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val nf = c.outputFormat
                            rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            isFloat = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                    }
                }
            }
            if (frames <= 0) throw IllegalStateException("Tidak ada audio yang berhasil didekode")
            return Result(rate, channels, frames.toDouble() / rate)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }
}
