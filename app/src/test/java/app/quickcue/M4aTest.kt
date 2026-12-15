package app.quickcue

import android.app.Application
import app.quickcue.audio.M4a
import app.quickcue.audio.Pcm
import app.quickcue.audio.Wav
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * The compressor's bookkeeping, run against the test framework's stand-in encoder. It proves the
 * loop hands over all the audio, ends, and cleans up; real sound quality needs a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class M4aTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test(timeout = 60_000)
    fun aRecordingIsEncodedToTheEndAndTheLoopStops() {
        val wav = File(tmp.root, "in.wav").apply { writeBytes(Wav.wrap(ByteArray(3 * Pcm.BYTES_PER_SECOND + 1))) }
        val out = File(tmp.root, "out/in.m4a")
        M4a.encode(wav, out, check = false)
        assertTrue(out.exists() && out.length() > 0)
        // The original is never touched.
        assertTrue(wav.length() == Wav.HEADER_BYTES + 3L * Pcm.BYTES_PER_SECOND + 1)
    }

    @Test(timeout = 60_000)
    fun anEmptyRecordingIsRefusedAndLeavesNoFile() {
        val wav = File(tmp.root, "empty.wav").apply { writeBytes(Wav.wrap(ByteArray(0))) }
        val out = File(tmp.root, "empty.m4a")
        try {
            M4a.encode(wav, out)
            throw AssertionError("expected a failure")
        } catch (e: IOException) {
            assertFalse(out.exists())
        }
    }
}
