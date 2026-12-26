package app.onepod.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ConstantBitrateSeekMap
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import app.onepod.core.LoudnessMeter
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

// New on Android. The iPhone plays AIFF by itself; neither Android nor Media3 reads it, so a file
// from a Mac or a CD kept as AIFF came into the library and never made a sound.

/** What the player reads files with: all that Media3 knows, and AIFF. */
@OptIn(UnstableApi::class)
internal val extractors: ExtractorsFactory = object : ExtractorsFactory {
    private val others = DefaultExtractorsFactory()

    // Ours goes first: it takes nothing but AIFF, and others guess from what the sound looks like.
    override fun createExtractors(): Array<Extractor> = arrayOf<Extractor>(AiffExtractor()) + others.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf<Extractor>(AiffExtractor()) + others.createExtractors(uri, responseHeaders)
}

/**
 * Reads AIFF, and the AIFC files whose sound is not packed. Both are a row of chunks, one of which
 * says what the sound is and another of which is the sound. The player takes its samples with the
 * low byte first, as WAV has them; here the high byte comes first, so they are turned round.
 */
@OptIn(UnstableApi::class)
internal class AiffExtractor : Extractor {
    /** How the samples lie in the file, and what the player is told they are. */
    private class Samples(val rate: Int, val channels: Int, val frames: Long, val bytes: Int, val kind: Kind) {
        val frame = channels * bytes
        val encoding = when {
            kind == Kind.float -> C.ENCODING_PCM_FLOAT
            bytes == 1 -> C.ENCODING_PCM_8BIT
            bytes == 2 -> C.ENCODING_PCM_16BIT
            bytes == 3 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_32BIT
        }

        /** A sample of eight bytes is handed on as one of four. */
        val handedBytes = if (kind == Kind.float) 4 else bytes
    }

    private enum class Kind { highFirst, lowFirst, float }

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput

    private var samples: Samples? = null

    /** Where the sound begins and ends in the file. The end is not known for a stream that does not say. */
    private var start = C.INDEX_UNSET.toLong()
    private var end = C.LENGTH_UNSET.toLong()

    /** The header has been read, and the player told of it. */
    private var told = false

    /** Samples read from the file that do not make up a piece yet. */
    private var piece = ByteArray(0)
    private var filled = 0

    /** How many frames have been handed on, counted from the start of the sound. */
    private var frames = 0L

    override fun sniff(input: ExtractorInput): Boolean {
        val head = ByteArray(12)
        return try {
            input.peekFully(head, 0, 12)
            isAiff(head)
        } catch (_: EOFException) {
            false
        }
    }

    private fun isAiff(head: ByteArray): Boolean =
        name(head, 0) == "FORM" && (name(head, 8) == "AIFF" || name(head, 8) == "AIFC")

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun seek(position: Long, timeUs: Long) {
        filled = 0
        val samples = samples
        if (told && samples != null) frames = max(0, position - start) / samples.frame
    }

    override fun release() {}

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        if (told) readSound(input, seekPosition) else readChunk(input, seekPosition)

    // MARK: The header

    /** Reads one chunk, and passes over it unless it says something about the sound. */
    private fun readChunk(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input.position == 0L) {
            val head = ByteArray(12)
            input.readFully(head, 0, 12)
            if (!isAiff(head)) throw ParserException.createForMalformedContainer("Not an AIFF file.", null)
        }
        val head = ByteArray(8)
        if (!input.readFully(head, 0, 8, true)) throw ParserException.createForMalformedContainer("An AIFF file with no sound.", null)
        val size = uint32(head, 4)
        // A chunk of an odd length has a byte after it that counts for nothing.
        val next = input.position + size + size % 2
        when (name(head, 0)) {
            "COMM" -> {
                if (size < 18) throw ParserException.createForMalformedContainer("An AIFF file that does not say what its sound is.", null)
                val body = ByteArray(min(size, 22).toInt())
                input.readFully(body, 0, body.size)
                samples = common(body)
            }
            "SSND" -> {
                val body = ByteArray(8)
                input.readFully(body, 0, 8)
                start = input.position + uint32(body, 0)
                // One written in one go may say nothing about its length, or too much. It ends with the file then.
                val said = next - size % 2
                val length = input.length
                end = when {
                    size > 8 && (length == C.LENGTH_UNSET.toLong() || said <= length) -> said
                    else -> length
                }
            }
        }
        if (samples != null && start != C.INDEX_UNSET.toLong()) {
            tell()
            return Extractor.RESULT_CONTINUE
        }
        return moveOn(input, next, seekPosition)
    }

    /** Goes to another place in the file: by reading on when it is near, and by asking for it when it is not. */
    private fun moveOn(input: ExtractorInput, to: Long, seekPosition: PositionHolder): Int {
        val ahead = to - input.position
        if (ahead in 0..65_536) {
            input.skipFully(ahead.toInt())
            return Extractor.RESULT_CONTINUE
        }
        seekPosition.position = to
        return Extractor.RESULT_SEEK
    }

    private fun common(body: ByteArray): Samples {
        val channels = uint16(body, 0)
        val bits = uint16(body, 6)
        // The sample rate is an eighty-bit float.
        val exponent = (uint16(body, 8) and 0x7FFF) - 16383
        val mantissa = (uint32(body, 10) shl 32) or uint32(body, 14)
        val rate = if (exponent in 0..30) (mantissa ushr (63 - exponent)).toInt() else 0
        val packing = if (body.size >= 22) name(body, 18) else "NONE"
        val kind = when (packing) {
            "NONE", "twos", "in24", "in32" -> Kind.highFirst
            "sowt" -> Kind.lowFirst
            "fl32", "FL32", "fl64", "FL64" -> Kind.float
            else -> throw ParserException.createForUnsupportedContainerFeature("An AIFF file whose sound is packed as $packing.")
        }
        val bytes = when (packing) {
            "in24" -> 3
            "in32", "fl32", "FL32" -> 4
            "fl64", "FL64" -> 8
            else -> (bits + 7) / 8
        }
        if (channels !in 1..32 || rate <= 0 || bytes !in 1..8 || (kind != Kind.float && bytes > 4)) {
            throw ParserException.createForMalformedContainer("An AIFF file with $channels channels of $bits bits at $rate Hz.", null)
        }
        return Samples(rate, channels, uint32(body, 2), bytes, kind)
    }

    private fun tell() {
        val samples = samples ?: return
        // What is said of the number of frames counts when there is that much sound.
        val said = start + samples.frames * samples.frame
        if (samples.frames > 0 && (end == C.LENGTH_UNSET.toLong() || said < end)) end = said
        // A tenth of a second at a time.
        piece = ByteArray(max(1, samples.rate / 10) * samples.frame)
        track.format(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setAverageBitrate(samples.rate * samples.channels * samples.handedBytes * 8)
                .setPeakBitrate(samples.rate * samples.channels * samples.handedBytes * 8)
                .setMaxInputSize(piece.size / samples.bytes * samples.handedBytes)
                .setChannelCount(samples.channels)
                .setSampleRate(samples.rate)
                .setPcmEncoding(samples.encoding)
                .build(),
        )
        output.seekMap(
            if (end == C.LENGTH_UNSET.toLong()) {
                SeekMap.Unseekable(C.TIME_UNSET)
            } else {
                ConstantBitrateSeekMap(end, start, samples.rate * samples.frame * 8, samples.frame)
            },
        )
        told = true
    }

    // MARK: The sound

    private fun readSound(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val samples = samples ?: return Extractor.RESULT_END_OF_INPUT
        if (input.position < start || (filled == 0 && frames == 0L && input.position != start)) {
            return moveOn(input, start, seekPosition)
        }
        val left = if (end == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else end - input.position
        val wanted = min(left, (piece.size - filled).toLong()).toInt()
        val read = if (wanted > 0) input.read(piece, filled, wanted) else C.RESULT_END_OF_INPUT
        if (read != C.RESULT_END_OF_INPUT) {
            filled += read
            if (filled < piece.size) return Extractor.RESULT_CONTINUE
        }
        handOn(samples)
        return if (read == C.RESULT_END_OF_INPUT) Extractor.RESULT_END_OF_INPUT else Extractor.RESULT_CONTINUE
    }

    /** Hands the piece to the player, as far as it holds whole frames. */
    private fun handOn(samples: Samples) {
        val count = filled / samples.frame
        filled = 0
        if (count == 0) return
        val size = turned(samples, count * samples.channels)
        track.sampleData(ParsableByteArray(piece, size), size)
        track.sampleMetadata(frames * C.MICROS_PER_SECOND / samples.rate, C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        frames += count
    }

    /** Turns the samples of the piece into what the player takes, where they lie, and says how many bytes they are. */
    private fun turned(samples: Samples, count: Int): Int {
        val bytes = samples.bytes
        if (samples.kind == Kind.float && bytes == 8) {
            val from = ByteBuffer.wrap(piece)
            val to = ByteBuffer.wrap(piece).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) to.putFloat(i * 4, from.getDouble(i * 8).toFloat())
        } else if (bytes == 1) {
            // Eight bits have a sign here, and none in what the player takes.
            for (i in 0 until count) piece[i] = (piece[i] + 128).toByte()
        } else if (samples.kind != Kind.lowFirst) {
            for (i in 0 until count) {
                var low = i * bytes
                var high = low + bytes - 1
                while (low < high) {
                    val byte = piece[low]
                    piece[low++] = piece[high]
                    piece[high--] = byte
                }
            }
        }
        return count * samples.handedBytes
    }

    private fun name(bytes: ByteArray, at: Int) = String(bytes, at, 4, Charsets.ISO_8859_1)

    private fun uint16(bytes: ByteArray, at: Int): Int = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    private fun uint32(bytes: ByteArray, at: Int): Long = (uint16(bytes, at).toLong() shl 16) or uint16(bytes, at + 2).toLong()
}

/**
 * How loud an AIFF file is, for Sound Check, which hears every other kind of file through the
 * phone's own decoders. `open` opens the file at a place in it. Null when it is no AIFF file.
 */
@OptIn(UnstableApi::class)
internal fun aiffLoudness(open: (Long) -> ExtractorInput): LoudnessMeter? {
    val aiff = AiffExtractor()
    var input = open(0)
    if (!aiff.sniff(input)) return null
    input.resetPeekPosition()
    val listener = Listener()
    aiff.init(listener)
    val place = PositionHolder()
    while (true) {
        when (aiff.read(input, place)) {
            Extractor.RESULT_END_OF_INPUT -> return listener.meter
            Extractor.RESULT_SEEK -> input = open(place.position)
        }
    }
}

/** Takes the sound from the extractor in the player's place, and measures it. */
@OptIn(UnstableApi::class)
private class Listener : ExtractorOutput, TrackOutput {
    var meter: LoudnessMeter? = null
        private set
    private var encoding = C.ENCODING_PCM_16BIT

    override fun track(id: Int, type: Int): TrackOutput = this
    override fun endTracks() {}
    override fun seekMap(seekMap: SeekMap) {}

    override fun format(format: Format) {
        encoding = format.pcmEncoding
        meter = LoudnessMeter(format.sampleRate.toDouble(), format.channelCount)
    }

    override fun sampleData(data: ParsableByteArray, length: Int, part: Int) {
        val from = ByteBuffer.wrap(data.data, data.position, length).slice().order(ByteOrder.LITTLE_ENDIAN)
        val bytes = when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4
        }
        meter?.add(
            FloatArray(length / bytes) {
                when (encoding) {
                    C.ENCODING_PCM_8BIT -> ((from.get(it).toInt() and 0xFF) - 128) / 128f
                    C.ENCODING_PCM_16BIT -> from.getShort(it * 2) / 32_768f
                    C.ENCODING_PCM_24BIT -> (from.get(it * 3 + 2) * 65_536 + (from.getShort(it * 3).toInt() and 0xFFFF)) / 8_388_608f
                    C.ENCODING_PCM_32BIT -> from.getInt(it * 4) / 2_147_483_648f
                    else -> from.getFloat(it * 4)
                }
            },
        )
        data.skipBytes(length)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int =
        throw UnsupportedOperationException()

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {}
}
