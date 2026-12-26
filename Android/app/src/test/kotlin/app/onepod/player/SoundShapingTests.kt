package app.onepod.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import app.onepod.core.EqualizerPreset
import app.onepod.core.LoudnessMeter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The equalizer in the player's sound, and what Sound Check keeps. The filters are tested in the core. */
@OptIn(UnstableApi::class)
class SoundShapingTests {
    private val rate = 44_100

    /** A tone in 16-bit stereo. */
    private fun tone(frequency: Double, level: Double, seconds: Double): ShortArray =
        ShortArray((seconds * rate).toInt() * 2) { (level * 32767 * sin(2 * PI * frequency * (it / 2) / rate)).toInt().toShort() }

    private fun processor(encoding: Int = C.ENCODING_PCM_16BIT, preset: () -> EqualizerPreset) = EqualizerProcessor(preset).also {
        it.configure(AudioProcessor.AudioFormat(rate, 2, encoding))
        it.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    /** Hands the sound over in uneven pieces, as the player does, and gathers what comes out. */
    private fun EqualizerProcessor.play(sound: ShortArray, piece: Int = 1234): ShortArray {
        val heard = ArrayList<Short>()
        var at = 0
        while (at < sound.size) {
            val count = minOf(piece, sound.size - at)
            val input = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until count) input.putShort(sound[at + i])
            input.flip()
            queueInput(input)
            assertFalse(input.hasRemaining())
            val out = output
            while (out.hasRemaining()) heard += out.getShort()
            at += count
        }
        return heard.toShortArray()
    }

    private fun level(sound: ShortArray): Double = sqrt(sound.takeLast(rate).sumOf { (it / 32768.0) * (it / 32768.0) } / rate * 2)

    @Test
    fun withTheEqualizerOffTheSoundIsNotTouched() {
        val processor = processor { EqualizerPreset.off }
        assertTrue(processor.isActive)
        val sound = tone(440.0, 0.99, 0.5)
        assertArrayEquals(sound, processor.play(sound))
    }

    @Test
    fun aSettingShapesTheSoundAndCanChangeInTheMiddleOfASong() {
        var preset = EqualizerPreset.off
        val processor = processor { preset }
        val sound = tone(64.0, 0.5, 1.5)
        assertEquals(0.5, level(processor.play(sound)), 0.002)
        for (next in listOf(EqualizerPreset.bassBooster, EqualizerPreset.bassReducer)) {
            preset = next
            val told = next.filters(rate.toDouble()).fold(next.headroom(rate.toDouble())) { all, filter -> all * filter.response(64.0, rate.toDouble()) }
            assertEquals(next.title, 0.5 * told, level(processor.play(sound)), 0.004)
        }
        preset = EqualizerPreset.off
        assertArrayEquals(sound, processor.play(sound))
    }

    @Test
    fun aLoudSongDoesNotFoldOver() {
        // A square wave at full scale, the worst there is: a raised band can take it past the top.
        val sound = ShortArray(rate) { if ((it / 2) % 100 < 50) 32767 else -32768 }
        var past = 0
        for (preset in EqualizerPreset.entries) {
            val input = ByteBuffer.allocateDirect(sound.size * 4).order(ByteOrder.nativeOrder())
            for (sample in sound) input.putFloat(sample / 32768f)
            input.flip()
            val floats = processor(C.ENCODING_PCM_FLOAT) { preset }.also { it.queueInput(input) }.output.asFloatBuffer()
            val heard = processor { preset }.play(sound)
            for (i in sound.indices) {
                val told = floats.get(i) * 32768f
                if (told > 32767 || told < -32768) past += 1
                assertEquals(preset.title, told.coerceIn(-32768f, 32767f), heard[i].toFloat(), 1f)
            }
        }
        assertTrue("Nothing went past the top, so this shows nothing", past > 0)
    }

    @Test
    fun soundInAnotherFormIsLeftAlone() {
        val processor = EqualizerProcessor { EqualizerPreset.rock }
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_24BIT)))
        assertFalse(processor.isActive)
    }

    @Test
    fun aSongIsMeasuredOnceAndTheResultIsKept() {
        val root = Files.createTempDirectory("1pod-loudness").toFile()
        val main = TestMain()
        val read = CopyOnWriteArrayList<String>()
        fun check() = SoundCheck(root, main.scope) { url ->
            read += url
            if (url.endsWith("broken.mp3")) null else -8.0
        }
        try {
            val check = check()
            val told = CopyOnWriteArrayList<String>()
            check.onMeasured = { told += it }
            assertEquals(1f, check.gain("file:///old/place/song.flac"), 0f)
            main.run {
                check.measure("file:///old/place/song.flac")
                check.measure("file:///old/place/song.flac")
                check.measure("content://media/external/audio/media/7")
                check.measure("https://music.example/rest/stream?id=1")
                check.measure("file:///old/place/broken.mp3")
            }
            main.until(what = "the songs to be read") { told.size == 2 && read.size == 3 }
            assertEquals(LoudnessMeter.gain(-8.0).toFloat(), check.gain("file:///old/place/song.flac"), 0f)
            assertEquals(1f, check.gain("file:///old/place/broken.mp3"), 0f)
            // The next run knows it, wherever the app's folder is by then.
            val again = check()
            assertEquals(LoudnessMeter.gain(-8.0).toFloat(), again.gain("file:///new/place/song.flac"), 0f)
            main.run { again.measure("file:///new/place/song.flac") }
            assertEquals(3, read.size)
        } finally {
            main.close()
            root.deleteRecursively()
        }
    }
}
