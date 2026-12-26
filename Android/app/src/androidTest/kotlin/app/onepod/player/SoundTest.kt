package app.onepod.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Songs on the phone's own player, which no JVM test has: that they play, and what follows them. */
@RunWith(AndroidJUnit4::class)
class SoundTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.cacheDir, "SoundTest")
    private val rate = 44_100
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var engine: MediaEngine

    @Before
    fun setUp() {
        folder.mkdirs()
        // In front, or Android does not let the app have the sound.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        engine = main {
            // The app's own engine lets go of the player, or it puts the app's next song in line there.
            PlaybackHub.engine?.detach()
            MediaEngine(context)
        }
    }

    @After
    fun tearDown() {
        main { engine.unload() }
        scenario.close()
        folder.deleteRecursively()
    }

    private fun <T> main(work: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(work) }
        return result!!.getOrThrow()
    }

    private fun until(what: String, seconds: Int = 15, done: () -> Boolean) {
        val limit = SystemClock.uptimeMillis() + seconds * 1000
        while (!main(done)) {
            check(SystemClock.uptimeMillis() < limit) { "Waited too long for $what." }
            Thread.sleep(10)
        }
    }

    // MARK: Files

    /** A tone in 16-bit stereo, at half height. */
    private fun tone(seconds: Double, hertz: Double = 440.0) =
        ShortArray((seconds * rate).toInt() * 2) { (16_000 * sin(2 * PI * hertz * (it / 2) / rate)).toInt().toShort() }

    private fun file(name: String, vararg parts: Any): String {
        var size = 0
        for (part in parts) size += when (part) { is String -> part.length; is Int -> 4; is Short -> 2; is ShortArray -> part.size * 2; is ByteArray -> part.size; else -> error("$part") }
        val order = if (name.endsWith(".wav")) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val bytes = ByteBuffer.allocate(size).order(order)
        for (part in parts) when (part) {
            is String -> bytes.put(part.toByteArray())
            is Int -> bytes.putInt(part)
            is Short -> bytes.putShort(part)
            is ShortArray -> part.forEach { bytes.putShort(it) }
            is ByteArray -> bytes.put(part)
        }
        val file = File(folder, name)
        file.writeBytes(bytes.array())
        return Uri.fromFile(file).toString()
    }

    private fun wav(name: String, sound: ShortArray) = file(
        name, "RIFF", 36 + sound.size * 2, "WAVE", "fmt ", 16, 1.toShort(), 2.toShort(), rate, rate * 4, 4.toShort(), 16.toShort(), "data", sound.size * 2, sound,
    )

    private fun aiff(name: String, sound: ShortArray) = file(
        name, "FORM", 46 + sound.size * 2, "AIFF", "COMM", 18, 2.toShort(), sound.size / 2, 16.toShort(),
        // 44100 as an eighty-bit float.
        byteArrayOf(0x40, 0x0E, 0xAC.toByte(), 0x44, 0, 0, 0, 0, 0, 0), "SSND", 8 + sound.size * 2, 0, 0, sound,
    )

    // MARK: Tests

    @Test
    fun anAIFFFilePlaysToItsEnd() {
        val url = aiff("song.aiff", tone(2.0))
        var ended = 0
        main {
            engine.onEnded = { ended += 1 }
            engine.load(url)
            engine.play()
        }
        until("the sound") { engine.isAdvancing || engine.failed }
        assertFalse("the player read it", main { engine.failed })
        assertEquals(2.0, main { engine.duration }, 0.001)
        main { engine.seek(1.5) }
        until("the end", seconds = 5) { ended > 0 }
        assertEquals(1, ended)
    }

    /** From the first sound of one song to the end of the next, in milliseconds. */
    private fun playTwo(first: String, second: String, inLine: Boolean): Long {
        var ended = 0
        var stops = 0
        main {
            engine.following = { if (inLine && engine.loadedURL == first) second else null }
            engine.onEnded = {
                ended += 1
                if (ended == 1) {
                    engine.load(second)
                    engine.play()
                    if (!engine.isAdvancing) stops += 1
                }
            }
            engine.load(first)
            engine.play()
        }
        until("the first sound") { engine.isAdvancing && engine.position > 0 }
        val began = SystemClock.elapsedRealtime() - main { (engine.position * 1000).toLong() }
        until("the second song") { ended == 1 }
        assertEquals(second, main { engine.loadedURL })
        assertEquals("in line, the second is playing when the first has ended", if (inLine) 0 else 1, stops)
        until("the end of the second") { ended == 2 }
        val took = SystemClock.elapsedRealtime() - began
        main { engine.pause() }
        return took
    }

    @Test
    fun theNextSongFollowsWithNoSilence() {
        for ((first, second) in listOf(wav("1.wav", tone(3.0)) to wav("2.wav", tone(3.0)), aiff("1.aiff", tone(3.0)) to aiff("2.aiff", tone(3.0)))) {
            val before = playTwo(first, second, inLine = false)
            val now = playTwo(first, second, inLine = true)
            Log.i("SoundTest", "Two songs of 3 s: $before ms one after the other, $now ms in line.")
            assertTrue("in line $now ms, which is shorter than $before ms", now < before)
        }
    }

    @Test
    fun aSongThatCannotBeReadDoesNotCutTheOneBeforeItShort() {
        val first = wav("good.wav", tone(3.0))
        val broken = file("broken.wav", "This is no song at all.")
        var ended = 0
        var reached = 0.0
        main {
            engine.following = { if (engine.loadedURL == first) broken else null }
            engine.onChange = { if (engine.loadedURL == first) reached = maxOf(reached, engine.position) }
            engine.onEnded = {
                ended += 1
                if (ended == 1) {
                    engine.load(broken)
                    engine.play()
                }
            }
            engine.load(first)
            engine.play()
        }
        until("the end of the first") { ended == 1 }
        assertTrue("the first played to its end, not to $reached", reached > 2.7)
        until("the second to be refused") { engine.failed }
        assertEquals(broken, main { engine.loadedURL })
    }

    @Test
    fun anotherSongChosenInTheLastMomentIsTheOneThatPlays() {
        val first = wav("1.wav", tone(2.0))
        val ready = wav("2.wav", tone(2.0))
        val chosen = wav("3.wav", tone(2.0))
        var ended = 0
        main {
            engine.following = { if (engine.loadedURL == first) ready else null }
            engine.onEnded = {
                ended += 1
                if (ended == 1) {
                    engine.load(chosen)
                    engine.play()
                }
            }
            engine.load(first)
            engine.play()
        }
        until("the end of the first") { ended == 1 }
        until("the chosen one") { engine.isAdvancing }
        assertEquals(chosen, main { engine.loadedURL })
        assertTrue("from its start", main { engine.position } < 1.0)
        until("its end") { ended == 2 }

        // The same song again, which is only started over.
        ended = 0
        main {
            engine.onEnded = {
                ended += 1
                if (ended == 1) {
                    engine.seek(0.0)
                    engine.play()
                }
            }
            engine.load(first)
            engine.play()
        }
        until("the end of the first") { ended == 1 }
        until("the same song") { engine.isAdvancing }
        assertEquals(first, main { engine.loadedURL })
        assertEquals(2.0, main { engine.duration }, 0.001)
        until("its end") { ended == 2 }
    }

    @Test
    fun soundCheckHearsEveryKindOfFile() {
        val sound = tone(4.0, hertz = 1000.0)
        val quiet = ShortArray(sound.size) { (sound[it] / 4).toShort() }
        val files = listOf(wav("loud.wav", sound), aiff("loud.aiff", sound), wav("quiet.wav", quiet))
        val check = main { SoundCheck(context, folder) }
        var measured = 0
        main {
            check.onMeasured = { measured += 1 }
            files.forEach(check::measure)
        }
        until("the measuring") { measured == files.size }
        val (loud, same, soft) = files.map { url -> main { check.gain(url) } }
        assertEquals(loud, same, 0.01f)
        assertTrue("a loud song is turned down, to $loud", loud < 0.6f)
        assertEquals("one a quarter as high is played as it is, or four times as loud at most", minOf(1f, loud * 4), soft, 0.03f)
    }
}
