package app.quickcue.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** 16 kHz, mono, 16-bit: what speech models expect, and 1.9 MB per minute on disk. */
object Pcm {
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SECOND = SAMPLE_RATE * 2
    const val FRAME_MS = 100
    const val FRAME_BYTES = BYTES_PER_SECOND * FRAME_MS / 1000

    fun rms(buffer: ByteArray, length: Int): Double {
        var sum = 0.0
        var i = 0
        while (i + 1 < length) {
            val sample = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
            sum += sample.toDouble() * sample
            i += 2
        }
        val n = length / 2
        return if (n == 0) 0.0 else sqrt(sum / n)
    }
}

object Wav {
    const val HEADER_BYTES = 44

    fun header(dataBytes: Int): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1)                          // PCM, mono
            putInt(Pcm.SAMPLE_RATE); putInt(Pcm.BYTES_PER_SECOND)
            putShort(2); putShort(16)                         // block align, bits per sample
            put("data".toByteArray(Charsets.US_ASCII)); putInt(dataBytes)
        }.array()

    /** A complete, standalone WAV file holding [pcm]. */
    fun wrap(pcm: ByteArray): ByteArray = header(pcm.size) + pcm
}

/**
 * The meeting recording on disk. Audio is appended as it arrives and the header is corrected after
 * every piece, so the file is playable even if the app is killed mid-meeting. Opening an existing
 * file continues it, which is how a meeting resumes after an interruption.
 */
class WavRecording(val file: File) {
    private val raf = RandomAccessFile(file, "rw")

    /** Bytes of audio written so far (excluding the header). */
    var dataBytes: Long = 0
        private set

    init {
        if (raf.length() < Wav.HEADER_BYTES) {
            raf.setLength(0)
            raf.write(Wav.header(0))
        } else {
            // Drop a half-written sample if the last run was cut off.
            dataBytes = (raf.length() - Wav.HEADER_BYTES) / 2 * 2
            raf.setLength(Wav.HEADER_BYTES + dataBytes)
        }
        raf.seek(raf.length())
    }

    @Synchronized
    fun append(buffer: ByteArray, length: Int) {
        raf.seek(Wav.HEADER_BYTES + dataBytes)
        raf.write(buffer, 0, length)
        dataBytes += length
    }

    @Synchronized
    fun updateHeader() {
        // WAV sizes are 32-bit; a recording past 2 GB (about 18 hours) keeps its audio but the header stops growing.
        val size = dataBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 36).toInt()
        raf.seek(0)
        raf.write(Wav.header(size))
        raf.seek(Wav.HEADER_BYTES + dataBytes)
    }

    /** Reads audio bytes [from, to) while recording continues. */
    @Synchronized
    fun read(from: Long, to: Long): ByteArray {
        val out = ByteArray((to - from).toInt())
        raf.seek(Wav.HEADER_BYTES + from)
        raf.readFully(out)
        return out
    }

    @Synchronized
    fun close() {
        updateHeader()
        raf.close()
    }
}
