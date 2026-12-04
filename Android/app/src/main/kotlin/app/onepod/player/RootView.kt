package app.onepod.player

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import app.onepod.core.PlayerSettings
import kotlin.math.max

/**
 * Until AppModel is ported, a debug build puts a stand-in here (`app/src/debug`), with a list on
 * the LCD the wheel can move through. A release build shows the player with an empty LCD.
 */
internal var standIn: (@Composable () -> Unit)? = null

/** The screen is the player. Nothing is drawn around it, and the system bars stay out of the way. */
@Composable
fun RootView() {
    standIn?.let {
        it()
        return
    }
    val settings = PlayerSettings()
    RootView(settings = settings, wantsKeyboard = false) { layout, place ->
        DeviceView(
            layout = layout,
            place = place,
            settings = settings,
            dimmed = false,
            wantsKeyboard = false,
            onWantsKeyboardChange = {},
            typedQuery = "",
            onTypedQueryChange = {},
            submitSearch = {},
            wheelSteps = {},
            send = {},
            centerDown = {},
            lcdContent = {},
        )
    }
}

/**
 * Lays the player out on black, as wide as the phone allows between the camera cutout and the
 * system's gesture edges, and works out where it is put: lower for Position in Settings, and above
 * the keyboard while the model wants one. The player is laid out in one place and at one size and
 * moved from there whole, so `player` is handed both.
 *
 * The keyboard is read at where it is going (`imeAnimationTarget`), as the iPhone reads the frame
 * the keyboard will end at, so the player sets off with it rather than trailing it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RootView(
    settings: PlayerSettings,
    wantsKeyboard: Boolean,
    player: @Composable (layout: DeviceLayout, place: DeviceLayout.Place) -> Unit,
) {
    val density = LocalDensity.current
    val insets = WindowInsets.displayCutout.union(WindowInsets.systemBarsIgnoringVisibility).union(WindowInsets.mandatorySystemGestures)
    val top = insets.getTop(density).toFloat()
    val bottom = insets.getBottom(density).toFloat()
    // A keyboard for anything else is not the player's to answer.
    val keyboard = if (wantsKeyboard) WindowInsets.imeAnimationTarget.getBottom(density).toFloat() else 0f
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val canvas = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        val layout = DeviceLayout.measure(canvas, density.density, top, bottom, settings.material)
        val seat = DeviceLayout.measure(canvas, density.density, top, max(bottom, keyboard), settings.material, lowered = settings.lowered)
        player(layout, layout.place(seat))
    }
}
