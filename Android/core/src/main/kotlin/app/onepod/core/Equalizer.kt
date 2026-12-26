package app.onepod.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Equalizer.swift.

/** One second-order filter, as audio software has them: a bump, a shelf or a cut at a frequency. */
data class Biquad(
    val b0: Double = 1.0,
    val b1: Double = 0.0,
    val b2: Double = 0.0,
    val a1: Double = 0.0,
    val a2: Double = 0.0,
) {
    /** How much a tone of some frequency is raised: 1 leaves it as it is. Swift's `response(at:rate:)`. */
    fun response(frequency: Double, rate: Double): Double {
        val w = 2 * PI * frequency / rate
        fun size(c0: Double, c1: Double, c2: Double): Double {
            val re = c0 + c1 * cos(w) + c2 * cos(2 * w)
            val im = c1 * sin(w) + c2 * sin(2 * w)
            return sqrt(re * re + im * im)
        }
        return size(b0, b1, b2) / size(1.0, a1, a2)
    }

    companion object {
        /** Raises or lowers what is around a frequency, by a gain in decibels. */
        fun peak(frequency: Double, gain: Double, q: Double, rate: Double): Biquad {
            val w = 2 * PI * frequency / rate
            val alpha = sin(w) / (2 * q)
            val a = 10.0.pow(gain / 40)
            val a0 = 1 + alpha / a
            return Biquad(b0 = (1 + alpha * a) / a0, b1 = -2 * cos(w) / a0, b2 = (1 - alpha * a) / a0, a1 = -2 * cos(w) / a0, a2 = (1 - alpha / a) / a0)
        }
    }
}

/** The sound settings under Settings › EQ, each a gain in decibels for ten frequencies an octave apart. */
@Serializable
enum class EqualizerPreset(val title: String, val gains: List<Double>) {
    off("Off", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
    acoustic("Acoustic", listOf(4.0, 4.0, 3.0, 1.0, 1.5, 1.5, 3.0, 3.5, 3.0, 2.0)),
    bassBooster("Bass Booster", listOf(6.0, 5.0, 4.0, 2.5, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
    bassReducer("Bass Reducer", listOf(-6.0, -5.0, -4.0, -2.5, -1.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
    classical("Classical", listOf(4.0, 3.5, 3.0, 2.0, -1.0, -1.0, 0.0, 2.0, 3.0, 3.5)),
    dance("Dance", listOf(4.0, 6.0, 4.5, 0.0, 1.5, 3.0, 4.5, 4.0, 3.0, 0.0)),
    electronic("Electronic", listOf(4.0, 3.5, 1.0, 0.0, -2.0, 2.0, 1.0, 1.5, 4.0, 4.5)),
    hipHop("Hip-Hop", listOf(5.0, 4.0, 1.5, 3.0, -1.0, -1.0, 1.5, -0.5, 2.0, 3.0)),
    jazz("Jazz", listOf(4.0, 3.0, 1.5, 2.0, -1.5, -1.5, 0.0, 1.5, 3.0, 3.5)),
    loudness("Loudness", listOf(6.0, 4.0, 1.0, 0.0, -1.0, 0.0, 0.0, 1.0, 4.0, 5.0)),
    pop("Pop", listOf(-1.5, -1.0, 0.0, 2.0, 4.0, 4.0, 2.0, 0.0, -1.0, -1.5)),
    rnb("R&B", listOf(3.0, 6.0, 5.0, 1.5, -2.0, -1.5, 2.0, 2.5, 3.0, 3.5)),
    rock("Rock", listOf(5.0, 4.0, 3.0, 1.5, -0.5, -1.0, 0.5, 2.5, 3.5, 4.5)),
    smallSpeakers("Small Speakers", listOf(5.5, 4.5, 3.5, 2.5, 1.5, 0.0, -1.5, -2.5, -3.5, -4.0)),
    spokenWord("Spoken Word", listOf(-3.5, -0.5, 0.0, 0.5, 3.5, 4.5, 4.5, 4.0, 2.5, 0.0)),
    trebleBooster("Treble Booster", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2.5, 4.0, 5.0, 6.0)),
    trebleReducer("Treble Reducer", listOf(0.0, 0.0, 0.0, 0.0, 0.0, -1.0, -2.5, -4.0, -5.0, -6.0)),
    vocalBooster("Vocal Booster", listOf(-1.5, -3.0, -3.0, 1.5, 3.5, 3.5, 3.0, 1.5, 0.0, -1.5)),
    ;

    /** The filters for sound of some sample rate. A band the rate has no room for is left out. */
    fun filters(rate: Double): List<Biquad> =
        frequencies.zip(gains).filter { (frequency, gain) -> gain != 0.0 && frequency < rate * 0.45 }
            .map { (frequency, gain) -> Biquad.peak(frequency, gain = gain, q = 1.1, rate = rate) }

    /**
     * How far the whole is turned down first. Music is recorded up to full scale, and a raised band
     * would go over it and crackle.
     */
    fun headroom(rate: Double): Double {
        val filters = filters(rate)
        if (filters.isEmpty()) return 1.0
        var most = 1.0
        var frequency = 20.0
        while (frequency < minOf(20_000.0, rate / 2)) {
            most = maxOf(most, filters.fold(1.0) { all, filter -> all * filter.response(frequency, rate) })
            frequency *= 1.06
        }
        return 1 / most
    }

    companion object {
        val frequencies: List<Double> = listOf(32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    }
}

/**
 * Runs sound through some filters, a buffer at a time. It takes no memory while it works, so it can
 * be used where the sound is played.
 */
class FilterBank(filters: List<Biquad>, private val gain: Double = 1.0, channels: Int) {
    private val filters = filters.toTypedArray()
    private val channels = maxOf(1, channels)

    /** Two numbers for each filter in each channel: what is left of the sound before. */
    private val state = DoubleArray(this.filters.size * this.channels * 2)

    constructor(preset: EqualizerPreset, rate: Double, channels: Int) :
        this(preset.filters(rate), gain = preset.headroom(rate), channels = channels)

    /**
     * [stride] is how far apart a channel's samples are: the number of channels where they are mixed
     * in turn. [start] is where the first of them is, for which Swift is handed a pointer moved there.
     */
    fun process(samples: FloatArray, count: Int, channel: Int, stride: Int = 1, start: Int = 0) {
        if (channel >= channels) return
        if (gain != 1.0) {
            for (i in 0 until count) samples[start + i * stride] = (samples[start + i * stride] * gain).toFloat()
        }
        for (index in filters.indices) {
            val f = filters[index]
            val kept = (channel * filters.size + index) * 2
            var z1 = state[kept]
            var z2 = state[kept + 1]
            for (i in 0 until count) {
                val x = samples[start + i * stride].toDouble()
                val y = f.b0 * x + z1
                z1 = f.b1 * x - f.a1 * y + z2
                z2 = f.b2 * x - f.a2 * y
                samples[start + i * stride] = y.toFloat()
            }
            state[kept] = z1
            state[kept + 1] = z2
        }
    }
}

/**
 * How loud a recording sounds, measured the way broadcasters do it (ITU-R BS.1770): the sound is
 * weighted as ears hear it, and quiet stretches do not count. Kept by whoever measures one
 * recording, so it is a class with its own state where Swift has a struct.
 */
class LoudnessMeter(rate: Double, channels: Int) {
    private val channels = maxOf(1, channels)
    private val weights: FilterBank

    /** Loudness is taken over 0.4 seconds, every 0.1 seconds. */
    private val hop = maxOf(1, (rate / 10).toInt())
    private var sum = 0.0
    private var held = 0
    private val hops = ArrayList<Double>()

    /** What the two weighting filters are made from. */
    private class Shape(frequency: Double, q: Double, rate: Double) {
        val k = tan(PI * frequency / rate)
        val damp = k / q
        val a0 = 1 + k / q + k * k
        val a1 = 2 * (k * k - 1) / a0
        val a2 = (1 - damp + k * k) / a0
    }

    init {
        val head = Shape(1681.974450955533, 0.7071752369554196, rate)
        val high = 10.0.pow(3.999843853973347 / 20)
        val mid = high.pow(0.4996667741545416)
        val low = Shape(38.13547087602444, 0.5003270373238773, rate)
        weights = FilterBank(
            listOf(
                Biquad(
                    b0 = (high + mid * head.damp + head.k * head.k) / head.a0,
                    b1 = 2 * (head.k * head.k - high) / head.a0,
                    b2 = (high - mid * head.damp + head.k * head.k) / head.a0,
                    a1 = head.a1,
                    a2 = head.a2,
                ),
                Biquad(b0 = 1.0, b1 = -2.0, b2 = 1.0, a1 = low.a1, a2 = low.a2),
            ),
            channels = this.channels,
        )
    }

    /** Takes in more sound, its channels in turn. The samples are changed. */
    fun add(samples: FloatArray) {
        val frames = samples.size / channels
        for (channel in 0 until channels) weights.process(samples, count = frames, channel = channel, stride = channels, start = channel)
        for (frame in 0 until frames) {
            for (channel in 0 until channels) {
                val x = samples[frame * channels + channel].toDouble()
                sum += x * x
            }
            held += 1
            if (held == hop) {
                hops += sum / hop
                sum = 0.0
                held = 0
            }
        }
    }

    /** The loudness so far in LUFS, or null for silence and for less than 0.4 seconds. */
    val loudness: Double?
        get() {
            if (hops.size < 4) return null
            fun level(power: Double): Double = -0.691 + 10 * log10(maxOf(power, 1e-12))
            val blocks = (3 until hops.size).map { (hops[it] + hops[it - 1] + hops[it - 2] + hops[it - 3]) / 4 }.filter { level(it) > -70 }
            if (blocks.isEmpty()) return null
            val floor = level(blocks.average()) - 10
            return level(blocks.filter { level(it) > floor }.average())
        }

    companion object {
        /** What songs are brought down to, in LUFS. Those that are quieter are left as they are. */
        const val target = -18.0

        /** How far to turn a song down, 1 being as recorded. */
        fun gain(loudness: Double): Double = minOf(1.0, 10.0.pow((target - loudness) / 20))
    }
}
