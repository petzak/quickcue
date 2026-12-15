package app.quickcue.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs

/**
 * Turns the meeting's WAV into a compressed .m4a (AAC), about a quarter of the size, using the
 * phone's own encoder. The WAV is never touched. Anything that goes wrong throws, and the caller
 * falls back to copying the WAV instead.
 */
object M4a {
    /** Generous for 16 kHz mono speech: about 29 MB an hour. */
    const val BIT_RATE = 64_000
    private const val INPUT_BYTES = 8192
    private const val TIMEOUT_US = 10_000L
    /** How many polls in a row may pass with nothing going in or coming out before the encoder counts as stuck (about 30 s). */
    private const val MAX_IDLE_POLLS = 1500

    /**
     * @param check when true, reads the result back and fails unless it is as long as the WAV.
     */
    fun encode(wav: File, out: File, check: Boolean = true) {
        val dataBytes = ((wav.length() - Wav.HEADER_BYTES) / 2 * 2).coerceAtLeast(0)
        if (dataBytes <= 0) throw IOException("The recording is empty.")
        out.parentFile?.mkdirs()
        out.delete()

        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Pcm.SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, INPUT_BYTES)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        var muxing = false
        var finished = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            val chunk = ByteArray(INPUT_BYTES)
            var track = -1
            var queued = 0L
            var inputDone = false
            var outputDone = false
            var lastPts = -1L
            var idle = 0
            BufferedInputStream(FileInputStream(wav), 1 shl 16).use { input ->
                skipFully(input, Wav.HEADER_BYTES.toLong())
                while (!outputDone) {
                    var moved = false
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val buffer = codec.getInputBuffer(i) ?: throw IOException("The encoder gave no input buffer.")
                            buffer.clear()
                            // Whole 16-bit samples only, and never past the audio the header-less count says is there.
                            val want = minOf(chunk.size.toLong(), (buffer.remaining() / 2 * 2).toLong(), dataBytes - queued).toInt()
                            val n = if (want > 0) readFully(input, chunk, want) / 2 * 2 else 0
                            val pts = queued * 1_000_000L / Pcm.BYTES_PER_SECOND
                            moved = true
                            if (n <= 0) {
                                codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                buffer.put(chunk, 0, n)
                                codec.queueInputBuffer(i, 0, n, pts, 0)
                                queued += n
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxing) throw IOException("The encoder changed format midway.")
                            track = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxing = true
                            moved = true
                        }
                        o >= 0 -> {
                            moved = true
                            val buffer = codec.getOutputBuffer(o) ?: throw IOException("The encoder gave no output buffer.")
                            // Codec setup bytes travel in the track format, not as audio.
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                            if (info.size > 0) {
                                if (!muxing) throw IOException("The encoder sent audio before its format.")
                                // The file writer refuses timestamps that go backwards.
                                if (info.presentationTimeUs <= lastPts) info.presentationTimeUs = lastPts + 1
                                lastPts = info.presentationTimeUs
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                muxer.writeSampleData(track, buffer, info)
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                    // Nothing in and nothing out is normal for a moment; a long run of it means a stuck encoder.
                    if (moved) idle = 0 else if (++idle > MAX_IDLE_POLLS) throw IOException("The encoder stopped responding.")
                }
            }
            if (!muxing) throw IOException("The encoder produced no audio.")
            finished = true
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            // Stopping writes the file's index, so a failure here means the file is not usable.
            val closed = runCatching { if (muxing) muxer?.stop() }
            runCatching { muxer?.release() }
            // A half-written file must never be left where it could be mistaken for the recording.
            if (!finished || closed.isFailure) out.delete()
        }
        if (!out.exists() || out.length() == 0L) throw IOException("The compressed file came out empty.")
        if (check) verify(out, dataBytes)
    }

    /** Reads the file back and compares its length with the audio that went in. */
    private fun verify(out: File, dataBytes: Long) {
        val expectedUs = dataBytes * 1_000_000L / Pcm.BYTES_PER_SECOND
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(out.absolutePath)
            if (extractor.trackCount < 1) throw IOException("The compressed file has no audio track.")
            val actualUs = extractor.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION)
            val tolerance = maxOf(1_000_000L, expectedUs / 50)
            if (abs(actualUs - expectedUs) > tolerance) {
                throw IOException("The compressed file is ${actualUs / 1_000_000} s long, expected ${expectedUs / 1_000_000} s.")
            }
        } catch (e: IOException) {
            out.delete()
            throw e
        } catch (e: RuntimeException) {
            out.delete()
            throw IOException("The compressed file could not be read back.", e)
        } finally {
            extractor.release()
        }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) { if (input.read() < 0) return else left-- } else left -= skipped
        }
    }

    /** Fills up to [want] bytes, stopping early only at the end of the file. */
    private fun readFully(input: InputStream, into: ByteArray, want: Int): Int {
        var got = 0
        while (got < want) {
            val n = input.read(into, got, want - got)
            if (n < 0) break
            got += n
        }
        return got
    }
}
