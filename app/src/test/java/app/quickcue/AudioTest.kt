package app.quickcue

import app.quickcue.audio.ChunkCutter
import app.quickcue.audio.ChunkCutter.Decision
import app.quickcue.audio.Pcm
import app.quickcue.audio.Wav
import app.quickcue.audio.WavRecording
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioTest {
    @get:Rule val tmp = TemporaryFolder()

    private val quiet = 60.0
    private val loud = 1500.0

    /** Feeds frames and returns the frame numbers (1-based) where a cut happened, with the decision. */
    private fun run(cutter: ChunkCutter, frames: List<Double>) =
        frames.mapIndexedNotNull { i, rms -> cutter.onFrame(rms).takeIf { it != Decision.CONTINUE }?.let { (i + 1) to it } }

    @Test
    fun cutsAtTheFirstSentencePauseAfterTheMinimumLength() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        // Talking with a pause at frame 100 (too early to cut), a gap between words at frame 210
        // (too short to be the end of a sentence) and a real pause at frame 230.
        val frames = List(100) { loud } + List(5) { quiet } + List(105) { loud } + List(2) { quiet } +
            List(18) { loud } + List(5) { quiet } + List(100) { loud }
        assertEquals(listOf(234 to Decision.CUT_SEND), run(cutter, frames))
    }

    @Test
    fun lateInThePieceAGapBetweenWordsIsEnough() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        // Nobody pauses for a full sentence break; past the midpoint a 200 ms gap ends the piece.
        val frames = List(260) { loud } + List(2) { quiet } + List(100) { loud }
        assertEquals(262 to Decision.CUT_SEND, run(cutter, frames).first())
    }

    @Test
    fun cutsAtTheMaximumWhenNobodyPauses() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        assertEquals(listOf(300 to Decision.CUT_SEND), run(cutter, List(310) { loud }))
    }

    @Test
    fun silentPiecesAreNeverSent() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        val cuts = run(cutter, List(450) { quiet })
        assertTrue(cuts.isNotEmpty())
        assertTrue(cuts.all { it.second == Decision.CUT_SILENT })
    }

    @Test
    fun speechIsStillDetectedInANoisyRoom() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        // A steady fan at 700 with speech at 2500 on top: only the speech pieces go out.
        run(cutter, List(600) { 700.0 })
        val cuts = run(cutter, List(150) { 2500.0 } + List(150) { 700.0 })
        assertEquals(Decision.CUT_SEND, cuts.first().second)
        val after = run(cutter, List(400) { 700.0 })
        assertTrue(after.all { it.second == Decision.CUT_SILENT })
    }

    @Test
    fun sendsEarlyWhenSpeechIsFollowedByALongQuiet() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        // A 6 s question, then nobody talks: it goes out after 3 s of quiet, not after 20 s.
        val cuts = run(cutter, List(60) { loud } + List(100) { quiet })
        assertEquals(90 to Decision.CUT_SEND, cuts.first())
        assertTrue(cuts.drop(1).all { it.second == Decision.CUT_SILENT })
    }

    @Test
    fun flushEndsAPartialPiece() {
        val cutter = ChunkCutter(minFrames = 200, maxFrames = 300)
        assertNull(cutter.flush())
        run(cutter, List(40) { loud })
        assertEquals(Decision.CUT_SEND, cutter.flush())
        assertNull(cutter.flush())
    }

    @Test
    fun rmsOfAKnownSignal() {
        val samples = shortArrayOf(1000, -1000, 1000, -1000)
        val bytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach(::putShort) }.array()
        assertEquals(1000.0, Pcm.rms(bytes, bytes.size), 0.001)
    }

    @Test
    fun recordingHasAValidHeaderAndCanBeContinued() {
        val file = tmp.newFile("m.wav")
        val a = ByteArray(3200) { 1 }
        val b = ByteArray(3200) { 2 }
        WavRecording(file).apply { append(a, a.size); close() }
        // Simulate a crash that left one stray byte, then resume the same meeting.
        file.appendBytes(byteArrayOf(9))
        val resumed = WavRecording(file)
        assertEquals(3200L, resumed.dataBytes)
        resumed.append(b, b.size)
        assertArrayEquals(b, resumed.read(3200, 6400))
        resumed.close()

        val bytes = file.readBytes()
        assertEquals(Wav.HEADER_BYTES + 6400, bytes.size)
        val header = ByteBuffer.wrap(bytes, 0, Wav.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4)); assertEquals("WAVE", String(bytes, 8, 4))
        assertEquals(36 + 6400, header.getInt(4))
        assertEquals(16_000, header.getInt(24))
        assertEquals(6400, header.getInt(40))
    }
}
