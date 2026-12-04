package app.onepod.player

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import app.onepod.core.ExtraApp
import app.onepod.core.HapticStrength
import app.onepod.core.NavCommand
import app.onepod.core.PlayerSettings
import app.onepod.core.ShellFinish
import app.onepod.core.ShellMaterial
import app.onepod.core.WheelTint
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * A stand-in for AppModel, for checking the player's body on a device: a list on the LCD that the
 * wheel moves through, rows that change the housing, a page with a tall book cover, and the Extras.
 * MENU, play and the skip buttons say what they did in the title bar. Debug builds only.
 */
class StandInInstaller : ContentProvider() {
    override fun onCreate(): Boolean {
        standIn = { StandIn() }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

private sealed interface StandPage {
    val name: String

    data object List : StandPage { override val name = "list" }
    data object Cover : StandPage { override val name = "cover" }
    data class Extra(val app: ExtraApp) : StandPage { override val name = "extra/${app.name}" }
}

private class StandState {
    var settings by mutableStateOf(PlayerSettings())
    var page by mutableStateOf<StandPage>(StandPage.List)
    var index by mutableIntStateOf(0)
    var forward = true
    var label by mutableStateOf("1Pod")
    var playing by mutableStateOf(false)
    var dimmed by mutableStateOf(false)
    var wantsKeyboard by mutableStateOf(false)
    var typed by mutableStateOf("")
    var fraction by mutableStateOf(0.35)
    var seeking by mutableStateOf(false)
    var stars by mutableIntStateOf(3)
    var plain by mutableStateOf(false)
    var probe by mutableStateOf(false)
}

private fun rows(state: StandState): List<LCDRow> {
    val s = state.settings
    return listOf(
        LCDRow("Shell", s.shell.title(s.material)),
        LCDRow("Shell material", s.material.title),
        LCDRow("Position", if (s.lowered) "Lower" else "Middle"),
        LCDRow("Wheel tint", s.wheel.title),
        LCDRow("Tall cover", "›"),
        LCDRow("Clock", "›"),
        LCDRow("Snake", "›"),
        LCDRow("Camera", "›"),
        LCDRow("Photos", "›"),
        LCDRow("Night dim", if (state.dimmed) "On" else "Off"),
        LCDRow("Click sound", if (s.clicks) "On" else "Off"),
        LCDRow("Haptic strength", s.hapticStrength.title),
        LCDRow("Plain shaders", if (Shaders.plain) "On" else "Off"),
        LCDRow("Search", state.typed.ifEmpty { "Type…" }),
        LCDRow("Perspective probe", "›"),
        LCDRow("A song whose title is far too long for one line of the screen", "Artist"),
        LCDRow("Downloading", "40%", progress = 0.4),
        LCDRow("Low Orbit", "Phase Index"),
        LCDRow("Glass Hours", "Sora Vale"),
        LCDRow("Cold Inlet", "North Array"),
    )
}

private fun <T> T.next(all: kotlin.collections.List<T>): T = all[(all.indexOf(this) + 1) % all.size]

@Composable
private fun StandIn() {
    val context = LocalContext.current
    val state = remember { StandState() }
    val haptics = remember { Haptics(context.applicationContext) }
    val extras = remember { Extras(File(context.filesDir, "1Pod"), context.applicationContext) }
    haptics.strength = state.settings.hapticStrength.scale.toFloat()
    extras.onGameEvent = { feel(it, haptics) }

    fun go(page: StandPage, forward: Boolean) {
        (state.page as? StandPage.Extra)?.let { extras.close(it.app) }
        state.forward = forward
        PageClock.pageChanged()
        state.page = page
        (page as? StandPage.Extra)?.let { extras.open(it.app) }
    }

    fun select() {
        val list = rows(state)
        val s = state.settings
        when (state.index) {
            0 -> state.settings = s.copy(shell = s.shell.next(ShellFinish.entries))
            1 -> state.settings = s.copy(material = s.material.next(ShellMaterial.entries))
            2 -> state.settings = s.copy(lowered = !s.lowered)
            3 -> state.settings = s.copy(wheel = s.wheel.next(WheelTint.entries))
            4 -> go(StandPage.Cover, true)
            5 -> go(StandPage.Extra(ExtraApp.clock), true)
            6 -> go(StandPage.Extra(ExtraApp.snake), true)
            7 -> go(StandPage.Extra(ExtraApp.camera), true)
            8 -> go(StandPage.Extra(ExtraApp.photos), true)
            9 -> state.dimmed = !state.dimmed
            10 -> state.settings = s.copy(clicks = !s.clicks)
            11 -> state.settings = s.copy(hapticStrength = s.hapticStrength.next(HapticStrength.entries))
            12 -> {
                Shaders.plain = !Shaders.plain
                state.plain = Shaders.plain
            }
            13 -> state.wantsKeyboard = true
            14 -> state.probe = true
        }
        state.label = "Pressed ${list[state.index].title}"
    }

    fun send(command: NavCommand) {
        Log.d("StandIn", "send $command")
        val page = state.page
        if (page is StandPage.Extra) {
            val feedback = extras.handle(page.app, command)
            if (feedback != null) {
                feel(feedback, haptics)
                return
            }
        }
        when (command) {
            NavCommand.Menu -> {
                haptics.button()
                if (page != StandPage.List) go(StandPage.List, false)
                state.label = "MENU"
            }
            NavCommand.PlayPause -> {
                haptics.button()
                state.playing = !state.playing
                state.label = if (state.playing) "Play" else "Pause"
            }
            NavCommand.Previous -> {
                haptics.button()
                state.label = "Previous"
            }
            NavCommand.Next -> {
                haptics.button()
                state.label = "Next"
            }
            NavCommand.Select -> {
                if (page == StandPage.Cover) state.seeking = !state.seeking else select()
                haptics.release()
            }
            NavCommand.Hold -> {
                haptics.press()
                state.label = "Held ${rows(state)[state.index].title}"
            }
            is NavCommand.Wheel -> {
                if (page == StandPage.Cover) {
                    if (state.seeking) {
                        state.fraction = min(1.0, max(0.0, state.fraction + command.steps * 0.02))
                    } else {
                        state.stars = min(5, max(0, state.stars + command.steps))
                    }
                    haptics.tick()
                    return
                }
                val count = rows(state).size
                val next = min(count - 1, max(0, state.index + command.steps))
                if (next == state.index) {
                    haptics.bump()
                } else {
                    state.index = next
                    haptics.tick()
                    if (state.settings.clicks) haptics.click()
                }
            }
            else -> {}
        }
    }

    if (state.probe) {
        PerspectiveProbe { state.probe = false }
        return
    }
    RootView(settings = state.settings, wantsKeyboard = state.wantsKeyboard) { layout, place ->
        // The shaders are made once per player, so the player is made again when they are turned off.
        key(state.plain) { DeviceView(
            layout = layout,
            place = place,
            settings = state.settings,
            dimmed = state.dimmed,
            wantsKeyboard = state.wantsKeyboard,
            onWantsKeyboardChange = { state.wantsKeyboard = it },
            typedQuery = state.typed,
            onTypedQueryChange = { state.typed = it },
            submitSearch = {
                state.label = "Search ${state.typed}"
                state.wantsKeyboard = false
            },
            wheelSteps = { send(NavCommand.Wheel(it)) },
            send = { send(it) },
            centerDown = { haptics.press() },
            lcdContent = { StandScreen(state, extras, layout.lcd.size, ::select) },
        ) }
    }
}

private fun feel(feedback: ExtraFeedback, haptics: Haptics) {
    when (feedback) {
        ExtraFeedback.none -> {}
        ExtraFeedback.tick -> haptics.tick()
        ExtraFeedback.press -> haptics.press()
        ExtraFeedback.bump -> haptics.bump()
        ExtraFeedback.shutter -> haptics.shutter()
    }
}

@Composable
private fun StandScreen(state: StandState, extras: Extras, size: Size, select: () -> Unit) {
    val density = LocalDensity.current
    val m = remember(size, density) { LCDMetrics(size, density) }
    val windowTop = remember { mutableIntStateOf(0) }
    with(density) {
        Column(Modifier.fillMaxSize()) {
            TitleBar(state, m)
            PageSlide(
                page = state.page,
                screen = { it.name },
                forward = { state.forward },
                width = size.width,
                modifier = Modifier.size(m.body.width.toDp(), m.body.height.toDp()),
            ) { page ->
                Box(Modifier.size(m.body.width.toDp(), m.body.height.toDp()).background(Theme.lcdSurface)) {
                    when (page) {
                        StandPage.List -> {
                            val list = rows(state)
                            val top = LCDMetrics.window(windowTop.intValue, state.index, m.rows, list.size)
                            windowTop.intValue = top
                            Row {
                                Column(Modifier.weight(1f)) {
                                    for (slot in top until min(list.size, top + m.rows)) {
                                        LCDButton(onClick = { state.index = slot; select() }, onLongClick = { state.label = "Held ${list[slot].title}" }, onLongClickLabel = "Options") {
                                            LCDRowView(list[slot], selected = slot == state.index, accent = state.settings.lcd, metrics = m)
                                        }
                                    }
                                }
                                if (list.size > m.rows) {
                                    ScrollGauge(
                                        top,
                                        m.rows,
                                        list.size,
                                        state.settings.lcd,
                                        Modifier
                                            .width((9 * m.unit).toDp())
                                            .height(m.body.height.toDp())
                                            .padding(vertical = (3 * m.unit).toDp())
                                            .padding(end = (2 * m.unit).toDp()),
                                    )
                                }
                            }
                        }
                        StandPage.Cover -> CoverPage(state, m)
                        is StandPage.Extra -> ExtraScreen(extras, page.app, m, state.settings.lcd)
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleBar(state: StandState, m: LCDMetrics) {
    with(m.density) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(m.title.toDp())
                .background(Theme.lcdRule)
                .drawBehind {
                    drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.95f), 0.55f to Theme.lcdTitle, 1f to Theme.lcdTitle.copy(alpha = 0.82f)))
                    drawRect(Theme.lcdRule, topLeft = Offset(0f, size.height - m.points(1f)), size = Size(size.width, m.points(1f)))
                },
            contentAlignment = Alignment.Center,
        ) {
            SlidingText(
                state.label,
                m.lcd(15 * m.unit).copy(color = Theme.lcdInk),
                active = true,
                unit = m.unit,
                alignment = Alignment.CenterHorizontally,
                modifier = Modifier.width((m.size.width - 148 * m.unit).toDp()),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = (8 * m.unit).toDp()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((5 * m.unit).toDp()),
            ) {
                Canvas(Modifier.size((13 * m.unit).toDp())) {
                    drawPath(PlayStateGlyph(state.playing).path(Rect(Offset.Zero, size)), Theme.selection(state.settings.lcd))
                }
                Spacer(Modifier.weight(1f))
                BasicText("LOCAL", style = m.lcd(8.5f * m.unit).copy(color = Theme.lcdSecondary))
                BatteryGlyph(0.8, Modifier.size((24 * m.unit).toDp(), (11 * m.unit).toDp()))
            }
        }
    }
}

@Composable
private fun CoverPage(state: StandState, m: LCDMetrics) {
    val tall = remember { tallCover() }
    val side = max(105 * m.unit, m.size.height * (105f / 242f) * 1.06f)
    with(m.density) {
        Column(Modifier.fillMaxSize().padding(start = (13 * m.unit).toDp(), end = (13 * m.unit).toDp(), top = (9 * m.unit).toDp(), bottom = (10 * m.unit).toDp())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText("1 of 3", style = m.lcd(11.5f * m.unit).copy(color = Theme.lcdSecondary))
                Spacer(Modifier.weight(1f))
                StarRow(state.stars, state.settings.lcd, Modifier.size((62 * m.unit).toDp(), (11 * m.unit).toDp()))
                Spacer(Modifier.weight(1f))
                BasicText("M4B", style = m.lcd(11.5f * m.unit).copy(color = Theme.lcdSecondary))
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((12 * m.unit).toDp())) {
                // A tall book cover takes only its own width.
                val share = min(1f, tall.width.toFloat() / max(1, tall.height))
                SleeveArt("Book", missing = false, image = tall, whole = true, modifier = Modifier.size((side * share).toDp(), side.toDp()))
                SleeveArt("Crosslight", missing = false, image = null, modifier = Modifier.size((side * 0.5f).toDp()))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy((5 * m.unit).toDp())) {
                    SlidingText("A Book With a Long Title That Slides", m.lcd(18 * m.unit).copy(color = Theme.lcdInk), active = true, unit = m.unit)
                    SlidingText("Narrated by Someone", m.lcd(14.5f * m.unit, strong = false).copy(color = Theme.lcdInk), active = true, unit = m.unit)
                    SlidingText("Chapter 3", m.lcd(13 * m.unit, strong = false).copy(color = Theme.lcdSecondary), active = true, unit = m.unit)
                }
            }
            Spacer(Modifier.weight(1f))
            PlayheadBar(state.fraction, state.seeking, state.settings.lcd, Modifier.fillMaxWidth().height((13 * m.unit).toDp()))
            Row(Modifier.padding(top = (5 * m.unit).toDp())) {
                BasicText(clock(state.fraction * 600), style = m.lcd(13.5f * m.unit).monospacedDigit().copy(color = Theme.lcdInk))
                Spacer(Modifier.weight(1f))
                BasicText("−" + clock((1 - state.fraction) * 600), style = m.lcd(13.5f * m.unit).monospacedDigit().copy(color = Theme.lcdInk))
            }
        }
    }
}

/** A 276 × 600 cover, as the iPhone was checked with: a book cover much taller than wide. */
private fun tallCover(): ImageBitmap {
    val bitmap = Bitmap.createBitmap(276, 600, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.shader = LinearGradient(0f, 0f, 0f, 600f, 0xFF2E4A7A.toInt(), 0xFFE0A060.toInt(), android.graphics.Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, 276f, 600f, paint)
    paint.shader = null
    paint.color = android.graphics.Color.WHITE
    paint.textSize = 46f
    paint.isFakeBoldText = true
    canvas.drawText("THE", 30f, 90f, paint)
    canvas.drawText("TITLE", 30f, 145f, paint)
    paint.textSize = 28f
    canvas.drawText("An Author", 30f, 560f, paint)
    return bitmap.asImageBitmap()
}

/**
 * A 600 × 900 pixel card turned 30° about its vertical axis with the camera distance Tilted uses,
 * for a 900-pixel-tall view: SwiftUI puts the vanishing point max(w, h) / 0.3 = 3000 pixels away,
 * so the near edge should be 947 pixels tall and the far one 857. A tap closes it.
 */
@Composable
private fun PerspectiveProbe(close: () -> Unit) {
    val density = LocalDensity.current
    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { close() } },
        contentAlignment = Alignment.Center,
    ) {
        with(density) {
            Box(
                Modifier
                    .size(600.toDp(), 900.toDp())
                    .graphicsLayer {
                        rotationY = 30f
                        cameraDistance = 900f / 0.3f / 72f
                    }
                    .background(Color.White),
            )
        }
    }
}
