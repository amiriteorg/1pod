package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/Marquee.swift.

/**
 * A line too long for the space it is shown in, read by sliding it past.
 *
 * It waits, moves left at a steady pace with a soft start and a soft stop, and comes round to
 * where it began: the line is drawn twice, `gap` apart, so the end of one lap looks exactly
 * like the start of the next.
 */
data class Marquee(
    /** Width of the whole line. */
    val text: Double,
    /** Width it is shown in. */
    val box: Double,
    /** Space between the end of the line and its second copy. */
    val gap: Double,
    /** Points a second, once it is moving. */
    val speed: Double,
    /** Seconds it stands still at the start of every lap. */
    val hold: Double = 1.0,
    /** Seconds it takes to reach its pace, and to leave it. */
    val ramp: Double = 0.35,
) {
    val overflows: Boolean get() = text.isFinite() && box.isFinite() && box > 0 && text > box + 0.5

    /** How far one lap carries the line. */
    val lap: Double get() = text + swiftMax(0.0, gap)

    /** How far the line has moved left, `seconds` after it came to rest on screen. */
    fun offset(seconds: Double): Double {
        if (!overflows || !(speed > 0) || !seconds.isFinite() || !(seconds > 0)) return 0.0
        val distance = lap
        val soft = swiftMin(swiftMax(0.0, ramp), distance / speed)
        val travel = distance / speed + soft
        val period = swiftMax(0.0, hold) + travel
        // Swift's truncatingRemainder, which is Kotlin's % on doubles.
        val moving = seconds % period - swiftMax(0.0, hold)
        if (!(moving > 0)) return 0.0
        if (soft > 0 && moving < soft) return 0.5 * speed * moving * moving / soft
        if (moving <= travel - soft) return 0.5 * speed * soft + speed * (moving - soft)
        val left = travel - moving
        return distance - (if (soft > 0) 0.5 * speed * left * left / soft else 0.0)
    }
}
