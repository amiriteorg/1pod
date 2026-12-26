package app.onepod.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import app.onepod.core.WheelCommand
import app.onepod.core.WheelControl
import app.onepod.core.WheelEffect
import app.onepod.core.WheelEvent
import app.onepod.core.WheelKey
import app.onepod.core.WheelPoint
import app.onepod.core.WheelSession
import app.onepod.core.accessibilityLabel
import app.onepod.core.command
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// Ported from iOS/1Pod/WheelView.swift.

/**
 * The touch surface over the photographed wheel. It draws only what is printed on the wheel, the
 * legends and an optional tint, and turns touches into steps and presses.
 *
 * `capRadius` is in pixels. `press` is the iPhone's binding: the wheel writes where it is pushed,
 * and the caller eases `depth` back to 0 over 0.16 s when it lifts. Touches go straight to
 * `WheelSession` from the first contact, with no touch slop, as SwiftUI's drag with a minimum
 * distance of 0. A touch that lands outside the circle is left to what is under the wheel.
 */
@Composable
fun WheelView(
    capRadius: Float,
    tint: app.onepod.core.WheelTint,
    /** Null when the legends are already in the photograph. */
    legend: Color?,
    press: MutableState<WheelPress>,
    onSteps: (Int) -> Unit,
    onMenu: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPlay: () -> Unit,
    onSelect: () -> Unit,
    onCenterDown: () -> Unit,
    modifier: Modifier = Modifier,
    /** The center held down without moving: what can be done with the song or album under the highlight. */
    onHold: () -> Unit = {},
) {
    val steps by rememberUpdatedState(onSteps)
    val menu by rememberUpdatedState(onMenu)
    val previous by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    val play by rememberUpdatedState(onPlay)
    val select by rememberUpdatedState(onSelect)
    val centerPressed by rememberUpdatedState(onCenterDown)
    val hold by rememberUpdatedState(onHold)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val state = remember { WheelState() }

    fun perform(command: WheelCommand) {
        when (command) {
            is WheelCommand.Steps -> if (command.steps != 0) steps(command.steps)
            is WheelCommand.Control -> when (command.control) {
                WheelControl.menu -> menu()
                WheelControl.previous -> previous()
                WheelControl.next -> next()
                WheelControl.play -> play()
                WheelControl.select -> select()
            }
        }
    }

    fun apply(effect: WheelEffect) {
        if (effect.centerDown && !state.centerDown) {
            centerPressed()
            state.held = false
            state.holdTimer?.cancel()
            state.holdTimer = scope.launch {
                delay(600)
                if (!state.centerDown) return@launch
                state.held = true
                hold()
            }
        }
        if (!effect.centerDown && state.centerDown) state.holdTimer?.cancel()
        state.centerDown = effect.centerDown
        if (effect.steps != 0) steps(effect.steps)
        val action = effect.action ?: return
        if (action == WheelControl.select && state.held) {
            state.held = false
            return
        }
        perform(WheelCommand.Control(action))
    }

    Box(
        modifier
            .clearAndSetSemantics {
                contentDescription = "Click wheel"
                customActions = WheelKey.entries.map { key ->
                    CustomAccessibilityAction(accessibilityLabel(key)) {
                        perform(command(key))
                        true
                    }
                }
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val key = wheelKey(event.key) ?: return@onKeyEvent false
                perform(command(key))
                true
            }
            .focusable()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    val side = min(size.width, size.height).toFloat()
                    // The touch area is the disc, as SwiftUI's content shape. Outside it the housing
                    // under the wheel takes the touch.
                    if (hypot(first.position.x - side / 2, first.position.y - side / 2) > side / 2) return@awaitEachGesture
                    // WheelSession's targets are at least 44 points, so it is told the diameter in points.
                    val diameter = (side / density.density).toDouble()
                    first.consume()
                    val id: PointerId = first.id
                    var tracking = false

                    fun changed(location: Offset) {
                        val point = polar(location, side)
                        if (!tracking) {
                            tracking = true
                            apply(state.session.send(WheelEvent.Down(point), diameter))
                        }
                        apply(state.session.send(WheelEvent.Move(point), diameter))
                        press.value = WheelPress(offset(location, side), 1f)
                    }

                    changed(first.position)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == id } ?: continue
                        // The system took the touch away, for a gesture of its own or a call: Compose hands
                        // it over as an end that is used up already.
                        if (!change.pressed && change.isConsumed) {
                            state.letGo()
                            press.value = press.value.copy(depth = 0f)
                            break
                        }
                        if (!change.pressed) {
                            val location = change.position
                            val point = polar(location, side)
                            if (!tracking) apply(state.session.send(WheelEvent.Down(point), diameter))
                            apply(state.session.send(WheelEvent.Move(point), diameter))
                            apply(state.session.send(WheelEvent.Up(point), diameter))
                            change.consume()
                            press.value = WheelPress(offset(location, side), 0f)
                            break
                        }
                        if (change.positionChanged()) changed(change.position)
                        change.consume()
                    }
                }
            },
    ) {
        val print = legend
        val ring = print?.let { Theme.wheelTint(tint) }
        // The clear body's own print. It comes up as that body shows through the metal one, and is
        // gone at once when the metal one, which has its print in the photograph, comes.
        AnimatedVisibility(
            visible = print != null,
            enter = fadeIn(tween(durationMillis = 140, delayMillis = 160, easing = EaseIn)),
            exit = ExitTransition.None,
        ) {
            val measurer = rememberTextMeasurer()
            val shown = remember { mutableStateOf(Color.White) }
            if (print != null) shown.value = print
            Canvas(Modifier.fillMaxSize()) {
                val side = min(size.width, size.height)
                if (ring != null) {
                    // strokeBorder inside a circle padded by 1.5 points.
                    val width = max(0f, side / 2 - capRadius - 3 * density.density)
                    val outer = side / 2 - 1.5f * density.density
                    drawCircle(ring, radius = outer - width / 2, style = Stroke(width))
                }
                legends(side, capRadius, shown.value, measurer, density)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            if (state.centerDown) {
                drawCircle(Color.Black.copy(alpha = 0.34f), radius = (capRadius * 2 - 3 * density.density) / 2)
            }
        }
    }
}

/** What a touch on the wheel keeps between events. */
private class WheelState {
    var session = WheelSession()
        private set
    var centerDown by mutableStateOf(false)
    var holdTimer: Job? = null
    /** The hold fired, so the release that follows is not a press as well. */
    var held = false

    /** The touch is gone without an end. The wheel comes up, and nothing is pressed. */
    fun letGo() {
        session = WheelSession()
        centerDown = false
        held = false
        holdTimer?.cancel()
    }
}

private fun wheelKey(key: Key): WheelKey? = when (key) {
    Key.DirectionUp -> WheelKey.up
    Key.DirectionDown -> WheelKey.down
    Key.DirectionLeft -> WheelKey.left
    Key.DirectionRight -> WheelKey.right
    Key.Escape -> WheelKey.escape
    Key.Enter -> WheelKey.enter
    Key.Spacebar -> WheelKey.space
    else -> null
}

private fun DrawScope.legends(
    side: Float,
    capRadius: Float,
    color: Color,
    measurer: androidx.compose.ui.text.TextMeasurer,
    density: Density,
) {
    val reach = (side / 2 + capRadius) / 2
    val glyph = side * 0.058f
    val center = Offset(size.width / 2, size.height / 2)
    val style = TextStyle(
        fontFamily = Fonts.lcd,
        fontWeight = FontWeight.Bold,
        fontSize = pixelsToSp(side * 0.064f * 1.09f, density),
        letterSpacing = pixelsToSp(side * 0.004f, density),
        color = color,
    )
    val menu = measurer.measure("MENU", style)
    drawText(menu, topLeft = Offset(center.x - menu.size.width / 2f, center.y - reach - menu.size.height / 2f))
    fun box(width: Float, at: Offset) = Rect(Offset(at.x - width / 2, at.y - glyph / 2), Size(width, glyph))
    drawPath(SkipGlyph(forward = false).path(box(glyph * 2.15f, center + Offset(-reach, 0f))), color)
    drawPath(SkipGlyph(forward = true).path(box(glyph * 2.15f, center + Offset(reach, 0f))), color)
    drawPath(PlayPauseGlyph().path(box(glyph * 2.05f, center + Offset(0f, reach))), color)
}

/**
 * A length in pixels as a font size, whatever the phone's text size setting: the wheel is printed,
 * not typeset. Exact under [playerDensity], which the whole player is drawn with.
 */
internal fun pixelsToSp(pixels: Float, density: Density) = (pixels / density.density / density.fontScale).sp

/**
 * The phone's density with text at one to one. The player is a rigid body: its LCD's text must not
 * change size with the system's text size, and from Android 14 that size is not even a plain
 * factor, so dividing by it could not undo it.
 */
internal fun playerDensity(phone: Density): Density = Density(phone.density, fontScale = 1f)

private fun offset(location: Offset, side: Float): Size = Size(location.x - side / 2, location.y - side / 2)

private fun polar(location: Offset, side: Float): WheelPoint {
    if (side <= 0f) return WheelPoint(angle = 0.0, unitRadius = 0.0)
    val dx = location.x - side / 2
    val dy = location.y - side / 2
    return WheelPoint(angle = atan2(dy, dx).toDouble(), unitRadius = (hypot(dx, dy) / side).toDouble())
}

/** Two triangles and a stop bar: previous or next. */
class SkipGlyph(val forward: Boolean) {
    fun path(rect: Rect): Path {
        val path = Path()
        val bar = rect.width * 0.10f
        val triangle = (rect.width - bar) / 2
        // Drawn facing forward, then mirrored for previous.
        fun x(value: Float) = if (forward) value else rect.left + rect.right - value
        for (index in 0 until 2) {
            val left = rect.left + index * triangle
            path.moveTo(x(left), rect.top)
            path.lineTo(x(left + triangle), rect.center.y)
            path.lineTo(x(left), rect.bottom)
            path.close()
        }
        val barLeft = x(rect.right - bar)
        val barRight = x(rect.right)
        path.addRect(Rect(min(barLeft, barRight), rect.top, max(barLeft, barRight), rect.bottom))
        return path
    }
}

class PlayPauseGlyph {
    fun path(rect: Rect): Path {
        val path = Path()
        val bar = rect.width * 0.13f
        path.moveTo(rect.left, rect.top)
        path.lineTo(rect.left + rect.width * 0.48f, rect.center.y)
        path.lineTo(rect.left, rect.bottom)
        path.close()
        path.addRect(Rect(Offset(rect.right - bar * 2.6f, rect.top), Size(bar, rect.height)))
        path.addRect(Rect(Offset(rect.right - bar, rect.top), Size(bar, rect.height)))
        return path
    }
}
