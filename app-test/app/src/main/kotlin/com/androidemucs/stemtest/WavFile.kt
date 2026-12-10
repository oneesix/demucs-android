package com.androidemucs.stemtest

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.min

private fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

private fun le32(b: ByteArray, o: Int): Long =
    (le16(b, o).toLong()) or (le16(b, o + 2).toLong() shl 16)

/** Reader for the 16-bit stereo 44.1 kHz WAV files the engine writes. */
class WavSource(private val file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val layout: LongArray = try {
        parse()
    } catch (e: Throwable) {
        raf.close()
        throw e
    }
    private var seq = 0L

    /** Byte offset of the first sample. */
    val dataStart: Long get() = layout[0]

    /** Number of stereo frames. */
    val frames: Long get() = layout[1]

    private fun parse(): LongArray {
        val head = ByteArray(12)
        raf.readFully(head)
        if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw IllegalStateException("Bukan file WAV: ${file.name}")
        }
        val ch = ByteArray(8)
        while (raf.filePointer + 8 <= raf.length()) {
            raf.readFully(ch)
            val id = String(ch, 0, 4, Charsets.US_ASCII)
            val len = le32(ch, 4)
            if (id == "fmt ") {
                val f = ByteArray(16)
                raf.readFully(f)
                val channels = le16(f, 2)
                val rate = le32(f, 4)
                val bits = le16(f, 14)
                if (channels != 2 || rate != 44100L || bits != 16) {
                    throw IllegalStateException("Format WAV tidak didukung (${file.name}): $channels ch, $rate Hz, $bits bit")
                }
                raf.seek(raf.filePointer + (len - 16) + (len and 1L))
            } else if (id == "data") {
                val start = raf.filePointer
                val avail = raf.length() - start
                val bytes = if (len <= 0L || len > avail) avail else len
                return longArrayOf(start, bytes / 4)
            } else {
                raf.seek(raf.filePointer + len + (len and 1L))
            }
        }
        throw IllegalStateException("File WAV tanpa data: ${file.name}")
    }

    /** Random access: reads [n] frames starting at [startFrame] into [buf]. */
    fun readFrames(startFrame: Long, buf: ByteArray, n: Int) {
        raf.seek(dataStart + startFrame * 4)
        raf.readFully(buf, 0, n * 4)
    }

    /** Sequential read of up to [maxBytes] (a multiple of 4). Returns 0 at the end. */
    fun readSequential(buf: ByteArray, maxBytes: Int): Int {
        val remain = (frames - seq) * 4
        val n = min(maxBytes.toLong(), remain).toInt()
        if (n <= 0) return 0
        raf.seek(dataStart + seq * 4)
        raf.readFully(buf, 0, n)
        seq += n / 4
        return n
    }

    override fun close() {
        try { raf.close() } catch (_: Exception) {}
    }
}
