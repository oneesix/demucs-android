package com.androidemucs.stemtest

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Plays several stem WAV files at once through ONE AudioTrack, so they stay in
 * sync and seeking is exact. Each stem has its own gain; a mixer thread sums them.
 */
class StemMixer(files: List<File>) {
    private companion object {
        const val SR = 44100
        const val CHUNK = 2048 // frames per mixing step (~46 ms)
    }

    private val srcs = files.map { WavSource(it) }
    val count = srcs.size
    private val totalFrames: Long = srcs.minOf { it.frames }

    /** Peak level 0..1 of each stem in the last mixed block (after its gain). */
    val levels = FloatArray(count)

    @Volatile private var gains = FloatArray(count) { 1f }
    @Volatile private var playing = false
    @Volatile private var released = false
    @Volatile private var seekReq = -1L
    @Volatile private var readPos = 0L

    @Volatile var onEnded: (() -> Unit)? = null
    @Volatile var onError: ((String) -> Unit)? = null

    private val thread = Thread { loop() }.apply {
        name = "stem-mixer"
        start()
    }

    val isPlaying: Boolean get() = playing
    val durationMs: Long get() = totalFrames * 1000L / SR
    val positionMs: Long
        get() {
            val s = seekReq
            return (if (s >= 0) s else readPos) * 1000L / SR
        }

    fun setMix(vol: IntArray, mute: BooleanArray, solo: BooleanArray) {
        val anySolo = solo.any { it }
        gains = FloatArray(count) { i -> if (mute[i] || (anySolo && !solo[i])) 0f else vol[i] / 100f }
    }

    fun play() { playing = true }

    fun pause() { playing = false }

    fun seekToMs(ms: Long) {
        seekReq = (ms * SR / 1000L).coerceIn(0L, totalFrames)
    }

    fun release() {
        released = true
        playing = false
        try { thread.join(1000) } catch (_: InterruptedException) {}
        srcs.forEach { it.close() }
    }

    private fun buildTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val bytes = max(minBuf, 8192 * 4)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SR)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun loop() {
        var track: AudioTrack? = null
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val tr = buildTrack()
            track = tr
            val readBuf = ByteArray(CHUNK * 4)
            val acc = FloatArray(CHUNK * 2)
            val out = ShortArray(CHUNK * 2)
            var trackPlaying = false
            while (!released) {
                val sr = seekReq
                if (sr >= 0) {
                    seekReq = -1L
                    readPos = sr
                    tr.pause()
                    tr.flush()
                    trackPlaying = false
                }
                if (!playing) {
                    if (trackPlaying) {
                        tr.pause()
                        trackPlaying = false
                    }
                    java.util.Arrays.fill(levels, 0f)
                    Thread.sleep(15)
                    continue
                }
                if (readPos >= totalFrames) {
                    // Let the buffered tail finish, then report the end.
                    tr.stop()
                    trackPlaying = false
                    playing = false
                    readPos = 0L
                    onEnded?.invoke()
                    continue
                }
                if (!trackPlaying) {
                    tr.play()
                    trackPlaying = true
                }
                val n = min(CHUNK.toLong(), totalFrames - readPos).toInt()
                val m = n * 2
                java.util.Arrays.fill(acc, 0, m, 0f)
                val g = gains
                for (s in 0 until count) {
                    val gs = g[s]
                    if (gs == 0f) {
                        levels[s] = 0f
                        continue
                    }
                    srcs[s].readFrames(readPos, readBuf, n)
                    var pk = 0
                    var j = 0
                    while (j < m) {
                        val lo = readBuf[2 * j].toInt() and 0xFF
                        val hi = readBuf[2 * j + 1].toInt()
                        val v = (hi shl 8) or lo
                        val a = if (v < 0) -v else v
                        if (a > pk) pk = a
                        acc[j] += v * gs
                        j++
                    }
                    levels[s] = min(1f, pk * gs / 32768f)
                }
                for (j in 0 until m) {
                    val v = acc[j]
                    out[j] = (if (v > 32767f) 32767f else if (v < -32768f) -32768f else v).toInt().toShort()
                }
                tr.write(out, 0, m)
                readPos += n
            }
        } catch (e: Throwable) {
            if (!released) onError?.invoke(e.message ?: e.javaClass.simpleName)
        } finally {
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
        }
    }
}
