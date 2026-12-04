package app.onepod.player

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What the wheel feels and sounds like. Ported from iOS/1Pod/Haptics.swift.
 *
 * Each detent is a sharp transient with a soft body a few milliseconds behind it, which reads as a
 * part moving rather than a buzz. Turning slowly lands every detent hard. Turning fast lightens and
 * sharpens them so they run together like a ratchet.
 *
 * Core Haptics plays transients of a given intensity and sharpness. Android plays primitives
 * (`VibrationEffect.Composition`), each at a scale, so every transient becomes the primitive closest
 * to its sharpness, at its intensity times `strength`. A continuous event becomes a soft low tick.
 * Phones whose vibrator lacks those primitives fall back to the predefined effects, as the iPhone
 * falls back to the UIKit generators.
 *
 * To watch it fire, `adb shell setprop log.tag.Haptics DEBUG` and read logcat.
 */
class Haptics(context: Context) {
    /** Multiplies the intensity of everything played. Set from Settings › Haptic strength. */
    var strength: Float = 0.78f

    private val vibrator: Vibrator? = vibratorOf(context)
    /** The low tick and the thud came in Android 12, so compositions are played from there. */
    private val composes: Boolean = vibrator != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && primitivesSupported(vibrator)
    /** How long each primitive lasts, so the next one can start where the iPhone's would. */
    private val durations: Map<Int, Int> = if (composes) primitiveDurations(vibrator!!) else emptyMap()
    private var lastTick = 0L
    private var clickPool: SoundPool? = null
    private var clickSound = 0
    private var clickReady = false

    init {
        prepareClick(context)
    }

    /** One wheel detent. */
    fun tick() {
        val now = SystemClock.uptimeMillis()
        val gap = (now - lastTick) / 1000.0
        lastTick = now
        val speed = min(1.0, max(0.0, (0.13 - gap) / 0.10)).toFloat()
        if (!composes) {
            fallback("tick", VibrationEffect.EFFECT_TICK)
            return
        }
        play(
            "tick",
            transient(intensity = 0.92f - 0.42f * speed, sharpness = 0.74f + 0.24f * speed, at = 0.0),
            transient(intensity = 0.34f - 0.20f * speed, sharpness = 0.18f, at = 0.011),
        )
    }

    /** The dome under the center or a wheel button going down. */
    fun press() {
        if (!composes) {
            fallback("press", VibrationEffect.EFFECT_HEAVY_CLICK)
            return
        }
        play(
            "press",
            transient(intensity = 1.0f, sharpness = 0.42f, at = 0.0),
            continuous(intensity = 0.42f, sharpness = 0.12f, at = 0.004, duration = 0.034),
        )
    }

    /** The dome coming back up. */
    fun release() {
        if (!composes) {
            fallback("release", VibrationEffect.EFFECT_TICK)
            return
        }
        play("release", transient(intensity = 0.62f, sharpness = 0.88f, at = 0.0))
    }

    /** A wheel button pressed and let go as one tap. */
    fun button() {
        if (!composes) {
            fallback("button", VibrationEffect.EFFECT_CLICK)
            return
        }
        play(
            "button",
            transient(intensity = 0.95f, sharpness = 0.5f, at = 0.0),
            transient(intensity = 0.5f, sharpness = 0.9f, at = 0.05),
        )
    }

    /** The end of a list: the wheel turns but nothing moves. */
    fun bump() {
        if (!composes) {
            fallback("bump", VibrationEffect.EFFECT_TICK)
            return
        }
        play(
            "bump",
            transient(intensity = 0.8f, sharpness = 0.1f, at = 0.0),
            continuous(intensity = 0.3f, sharpness = 0.05f, at = 0.01, duration = 0.07),
        )
    }

    /** Two curtains of a small shutter. */
    fun shutter() {
        if (!composes) {
            fallback("shutter", VibrationEffect.EFFECT_HEAVY_CLICK)
            return
        }
        play(
            "shutter",
            transient(intensity = 1.0f, sharpness = 1.0f, at = 0.0),
            continuous(intensity = 0.5f, sharpness = 0.3f, at = 0.01, duration = 0.05),
            transient(intensity = 0.85f, sharpness = 0.7f, at = 0.09),
        )
    }

    /** The click from the player's own speaker. It mixes with the music and does not stop it. */
    fun click() {
        val pool = clickPool ?: return
        if (!clickReady) return
        pool.play(clickSound, 0.6f, 0.6f, 1, 0, 1f)
        log("click")
    }

    // MARK: Engine

    /** One event of a pattern: a primitive at a scale, `at` seconds after the pattern starts. */
    private data class Event(val primitive: Int, val scale: Float, val at: Double)

    private fun transient(intensity: Float, sharpness: Float, at: Double): Event {
        val level = max(0f, min(1f, intensity * strength))
        return Event(Pattern.transientPrimitive(intensity, max(0f, min(1f, sharpness))), level, at)
    }

    /** A short continuous buzz has no primitive of its own. A soft low tick is the closest. */
    @Suppress("UNUSED_PARAMETER")
    private fun continuous(intensity: Float, sharpness: Float, at: Double, duration: Double): Event =
        Event(Pattern.LOW_TICK, max(0f, min(1f, intensity * strength)), at)

    private fun play(name: String, vararg events: Event) {
        val vibrator = vibrator ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val composition = VibrationEffect.startComposition()
        var playing = 0.0
        var added = 0
        for (event in events) {
            if (event.scale <= 0f) continue
            // A primitive's delay counts from the end of the one before it, not from the start.
            val delay = max(0, ((event.at - playing) * 1000).toInt())
            composition.addPrimitive(event.primitive, event.scale, delay)
            playing += delay / 1000.0 + (durations[event.primitive] ?: 0) / 1000.0
            added += 1
        }
        if (added == 0) return
        vibrate(vibrator, composition.compose())
        log("$name ${events.joinToString { "${Pattern.name(it.primitive)}×%.2f@%.0fms".format(it.scale, it.at * 1000) }}")
    }

    private fun fallback(name: String, effect: Int) {
        val vibrator = vibrator ?: return
        vibrate(vibrator, VibrationEffect.createPredefined(effect))
        log("$name predefined $effect")
    }

    private fun vibrate(vibrator: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        }
    }

    private fun log(text: String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, text)
    }

    // MARK: Click

    /** Twelve milliseconds: two partials and a grain of noise, all decaying fast. */
    private fun prepareClick(context: Context) {
        runCatching {
            val file = File(context.cacheDir, "click.wav")
            val wav = clickWAV()
            if (!file.exists() || file.length() != wav.size.toLong()) file.writeBytes(wav)
            val pool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            pool.setOnLoadCompleteListener { _, _, status -> clickReady = status == 0 }
            clickSound = pool.load(file.path, 1)
            clickPool = pool
        }
    }

    companion object {
        private const val TAG = "Haptics"

        private fun vibratorOf(context: Context): Vibrator? {
            val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            return found?.takeIf { it.hasVibrator() }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun primitivesSupported(vibrator: Vibrator): Boolean =
            vibrator.areAllPrimitivesSupported(*Pattern.used)

        @RequiresApi(Build.VERSION_CODES.S)
        private fun primitiveDurations(vibrator: Vibrator): Map<Int, Int> {
            val durations = vibrator.getPrimitiveDurations(*Pattern.used)
            return Pattern.used.indices.associate { Pattern.used[it] to durations[it] }
        }

        /** The click, as a 16-bit mono WAV at 44.1 kHz, made the way the iPhone makes it. */
        fun clickWAV(): ByteArray {
            val rate = 44_100.0
            val count = (rate * 0.012).toInt()
            var noise = 0x1F2E3D4Cu
            val samples = ByteArrayOutputStream(count * 2)
            for (index in 0 until count) {
                val t = index / rate
                noise = noise * 1_664_525u + 1_013_904_223u
                val grain = ((noise shr 8).toDouble() / (1 shl 24).toDouble() - 0.5) * exp(-t * 1500) * 0.6
                val tone = sin(2 * PI * 3900 * t) * 0.62 + sin(2 * PI * 6700 * t) * 0.24
                val value = (tone * exp(-t * 560) + grain) * 0.8
                val sample = (max(-1.0, min(1.0, value)) * Short.MAX_VALUE).toInt()
                samples.write(sample and 0xFF)
                samples.write((sample shr 8) and 0xFF)
            }
            val data = samples.toByteArray()
            val wav = ByteArrayOutputStream(44 + data.size)
            fun u32(value: Long) { for (shift in 0 until 4) wav.write(((value shr (8 * shift)) and 0xFF).toInt()) }
            fun u16(value: Int) { wav.write(value and 0xFF); wav.write((value shr 8) and 0xFF) }
            wav.write("RIFF".toByteArray())
            u32(36L + data.size)
            wav.write("WAVEfmt ".toByteArray())
            u32(16)
            u16(1)
            u16(1)
            u32(rate.toLong())
            u32(rate.toLong() * 2)
            u16(2)
            u16(16)
            wav.write("data".toByteArray())
            u32(data.size.toLong())
            wav.write(data)
            return wav.toByteArray()
        }
    }
}

/**
 * Which composition primitive stands for a Core Haptics transient. Sharp ones are clicks, and a
 * light sharp one is the tick Android keeps for repeated feedback, which is what a fast-turning
 * wheel's detents become. Dull ones are low ticks, and a strong dull one a thud.
 */
@SuppressLint("InlinedApi")
internal object Pattern {
    // Compile-time constants, inlined, so plain JVM tests can use this object. They are played
    // only from Android 12, where all four exist.
    const val CLICK = VibrationEffect.Composition.PRIMITIVE_CLICK
    const val THUD = VibrationEffect.Composition.PRIMITIVE_THUD
    const val TICK = VibrationEffect.Composition.PRIMITIVE_TICK
    const val LOW_TICK = VibrationEffect.Composition.PRIMITIVE_LOW_TICK

    val used = intArrayOf(CLICK, THUD, TICK, LOW_TICK)

    fun transientPrimitive(intensity: Float, sharpness: Float): Int = when {
        sharpness < 0.3f -> if (intensity >= 0.7f) THUD else LOW_TICK
        intensity < 0.6f && sharpness >= 0.8f -> TICK
        else -> CLICK
    }

    fun name(primitive: Int): String = when (primitive) {
        CLICK -> "CLICK"
        THUD -> "THUD"
        TICK -> "TICK"
        LOW_TICK -> "LOW_TICK"
        else -> "$primitive"
    }
}
