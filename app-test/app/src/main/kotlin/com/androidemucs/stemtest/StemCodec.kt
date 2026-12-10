package com.androidemucs.stemtest

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.min

/** Stem files <-> compressed AAC (.m4a), using only the codecs built into Android. */
object StemCodec {
    private const val RATE = 44100

    private fun wavHeader(dataBytes: Long, rate: Int, ch: Int): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt((36 + dataBytes).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1)
        b.putShort(ch.toShort())
        b.putInt(rate)
        b.putInt(rate * ch * 2)
        b.putShort((ch * 2).toShort())
        b.putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataBytes.toInt())
        return b.array()
    }

    /** Encodes a 16-bit stereo 44.1 kHz WAV into an AAC-LC .m4a at [bitrate] bits per second. */
    fun encodeAac(wav: File, out: File, bitrate: Int, cancelled: () -> Boolean) {
        val src = WavSource(wav)
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxStarted = false
        try {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = c
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            val mx = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mx
            var track = -1
            val info = MediaCodec.BufferInfo()
            val buf = ByteArray(65536)
            var inputDone = false
            var outputDone = false
            var framesFed = 0L
            while (!outputDone) {
                if (cancelled()) throw CancellationException("cancelled")
                // Feed one input without waiting, then take every output that is
                // ready. Wait (5 ms) only when neither side moved: the old loop
                // took one output per input and waited 10 ms each time the
                // encoder's queue was full, so encoding ran at only ~2x real time.
                var moved = false
                if (!inputDone) {
                    val ii = c.dequeueInputBuffer(0)
                    if (ii >= 0) {
                        moved = true
                        val ib = c.getInputBuffer(ii)!!
                        ib.clear()
                        val want = min(ib.remaining(), buf.size) / 4 * 4
                        val n = src.readSequential(buf, want)
                        val pts = framesFed * 1_000_000L / RATE
                        if (n <= 0) {
                            c.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            ib.put(buf, 0, n)
                            c.queueInputBuffer(ii, 0, n, pts, 0)
                            framesFed += n / 4
                        }
                    }
                }
                while (!outputDone) {
                    val oi = c.dequeueOutputBuffer(info, if (moved) 0L else 5_000L)
                    if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    moved = true
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mx.addTrack(c.outputFormat)
                        mx.start()
                        muxStarted = true
                    } else if (oi >= 0) {
                        val ob = c.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxStarted) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            mx.writeSampleData(track, ob, info)
                        }
                        c.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { if (muxStarted) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            src.close()
        }
    }

    /** Decodes an .m4a back into a 16-bit PCM WAV that [WavSource] can read. */
    fun decodeToWav(src: File, out: File, cancelled: () -> Boolean) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(src.path)
            var track = -1
            var inFormat: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    inFormat = f
                    break
                }
            }
            if (track < 0 || inFormat == null) throw IllegalStateException("Tidak ada trek audio: ${src.name}")
            ex.selectTrack(track)
            var rate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false

            val c = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(inFormat, null, null, 0)
            c.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var dataBytes = 0L
            BufferedOutputStream(FileOutputStream(out), 1 shl 16).use { os ->
                os.write(wavHeader(0, rate, channels))
                var bb = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)
                var arr = ByteArray(0)
                while (!outputDone) {
                    if (cancelled()) throw CancellationException("cancelled")
                    // Same pattern as encodeAac: never wait while work is ready.
                    var moved = false
                    if (!inputDone) {
                        val ii = c.dequeueInputBuffer(0)
                        if (ii >= 0) {
                            moved = true
                            val ib = c.getInputBuffer(ii)!!
                            val n = ex.readSampleData(ib, 0)
                            if (n < 0) {
                                c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                c.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                                ex.advance()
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
                                    val fb = ob.asFloatBuffer()
                                    val n = fb.remaining()
                                    if (bb.capacity() < n * 2) bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                                    bb.clear()
                                    for (k in 0 until n) {
                                        val v = (fb.get() * 32768f).coerceIn(-32768f, 32767f)
                                        bb.putShort(v.toInt().toShort())
                                    }
                                    os.write(bb.array(), 0, n * 2)
                                    dataBytes += n * 2L
                                } else {
                                    if (arr.size < info.size) arr = ByteArray(info.size)
                                    ob.get(arr, 0, info.size)
                                    os.write(arr, 0, info.size)
                                    dataBytes += info.size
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
            RandomAccessFile(out, "rw").use { raf ->
                raf.seek(0)
                raf.write(wavHeader(dataBytes, rate, channels))
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            ex.release()
        }
    }
}
