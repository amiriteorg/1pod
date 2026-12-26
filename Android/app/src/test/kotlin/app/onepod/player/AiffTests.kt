package app.onepod.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import app.onepod.core.LoudnessMeter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** AIFF files, which neither Media3 nor the phone reads by itself, taken apart as the player does it. */
@OptIn(UnstableApi::class)
class AiffTests {
    /** What a file gave: the kind of sound, its bytes, and when each piece plays. */
    private class Heard : ExtractorOutput, TrackOutput {
        lateinit var format: Format
        lateinit var seekMap: SeekMap
        val sound = ByteArrayOutputStream()
        val times = ArrayList<Long>()
        private var told = 0

        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int = throw UnsupportedOperationException()
        override fun sampleData(data: ParsableByteArray, length: Int, part: Int) {
            sound.write(data.data, data.position, length)
            data.skipBytes(length)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            told += size
            assertEquals("each piece is told of as it comes", sound.size(), told + offset)
            assertEquals(C.BUFFER_FLAG_KEY_FRAME, flags)
            times += timeUs
        }
    }

    /** Hands out a file a little at a time, as a disk or a network does. */
    private fun input(file: ByteArray, from: Long = 0, piece: Int = 777, lengthKnown: Boolean = true): ExtractorInput {
        var at = from.toInt()
        val reader = DataReader { buffer, offset, length ->
            if (at >= file.size) return@DataReader C.RESULT_END_OF_INPUT
            val count = minOf(length, piece, file.size - at)
            file.copyInto(buffer, offset, at, at + count)
            at += count
            count
        }
        return DefaultExtractorInput(reader, from, if (lengthKnown) file.size.toLong() else C.LENGTH_UNSET.toLong())
    }

    private fun extractor(file: ByteArray): Extractor? = AiffExtractor().takeIf { it.sniff(input(file)) }

    private fun Extractor.readOn(file: ByteArray, from: ExtractorInput) {
        var input = from
        val seek = PositionHolder()
        while (true) {
            when (read(input, seek)) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> input = input(file, seek.position)
            }
        }
    }

    private fun hear(file: ByteArray, lengthKnown: Boolean = true): Heard {
        val heard = Heard()
        val extractor = extractor(file) ?: throw AssertionError("nothing reads this file")
        extractor.init(heard)
        extractor.readOn(file, input(file, lengthKnown = lengthKnown))
        return heard
    }

    // MARK: Files made here

    private fun b16(n: Int) = ByteBuffer.allocate(2).putShort(n.toShort()).array()
    private fun b32(n: Int) = ByteBuffer.allocate(4).putInt(n).array()
    private fun chunk(name: String, body: ByteArray) = name.toByteArray() + b32(body.size) + body + ByteArray(body.size % 2)

    private fun form(kind: String, vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(kind.toByteArray()) { all, one -> all + one }
        return "FORM".toByteArray() + b32(body.size) + body
    }

    /** The rate is an eighty-bit float. */
    private fun common(channels: Int, frames: Int, bits: Int, rate: Int, packing: String? = null): ByteArray {
        val exponent = 31 - Integer.numberOfLeadingZeros(rate)
        val mantissa = rate.toLong() shl (63 - exponent)
        val kind = packing?.let { it.toByteArray() + byteArrayOf(0, 0) } ?: ByteArray(0)
        return chunk("COMM", b16(channels) + b32(frames) + b16(bits) + b16(16383 + exponent) + ByteBuffer.allocate(8).putLong(mantissa).array() + kind)
    }

    private fun sound(data: ByteArray, offset: Int = 0) = chunk("SSND", b32(offset) + b32(0) + ByteArray(offset) + data)

    private fun big(samples: IntArray, bytes: Int): ByteArray =
        ByteArray(samples.size * bytes) { (samples[it / bytes] shr (8 * (bytes - 1 - it % bytes))).toByte() }

    private fun little(samples: IntArray, bytes: Int): ByteArray =
        ByteArray(samples.size * bytes) { (samples[it / bytes] shr (8 * (it % bytes))).toByte() }

    private val samples = IntArray(22_050 * 2) { (it * 37) % 60_000 - 30_000 }

    // MARK: Tests

    @Test
    fun anAIFFFilePlays() {
        val file = form("AIFF", common(2, samples.size / 2, 16, 44_100), chunk("NAME", "Odd".toByteArray()), sound(big(samples, 2)))
        val heard = hear(file)
        assertEquals("audio/raw", heard.format.sampleMimeType)
        assertEquals(44_100, heard.format.sampleRate)
        assertEquals(2, heard.format.channelCount)
        assertEquals(C.ENCODING_PCM_16BIT, heard.format.pcmEncoding)
        assertArrayEquals(little(samples, 2), heard.sound.toByteArray())
        assertEquals(500_000L, heard.seekMap.durationUs)
        assertEquals(0L, heard.times.first())
        assertEquals("in order, with none twice", heard.times.distinct().sorted(), heard.times)
        assertTrue("small pieces, so a song starts at once", heard.times.size >= 4)
    }

    @Test
    fun everyKindOfSoundInAnAIFFFileIsRead() {
        val few = samples.copyOf(2000)
        // Eight bits have a sign here, and none in what the player takes.
        val eight = hear(form("AIFF", common(1, 2000, 8, 22_050), sound(ByteArray(2000) { (few[it] shr 8).toByte() })))
        assertEquals(C.ENCODING_PCM_8BIT, eight.format.pcmEncoding)
        assertArrayEquals(ByteArray(2000) { ((few[it] shr 8) + 128).toByte() }, eight.sound.toByteArray())
        val wide = IntArray(2000) { few[it] * 256 + 5 }
        val twentyFour = hear(form("AIFF", common(2, 1000, 24, 96_000), sound(big(wide, 3))))
        assertEquals(C.ENCODING_PCM_24BIT, twentyFour.format.pcmEncoding)
        assertArrayEquals(little(wide, 3), twentyFour.sound.toByteArray())
        // Twenty bits lie in three bytes, from the top.
        assertEquals(C.ENCODING_PCM_24BIT, hear(form("AIFF", common(2, 1000, 20, 48_000), sound(big(wide, 3)))).format.pcmEncoding)
        val whole = hear(form("AIFC", common(2, 1000, 32, 48_000, "NONE"), sound(big(wide, 4))))
        assertEquals(C.ENCODING_PCM_32BIT, whole.format.pcmEncoding)
        assertArrayEquals(little(wide, 4), whole.sound.toByteArray())
        // A Mac writes the bytes the other way round, and says so.
        assertArrayEquals(little(few, 2), hear(form("AIFC", common(2, 1000, 16, 44_100, "sowt"), sound(little(few, 2)))).sound.toByteArray())

        val floats = FloatArray(1000) { few[it] / 32768f }
        val expected = ByteBuffer.allocate(4000).order(ByteOrder.LITTLE_ENDIAN).also { to -> floats.forEach { to.putFloat(it) } }.array()
        val single = ByteBuffer.allocate(4000).also { to -> floats.forEach { to.putFloat(it) } }.array()
        val double = ByteBuffer.allocate(8000).also { to -> floats.forEach { to.putDouble(it.toDouble()) } }.array()
        for ((packing, bits, data) in listOf(Triple("fl32", 32, single), Triple("FL32", 32, single), Triple("fl64", 64, double))) {
            val heard = hear(form("AIFC", common(2, 500, bits, 44_100, packing), sound(data)))
            assertEquals(packing, C.ENCODING_PCM_FLOAT, heard.format.pcmEncoding)
            assertArrayEquals(packing, expected, heard.sound.toByteArray())
        }
    }

    @Test
    fun aFilePutTogetherOddlyIsReadAllTheSame() {
        val sound = big(samples, 2)
        val right = little(samples, 2)
        val common = common(2, samples.size / 2, 16, 44_100)
        assertArrayEquals("what the sound is, said after it", right, hear(form("AIFF", sound(sound), common)).sound.toByteArray())
        assertArrayEquals("a gap before it", right, hear(form("AIFF", common, sound(sound, offset = 10))).sound.toByteArray())
        assertArrayEquals("something after it", right, hear(form("AIFF", common, sound(sound), chunk("ID3 ", ByteArray(301)))).sound.toByteArray())
        assertArrayEquals("a stream that does not say how long it is", right, hear(form("AIFF", common, sound(sound)), lengthKnown = false).sound.toByteArray())
        // Written by a program that never came back to put the length in.
        val open = form("AIFF", common(2, 0, 16, 44_100), "SSND".toByteArray() + b32(0) + ByteArray(8) + sound)
        val heard = hear(open)
        assertArrayEquals(right, heard.sound.toByteArray())
        assertEquals(500_000L, heard.seekMap.durationUs)
        // Cut off in the middle of a sample: what is whole is played.
        val cut = hear(form("AIFF", common, sound(sound)).dropLast(1001).toByteArray())
        assertArrayEquals(right.copyOf(right.size - 1004), cut.sound.toByteArray())
    }

    @Test
    fun thePlayheadCanBeMoved() {
        val file = form("AIFF", common(2, samples.size / 2, 16, 44_100), sound(big(samples, 2)))
        val heard = Heard()
        val extractor = extractor(file)!!
        extractor.init(heard)
        extractor.readOn(file, input(file))
        assertTrue(heard.seekMap.isSeekable)
        val whole = heard.sound.toByteArray()
        for (time in listOf(250_000L, 0L)) {
            val point = heard.seekMap.getSeekPoints(time).first
            assertEquals("between two whole samples", 0L, (point.position - 54) % 4)
            assertTrue(point.timeUs in time - 100..time)
            extractor.seek(point.position, point.timeUs)
            val fresh = Heard()
            extractor.init(fresh)
            extractor.readOn(file, input(file, point.position))
            assertArrayEquals(whole.copyOfRange((point.position - 54).toInt(), whole.size), fresh.sound.toByteArray())
            assertEquals(point.timeUs, fresh.times.first())
        }
        // From the very start of the file as well, header and all.
        extractor.seek(0, 0)
        val again = Heard()
        extractor.init(again)
        extractor.readOn(file, input(file))
        assertArrayEquals(whole, again.sound.toByteArray())
        assertEquals(0L, again.times.first())
    }

    @Test
    fun whatIsNoAIFFFileIsLeftToTheOthers() {
        val aiff = AiffExtractor()
        assertFalse(aiff.sniff(input("RIFF".toByteArray() + ByteArray(100))))
        assertFalse(aiff.sniff(input("FORM".toByteArray() + b32(100) + "8SVX".toByteArray() + ByteArray(100))))
        assertFalse(aiff.sniff(input("FO".toByteArray())))
        // One that is packed in a way the player has no reader for is refused, not played as noise.
        assertThrows(IOException::class.java) { hear(form("AIFC", common(2, 100, 16, 44_100, "ima4"), sound(ByteArray(400)))) }
        assertThrows(IOException::class.java) { hear(form("AIFF", chunk("NAME", "No sound".toByteArray()))) }
        assertThrows(IOException::class.java) { hear(form("AIFF", common(0, 0, 16, 44_100), sound(ByteArray(400)))) }
    }

    @Test
    fun soundCheckMeasuresAnAIFFFile() {
        val loud = IntArray(44_100 * 2 * 2) { (16_000 * sin(2 * PI * 1000 * (it / 2) / 44_100)).toInt() }
        val file = form("AIFF", common(2, loud.size / 2, 16, 44_100), sound(big(loud, 2)))
        val found = aiffLoudness { input(file, it) }!!.loudness!!
        // The same sound, handed to the measure without a file.
        val direct = LoudnessMeter(44_100.0, 2).also { it.add(FloatArray(loud.size) { at -> loud[at] / 32_768f }) }.loudness!!
        assertEquals(direct, found, 0.001)
        for ((bytes, scale) in listOf(1 to 1 / 256.0, 3 to 256.0, 4 to 65_536.0)) {
            val other = form("AIFF", common(2, loud.size / 2, bytes * 8, 44_100), sound(big(IntArray(loud.size) { (loud[it] * scale).roundToInt() }, bytes)))
            assertEquals("${bytes * 8} bits", direct, aiffLoudness { input(other, it) }!!.loudness!!, 0.1)
        }
        assertNull(aiffLoudness { input("RIFF".toByteArray() + ByteArray(100), it) })
    }
}
