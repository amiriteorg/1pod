package app.onepod.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.truncate

// Ported from Native/OnePodCore/Sources/OnePodCore/WheelGesture.swift. Angles are radians,
// measured as atan2 measures them, so a quarter turn clockwise on screen is +π/2. The stateful
// helpers here (WheelGesture, WheelSpin, WheelSession, TiltFilter) are each kept by one owner, so
// they are classes with their own state where Swift has structs.



/** Swift's `rounded(.toNearestOrAwayFromZero)`: halves go away from zero. */
private fun roundedAwayFromZero(value: Double): Double {
    val whole = truncate(value)
    return if (abs(value - whole) >= 0.5) whole + sign(value) else whole
}

/**
 * Turns a finger going round the ring into whole detents, 24 to a turn. Kept by one owner, a
 * WheelSession or a view.
 */
class WheelGesture(angle: Double) {
    var lastAngle: Double = angle
        private set
    var remainder: Double = 0.0
        private set
    var distance: Double = 0.0
        private set
    var moved: Boolean = false
        private set

    /** Swift's `rotate(to:)`. The detents passed since the last angle, negative going back. */
    fun rotate(to: Double): Int {
        var diff = to - lastAngle
        if (diff > PI) diff -= 2 * PI
        if (diff < -PI) diff += 2 * PI
        lastAngle = to
        remainder += diff
        distance += abs(diff)
        if (distance > dragThreshold) moved = true
        val steps = wholeSteps(remainder)
        if (steps != 0) {
            remainder -= steps.toDouble() * step
        }
        return steps
    }

    companion object {
        const val stops = 24
        const val step = PI / 12
        const val dragThreshold = 0.15

        private fun wholeSteps(remainder: Double): Int {
            val ratio = remainder / step
            val nearest = roundedAwayFromZero(ratio)
            if (abs(ratio - nearest) < 1e-9) return nearest.toInt()
            return ratio.toInt()
        }
    }
}

/**
 * How far a turn of the wheel goes through a long list. Turned slowly, a step is a row. Kept
 * turning fast, each step takes more and more rows, so the far end of a few thousand songs is some
 * turns away and not hundreds. Slowing down, turning back or resting gives the single rows back.
 */
class WheelSpin {
    /** Rows a step takes now. Above one the list is running. */
    var stride = 1
        private set

    /** Steps turned fast, all one way. A Long, as its square is taken and Swift's Int has 64 bits. */
    private var run = 0L
    private var direction = 0
    private var pace = 0.0
    private var last: Double? = null

    /** The rows some steps move through a list of [count], at a time in seconds that only goes up. */
    fun rows(steps: Int, count: Int, at: Double): Int {
        if (steps == 0) return 0
        val gap = last?.let { at - it } ?: Double.POSITIVE_INFINITY
        last = at
        if (gap > rest || steps.sign != direction) {
            run = 0
            pace = 0.0
        } else {
            // Steps come unevenly, so the pace is taken over the last few.
            pace += (abs(steps) / swiftMax(gap, 0.004) - pace) * 0.4
            run = if (pace >= fast) run + abs(steps) else run / 3
        }
        direction = steps.sign
        val most = minOf(maxOf(count / 100, 2), 40)
        stride = if (count > longList) minOf(most.toLong(), 1 + run * run / 300).toInt() else 1
        return steps * stride
    }

    companion object {
        /** Lists of up to this many rows always move a row a step. */
        const val longList = 40

        /** Steps a second from which the wheel counts as spinning: about half a turn. */
        internal const val fast = 13.0

        /** Seconds without a step after which it is at rest. */
        internal const val rest = 0.35
    }
}

data class WheelPoint(val angle: Double, val unitRadius: Double)

enum class WheelControl { menu, previous, next, play, select }

sealed interface WheelEvent {
    data class Down(val point: WheelPoint) : WheelEvent
    data class Move(val point: WheelPoint) : WheelEvent
    data class Up(val point: WheelPoint) : WheelEvent
}

data class WheelEffect(val steps: Int, val action: WheelControl?, val centerDown: Boolean)

/** One touch on the wheel, from down to up. Kept by the wheel's view. */
class WheelSession {
    private var hold: Hold? = null

    /** The touch held now. Private to the session, changed in place. */
    private class Hold(
        var gesture: WheelGesture?,
        var origin: WheelControl?,
        var dragged: Boolean,
        var onRing: Boolean,
    )

    fun send(event: WheelEvent, diameter: Double): WheelEffect = when (event) {
        is WheelEvent.Down -> begin(event.point, diameter)
        is WheelEvent.Move -> {
            if (hold == null) WheelEffect(steps = 0, action = null, centerDown = false) else advance(event.point)
        }
        is WheelEvent.Up -> finish(event.point, diameter)
    }

    private fun begin(point: WheelPoint, diameter: Double): WheelEffect {
        val onRing = point.unitRadius >= centerUnitRadius
        hold = Hold(
            gesture = if (onRing) WheelGesture(point.angle) else null,
            origin = control(point, diameter),
            dragged = false,
            onRing = onRing,
        )
        return WheelEffect(steps = 0, action = null, centerDown = !onRing)
    }

    private fun advance(point: WheelPoint): WheelEffect {
        val current = hold ?: return WheelEffect(steps = 0, action = null, centerDown = false)
        if (!current.onRing) {
            if (point.unitRadius < centerUnitRadius) {
                return WheelEffect(steps = 0, action = null, centerDown = true)
            }
            current.onRing = true
            current.dragged = true
            current.gesture = WheelGesture(point.angle)
            return WheelEffect(steps = 0, action = null, centerDown = false)
        }
        val gesture = current.gesture
        if (gesture == null) {
            current.gesture = WheelGesture(point.angle)
            return WheelEffect(steps = 0, action = null, centerDown = false)
        }
        val steps = gesture.rotate(point.angle)
        if (gesture.moved) current.dragged = true
        return WheelEffect(steps = steps, action = null, centerDown = false)
    }

    private fun finish(point: WheelPoint, diameter: Double): WheelEffect {
        val current = hold
        hold = null
        if (current == null || current.dragged) {
            return WheelEffect(steps = 0, action = null, centerDown = false)
        }
        val released = control(point, diameter)
        val action = if (current.origin == released) released else null
        return WheelEffect(steps = 0, action = action, centerDown = false)
    }

    companion object {
        const val centerUnitRadius = 0.18
    }
}

enum class WheelKey { up, down, left, right, escape, enter, space }

sealed interface WheelCommand {
    data class Steps(val steps: Int) : WheelCommand
    data class Control(val control: WheelControl) : WheelCommand
}

/** Swift's `command(for:)`. */
fun command(key: WheelKey): WheelCommand = when (key) {
    WheelKey.up -> WheelCommand.Steps(-1)
    WheelKey.down -> WheelCommand.Steps(1)
    WheelKey.left -> WheelCommand.Control(WheelControl.previous)
    WheelKey.right -> WheelCommand.Control(WheelControl.next)
    WheelKey.escape -> WheelCommand.Control(WheelControl.menu)
    WheelKey.enter -> WheelCommand.Control(WheelControl.select)
    WheelKey.space -> WheelCommand.Control(WheelControl.play)
}

/** Swift's `accessibilityLabel(for:)` for a control. */
fun accessibilityLabel(control: WheelControl): String = when (control) {
    WheelControl.menu -> "Menu or back"
    WheelControl.previous -> "Previous track or item"
    WheelControl.next -> "Next track or item"
    WheelControl.play -> "Play or pause"
    WheelControl.select -> "Select or switch seek mode"
}

/** Swift's `accessibilityLabel(for:)` for a key. */
fun accessibilityLabel(key: WheelKey): String = when (val command = command(key)) {
    is WheelCommand.Control -> accessibilityLabel(command.control)
    is WheelCommand.Steps -> if (command.steps < 0) "Move up" else "Move down"
}

enum class SensoryOutput { selectionTick, centerImpact, click }

fun sensoryOutputs(haptic: HapticCue?, click: Boolean): List<SensoryOutput> {
    val outputs = mutableListOf<SensoryOutput>()
    when (haptic) {
        HapticCue.selection -> outputs += SensoryOutput.selectionTick
        HapticCue.centerPress -> outputs += SensoryOutput.centerImpact
        null -> {}
    }
    if (click) outputs += SensoryOutput.click
    return outputs
}

data class WheelTarget(
    val control: WheelControl,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
)

fun wheelTargets(diameter: Double): List<WheelTarget> {
    val specs = listOf(
        WheelTarget(WheelControl.menu, 0.31, 0.00, 0.38, 0.26),
        WheelTarget(WheelControl.previous, 0.00, 0.36, 0.25, 0.28),
        WheelTarget(WheelControl.next, 0.75, 0.36, 0.25, 0.28),
        WheelTarget(WheelControl.play, 0.31, 0.74, 0.38, 0.26),
        WheelTarget(WheelControl.select, 0.32, 0.32, 0.36, 0.36),
    )
    return specs.map { spec ->
        fittedTarget(
            control = spec.control,
            x = spec.x * diameter,
            y = spec.y * diameter,
            width = spec.width * diameter,
            height = spec.height * diameter,
            diameter = diameter,
        )
    }
}

/** Swift's `control(at:diameter:)`: the control under a point, the nearest when targets overlap. */
fun control(point: WheelPoint, diameter: Double): WheelControl? {
    if (!(diameter > 0)) return null
    if (point.unitRadius < WheelSession.centerUnitRadius) return WheelControl.select
    val x = diameter * (0.5 + cos(point.angle) * point.unitRadius)
    val y = diameter * (0.5 + sin(point.angle) * point.unitRadius)
    val hits = wheelTargets(diameter).filter { target ->
        target.control != WheelControl.select &&
            x >= target.x &&
            y >= target.y &&
            x < target.x + target.width &&
            y < target.y + target.height
    }
    // As Swift's min(by:): the first of the nearest.
    var nearest: WheelTarget? = null
    for (hit in hits) {
        val best = nearest
        if (best == null || distanceSquared(hit, x, y) < distanceSquared(best, x, y)) nearest = hit
    }
    return nearest?.control
}

private fun fittedTarget(
    control: WheelControl,
    x: Double,
    y: Double,
    width: Double,
    height: Double,
    diameter: Double,
): WheelTarget {
    var width = swiftMax(width, 44.0)
    var height = swiftMax(height, 44.0)
    var x = x
    var y = y
    if (width > diameter) width = swiftMax(diameter, 0.0)
    if (height > diameter) height = swiftMax(diameter, 0.0)
    if (x + width > diameter) x = swiftMax(0.0, diameter - width)
    if (y + height > diameter) y = swiftMax(0.0, diameter - height)
    if (x < 0) x = 0.0
    if (y < 0) y = 0.0
    return WheelTarget(control = control, x = x, y = y, width = width, height = height)
}

private fun distanceSquared(target: WheelTarget, x: Double, y: Double): Double {
    val dx = x - (target.x + target.width / 2)
    val dy = y - (target.y + target.height / 2)
    return dx * dx + dy * dy
}

/**
 * Turns raw gravity readings into the small tilt that moves the light across the player.
 *
 * However the phone is being held counts as level: the filter follows that resting pose slowly
 * and reports only how far the phone has moved off it. A held angle therefore settles back to
 * zero instead of leaving the player skewed, hand tremor is smoothed out, and a sharp turn cannot
 * push the result past one in either direction. Kept by one owner, the light.
 */
class TiltFilter {
    var x: Double = 0.0
        private set
    var y: Double = 0.0
        private set
    private var restX = 0.0
    private var restY = 0.0
    private var primed = false

    /** What `feed` answers: the tilt, each way between -1 and 1. */
    data class Tilt(val x: Double, val y: Double)

    fun feed(gravityX: Double, gravityY: Double): Tilt {
        // A reading that is not a number is dropped. Taken in, it would poison the resting
        // pose and the tilt would never move again.
        if (!(gravityX.isFinite() && gravityY.isFinite() && abs(gravityX) < 16 && abs(gravityY) < 16)) return Tilt(x, y)
        if (!primed) {
            primed = true
            restX = gravityX
            restY = gravityY
            return Tilt(0.0, 0.0)
        }
        restX += (gravityX - restX) * settle
        restY += (gravityY - restY) * settle
        val targetX = swiftMin(1.0, swiftMax(-1.0, past(gravityX - restX) * gain))
        val targetY = swiftMin(1.0, swiftMax(-1.0, past(gravityY - restY) * gain))
        x += (targetX - x) * follow
        y += (targetY - y) * follow
        return Tilt(x, y)
    }

    companion object {
        /** Share of the gap to the resting pose closed per sample. About three seconds at 60 a second. */
        internal const val settle = 0.006

        /** Tilt per g off the resting pose. Full deflection takes roughly 25 degrees. */
        internal const val gain = 2.4

        /** Share of the gap to the target closed per sample. About a sixth of a second at 60 a second. */
        internal const val follow = 0.10

        /** Movement off the resting pose smaller than this, in g, is hand tremor and is ignored. About one degree. */
        internal const val tremor = 0.02

        /** What is left of a movement once the tremor band is taken off it. */
        private fun past(movement: Double): Double =
            if (movement > 0) swiftMax(0.0, movement - tremor) else swiftMin(0.0, movement + tremor)
    }
}
