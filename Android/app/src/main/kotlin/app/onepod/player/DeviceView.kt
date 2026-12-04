package app.onepod.player

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.onepod.core.NavCommand
import app.onepod.core.PlayerSettings
import app.onepod.core.ShellMaterial
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Ported from iOS/1Pod/DeviceView.swift.

/**
 * The phone's Remove animations setting, Android's counterpart to Reduce Motion. DeviceView reads
 * it and hands it to everything inside the player.
 */
val LocalReduceMotion = compositionLocalOf { false }

/** Seconds the bodies take to change material. */
private const val bodyChange = 0.3

/**
 * The whole player, edge to edge: photographed housing, live LCD, wheel, and one light over all of it.
 *
 * On the iPhone this reads AppModel. Here it is handed what it reads: the settings, whether night
 * dim is on, the search line the hidden text field edits, whether the model wants the keyboard,
 * and the model's calls. `lcdContent` is the LCD's pages (LCDScreens). `layout` is where the player
 * is laid out; `place` is where it is put, from there.
 */
@Composable
fun DeviceView(
    layout: DeviceLayout,
    place: DeviceLayout.Place,
    settings: PlayerSettings,
    dimmed: Boolean,
    /** `AppModel.wantsKeyboard`: the search line wants typing. */
    wantsKeyboard: Boolean,
    /** Called with false when the keyboard goes away by itself. */
    onWantsKeyboardChange: (Boolean) -> Unit,
    typedQuery: String,
    onTypedQueryChange: (String) -> Unit,
    submitSearch: () -> Unit,
    /** `AppModel.wheelSteps`. */
    wheelSteps: (Int) -> Unit,
    /** `AppModel.send`: MENU, previous, next, play or pause, select and hold arrive here. */
    send: (NavCommand) -> Unit,
    /** `AppModel.centerDown`. */
    centerDown: () -> Unit,
    lcdContent: @Composable () -> Unit,
) {
    val reduceMotion = systemReduceMotion()
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        DeviceBody(
            layout, place, settings, dimmed, wantsKeyboard, onWantsKeyboardChange, typedQuery, onTypedQueryChange,
            submitSearch, wheelSteps, send, centerDown, lcdContent,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceBody(
    layout: DeviceLayout,
    place: DeviceLayout.Place,
    settings: PlayerSettings,
    dimmed: Boolean,
    wantsKeyboard: Boolean,
    onWantsKeyboardChange: (Boolean) -> Unit,
    typedQuery: String,
    onTypedQueryChange: (String) -> Unit,
    submitSearch: () -> Unit,
    wheelSteps: (Int) -> Unit,
    send: (NavCommand) -> Unit,
    centerDown: () -> Unit,
    lcdContent: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val light = remember { Light(context.applicationContext) }
    val press = remember { mutableStateOf(WheelPress()) }
    val power = remember { Animatable(0f) }
    var booting by remember { mutableStateOf(true) }
    val wheelFocus = remember { FocusRequester() }
    val typing = remember { FocusRequester() }
    var typingFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val metal = settings.material == ShellMaterial.metal

    // The light follows the phone while the player is on screen. Android keeps a sensor running in
    // the background, so it is also stopped while the app is not in front.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(light, reduceMotion, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> light.start(still = reduceMotion)
                Lifecycle.Event.ON_PAUSE -> light.stop()
                else -> {}
            }
        }
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) light.start(still = reduceMotion)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            light.stop()
        }
    }

    // Backlight comes up behind the mark, then the mark gives way to the menu.
    LaunchedEffect(Unit) {
        if (!booting) return@LaunchedEffect
        if (reduceMotion) {
            power.snapTo(1f)
            booting = false
            return@LaunchedEffect
        }
        delay(280)
        launch { power.animateTo(1f, tween(700, easing = EaseOut)) }
        delay(1250)
        booting = false
    }

    // The keyboard only answers the model: shown when it wants one, and when it goes away by itself
    // the model hears it. The wheel has the keys otherwise.
    LaunchedEffect(wantsKeyboard) {
        if (wantsKeyboard) {
            typing.requestFocus()
        } else {
            if (typingFocused) focusManager.clearFocus()
            runCatching { wheelFocus.requestFocus() }
        }
    }
    // The field has its input connection only once it holds the focus, a frame after asking.
    LaunchedEffect(wantsKeyboard, typingFocused) {
        if (wantsKeyboard && typingFocused) {
            withFrameNanos {}
            keyboard?.show()
        }
    }
    val imeVisible = WindowInsets.isImeVisible
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        // Back closes Android's keyboard and leaves the field focused. On the iPhone the field lets go.
        if (imeWasVisible && !imeVisible && typingFocused) focusManager.clearFocus()
        imeWasVisible = imeVisible
    }

    // The bodies keep the layout they were last drawn for while they fade, as SwiftUI keeps a
    // leaving view as it was.
    val bodies = remember { Bodies(layout) }
    if (metal) bodies.metal = layout else bodies.clear = layout
    val clearLayout = bodies.clear
    val metalLayout = bodies.metal
    val metalShown by animateFloatAsState(
        if (metal) 1f else 0f,
        if (reduceMotion) snap() else tween((bodyChange * 1000).toInt(), easing = EaseInOut),
        label = "metal",
    )
    val dimPower by animateFloatAsState(if (dimmed) 0.9f else 1f, if (reduceMotion) snap() else tween(500, easing = EaseInOut), label = "dim")
    val dimShade by animateFloatAsState(if (dimmed) 0.46f else 0f, if (reduceMotion) snap() else tween(500, easing = EaseInOut), label = "shade")
    val pressDepth by animateFloatAsState(
        press.value.depth,
        if (press.value.depth == 0f) tween(160, easing = EaseOut) else snap(),
        label = "press",
    )
    // The player changes place and size as one rigid body: for Position in Settings, and to make room
    // for the keyboard. Its parts, its shading and its light are drawn where they always are, and all
    // of it is moved. The spring is the iPhone keyboard's own: mass 3, stiffness 1000, damping 500.
    val placeScale by animateFloatAsState(place.scale, if (reduceMotion) snap() else spring(keyboardDamping, keyboardStiffness), label = "place")
    val placeOffset by animateOffsetAsState(place.offset, if (reduceMotion) snap() else spring(keyboardDamping, keyboardStiffness), label = "offset")

    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
        Tilted(
            light = light,
            place = DeviceLayout.Place(placeScale, placeOffset),
            modifier = Modifier.pointerInput(light) { turn(light) },
        ) {
            // The two bodies are whole pictures, one over the other. The metal one fades in and out on
            // top, and the clear one is there underneath until it has.
            if (!metal || metalShown < 1f) {
                Housing(clearLayout, settings.shell, ShellMaterial.clear, light)
            }
            if (metalShown > 0f) {
                Housing(metalLayout, settings.shell, ShellMaterial.metal, light, Modifier.graphicsLayer { alpha = metalShown })
            }
            val lcd = layout.lcd
            LCDGlass(
                size = lcd.size,
                light = light,
                power = power.value * dimPower,
                modifier = Modifier
                    .offset { IntOffset(lcd.left.roundToInt(), lcd.top.roundToInt()) }
                    // The glass is all one surface: a touch on it is the LCD's, never the housing's.
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
            ) {
                Box(Modifier.fillMaxSize()) {
                    lcdContent()
                    AnimatedVisibility(
                        visible = booting,
                        enter = EnterTransition.None,
                        exit = if (reduceMotion) fadeOut(snap()) else fadeOut(tween(350, easing = EaseInOut)),
                    ) {
                        BootScreen(lcd.size)
                    }
                }
            }
            val wheel = layout.wheel
            with(density) {
                WheelView(
                    capRadius = layout.capRadius,
                    tint = settings.wheel,
                    legend = if (metal) null else Theme.legend,
                    press = press,
                    onSteps = { wheelSteps(it) },
                    onMenu = { send(NavCommand.Menu) },
                    onPrevious = { send(NavCommand.Previous) },
                    onNext = { send(NavCommand.Next) },
                    onPlay = { send(NavCommand.PlayPause) },
                    onSelect = { send(NavCommand.Select) },
                    onCenterDown = { centerDown() },
                    onHold = { send(NavCommand.Hold) },
                    modifier = Modifier
                        .offset { IntOffset(wheel.left.roundToInt(), wheel.top.roundToInt()) }
                        .size(wheel.width.roundToInt().toDp(), wheel.height.roundToInt().toDp())
                        .focusRequester(wheelFocus),
                )
            }
            // One light for each material. The one that leaves keeps the layout it was lit for.
            AnimatedContent(
                targetState = Pair(settings.material, layout),
                contentKey = { it.first },
                transitionSpec = {
                    val fade = if (reduceMotion) snap() else tween<Float>((bodyChange * 1000).toInt(), easing = EaseInOut)
                    (fadeIn(fade) togetherWith fadeOut(fade)).using(SizeTransform(clip = false))
                },
                label = "light",
            ) { (material, lit) ->
                LightPass(lit, light, press.value.copy(depth = pressDepth), material)
            }
            // Night dim takes the case and the screen down together.
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = dimShade }.background(Color.Black).clearAndSetSemantics {})
        }
        // The LCD is drawn through a shader, which a text field cannot be. This one stays out of sight
        // and only lends the search line a keyboard.
        BasicTextField(
            value = typedQuery,
            onValueChange = onTypedQueryChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Search,
            ),
            keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
            modifier = Modifier
                .size(1.dp)
                .alpha(0.01f)
                .clearAndSetSemantics {}
                .focusRequester(typing)
                .onFocusChanged {
                    if (typingFocused && !it.isFocused) onWantsKeyboardChange(false)
                    typingFocused = it.isFocused
                },
        )
    }
    LaunchedEffect(Unit) { runCatching { wheelFocus.requestFocus() } }
}

/** The layout each body was last drawn for. Read only while composing, so it is not observed. */
private class Bodies(layout: DeviceLayout) {
    var clear = layout
    var metal = layout
}

private val keyboardStiffness = 1000f / 3f
private val keyboardDamping = 500f / (2f * sqrt(1000f * 3f))

/** Dragging the housing turns the player to look at it. Letting go lets it settle back. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.turn(light: Light) {
    awaitEachGesture {
        // The wheel and the glass take their own touches first.
        val down = awaitFirstDown(requireUnconsumed = true)
        val slop = 8.dp.toPx()
        var moving = false
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            val moved: Offset = change.position - down.position
            if (!moving && moved.getDistance() >= slop) moving = true
            if (moving) light.nudge = Size(moved.x / density / 110f, moved.y / density / 150f)
        }
        light.nudge = Size.Zero
    }
}

/** Android's Remove animations, read again whenever the app comes back to the front. */
@Composable
private fun systemReduceMotion(): Boolean {
    var still by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) still = !ValueAnimator.areAnimatorsEnabled()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return still
}

/**
 * What the LCD shows while the backlight comes up: the name, set in Source Sans 3, the open
 * successor to the typeface these players used. `size` is in pixels.
 */
@Composable
fun BootScreen(size: Size) {
    val density = LocalDensity.current
    with(density) {
        Box(
            Modifier
                .size(size.width.toDp(), size.height.toDp())
                .background(Theme.lcdSurface)
                .clearAndSetSemantics { contentDescription = "1Pod" },
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                "1Pod",
                style = TextStyle(
                    fontFamily = Fonts.lcd,
                    fontWeight = FontWeight.Bold,
                    fontSize = pixelsToSp(size.height * 0.30f, density),
                    letterSpacing = pixelsToSp(-size.height * 0.006f, density),
                    color = Theme.lcdInk,
                ),
            )
        }
    }
}
