package app.onepod.player

import android.content.Context
import android.media.AudioFormat as PCMFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.extractor.DefaultExtractorInput
import app.onepod.core.EqualizerPreset
import app.onepod.core.FilterBank
import app.onepod.core.LoudnessMeter
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

// Ported from iOS/1Pod/SoundShaping.swift. The iPhone's EqualizerTap, which it puts on each song,
// is one step in the way the player's sound takes here, for all that it plays.

/** Media3's own renderers, with the equalizer on the way to the speaker. */
@OptIn(UnstableApi::class)
internal class ShapedRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf(EqualizerProcessor { PlaybackHub.equalizer }))
            .build()
}

/**
 * The equalizer at work on what the player plays. It is always in line, so that one can be chosen
 * in the middle of a song; with it off, the sound passes as it is, bit for bit.
 */
@OptIn(UnstableApi::class)
internal class EqualizerProcessor(private val preset: () -> EqualizerPreset) : BaseAudioProcessor() {
    /** The setting `bank` was made for, and the sound it was made for. */
    private var made: EqualizerPreset? = null
    private var madeFor: AudioProcessor.AudioFormat? = null
    private var bank: FilterBank? = null
    private var samples = FloatArray(0)

    /** The player hands over 16-bit sound, or floats where it is told to. Anything else is left alone. */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val bank = current()
        if (bank == null) out.put(inputBuffer) else shape(bank, inputBuffer, out)
        out.flip()
    }

    private fun current(): FilterBank? {
        val wanted = preset()
        if (wanted != made || inputAudioFormat != madeFor) {
            made = wanted
            madeFor = inputAudioFormat
            bank = if (wanted == EqualizerPreset.off) null else FilterBank(wanted, inputAudioFormat.sampleRate.toDouble(), inputAudioFormat.channelCount)
        }
        return bank
    }

    private fun shape(bank: FilterBank, input: ByteBuffer, out: ByteBuffer) {
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val channels = inputAudioFormat.channelCount
        val count = input.remaining() / (if (float) 4 else 2)
        if (samples.size < count) samples = FloatArray(count)
        for (i in 0 until count) samples[i] = if (float) input.getFloat() else input.getShort() / 32768f
        for (channel in 0 until channels) bank.process(samples, count = count / channels, channel = channel, stride = channels, start = channel)
        for (i in 0 until count) {
            if (float) out.putFloat(samples[i]) else out.putShort((samples[i] * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
        }
    }
}

/**
 * How loud each song is, so Sound Check can play them all alike. A song is measured once, before or
 * as it first plays, and what was found is kept. Runs on the main thread.
 */
class SoundCheck internal constructor(
    root: File,
    private val scope: CoroutineScope,
    /** Reads a song through, off the main thread. Null when it could not be read to its end. */
    private val loudness: suspend (String) -> Double?,
) {
    constructor(context: Context, root: File) : this(root, mainScope(), { url -> withContext(readers) { loudness(context, url) } })

    /** Loudness in LUFS, by the name of the song's file. */
    private var known: Map<String, Double>
    private val measuring = HashSet<String>()
    private val file = File(root, "loudness.json")

    /** A song was measured. */
    var onMeasured: ((String) -> Unit)? = null

    init {
        known = try {
            Json.decodeFromString(saved, file.readText())
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** How far to turn a song down. A song not measured yet plays as recorded until it is. */
    fun gain(url: String): Float = known[key(url)]?.let { LoudnessMeter.gain(it).toFloat() } ?: 1f

    fun measure(url: String) {
        val key = key(url)
        if (!isOnPhone(url) || key in known || !measuring.add(key)) return
        scope.launch {
            val found = loudness(url)
            measuring.remove(key)
            if (found == null) return@launch
            known = known + (key to found)
            writeAtomically(file, Json.encodeToString(saved, known).toByteArray(Charsets.UTF_8))
            onMeasured?.invoke(url)
        }
    }

    private companion object {
        val saved = MapSerializer(String.serializer(), Double.serializer())

        /** One song is read at a time, so the phone is not kept busy while it plays. */
        val readers = Dispatchers.Default.limitedParallelism(1)

        /** The app's own files are named by the song's id. The phone's own songs go by their whole address. */
        fun key(url: String): String = if (url.startsWith("file:")) url.substringAfterLast('/') else url
    }
}

/** Whether an address is a file on the phone or a song of its own music library, and not a stream. */
internal fun isOnPhone(url: String): Boolean = url.startsWith("file:") || url.startsWith("content:")

/** Silence, which has no loudness, counts as very quiet. */
private suspend fun loudness(context: Context, url: String): Double? = try {
    val heard = aiff(context, url) ?: decode(context, url) { rate, channels -> LoudnessMeter(rate.toDouble(), channels) }
    heard?.let { it.loudness ?: -70.0 }
} catch (_: java.io.IOException) {
    null
} catch (_: IllegalStateException) {
    // The decoder gave up, or there is none for it. Cancelling is one as well.
    currentCoroutineContext().ensureActive()
    null
} catch (_: IllegalArgumentException) {
    null
}

/** Reads an AIFF file, which the phone has no reader for. Null for every other kind of file. */
@OptIn(UnstableApi::class)
private fun aiff(context: Context, url: String): LoudnessMeter? {
    val source = DefaultDataSource.Factory(context).createDataSource()
    try {
        return aiffLoudness { at ->
            source.close()
            val left = source.open(DataSpec(url.toUri(), at, C.LENGTH_UNSET.toLong()))
            DefaultExtractorInput(source, at, if (left == C.LENGTH_UNSET.toLong()) left else at + left)
        }
    } finally {
        source.close()
    }
}

/** Decodes the sound of a file into the meter that `meter` makes once the decoder says what comes. */
private suspend fun decode(context: Context, url: String, meter: (Int, Int) -> LoudnessMeter): LoudnessMeter? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, url.toUri(), null)
        val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME) ?: return null)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            return drain(extractor, codec, meter)
        } finally {
            codec.release()
        }
    } finally {
        extractor.release()
    }
}

private suspend fun drain(extractor: MediaExtractor, codec: MediaCodec, make: (Int, Int) -> LoudnessMeter): LoudnessMeter? {
    var meter: LoudnessMeter? = null
    var float = false
    var allRead = false
    val info = MediaCodec.BufferInfo()
    var idle = 0
    // A decoder that says nothing for ten seconds is taken to be stuck.
    while (idle < 1000) {
        currentCoroutineContext().ensureActive()
        if (!allRead) {
            val slot = codec.dequeueInputBuffer(0)
            if (slot >= 0) {
                val size = codec.getInputBuffer(slot)?.let { extractor.readSampleData(it, 0) } ?: -1
                if (size < 0) {
                    codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    allRead = true
                } else {
                    codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
                idle = 0
            }
        }
        val slot = codec.dequeueOutputBuffer(info, 10_000)
        if (slot < 0) {
            idle += 1
            continue
        }
        idle = 0
        if (info.size > 0) {
            if (meter == null) {
                val format = codec.outputFormat
                float = format.containsKey(MediaFormat.KEY_PCM_ENCODING) && format.getInteger(MediaFormat.KEY_PCM_ENCODING) == PCMFormat.ENCODING_PCM_FLOAT
                meter = make(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            }
            codec.getOutputBuffer(slot)?.let { buffer ->
                buffer.position(info.offset).limit(info.offset + info.size)
                meter.add(floats(buffer, float))
            }
        }
        codec.releaseOutputBuffer(slot, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return meter
    }
    return null
}

private fun floats(buffer: ByteBuffer, float: Boolean): FloatArray {
    if (float) return buffer.asFloatBuffer().let { from -> FloatArray(from.remaining()).also { from.get(it) } }
    val from = buffer.asShortBuffer()
    return FloatArray(from.remaining()) { from.get(it) / 32768f }
}
