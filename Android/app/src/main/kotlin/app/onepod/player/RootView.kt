package app.onepod.player

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.onepod.core.ShellMaterial
import kotlin.math.max
import kotlin.math.roundToInt

/** The screen is the player, on black. The insets are the camera cutout and the system's gesture edges. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RootView() {
    val density = LocalDensity.current
    val insets = WindowInsets.displayCutout.union(WindowInsets.systemBarsIgnoringVisibility).union(WindowInsets.mandatorySystemGestures)
    val top = insets.getTop(density).toFloat()
    val bottom = insets.getBottom(density).toFloat()
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val canvas = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        val layout = DeviceLayout.measure(canvas, density.density, top, bottom, ShellMaterial.clear)
        DeviceView(layout)
    }
}

@Composable
fun DeviceView(layout: DeviceLayout) {
    val context = LocalContext.current
    val faceplate: ImageBitmap = remember {
        context.assets.open("art/Faceplate.png").use { BitmapFactory.decodeStream(it) }.asImageBitmap()
    }
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawImage(
                faceplate,
                dstOffset = IntOffset(layout.art.left.roundToInt(), layout.art.top.roundToInt()),
                dstSize = IntSize(layout.art.width.roundToInt(), layout.art.height.roundToInt()),
            )
        }
        val lcd = layout.lcd
        Box(
            Modifier
                .offset { IntOffset(lcd.left.roundToInt(), lcd.top.roundToInt()) }
                .size(with(density) { lcd.width.toDp() }, with(density) { lcd.height.toDp() })
                .background(Theme.lcdSurface),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                "1Pod",
                style = TextStyle(
                    fontFamily = Fonts.lcd,
                    fontWeight = FontWeight.Bold,
                    fontSize = with(density) { (lcd.height * 0.30f).toSp() },
                    color = Theme.lcdInk,
                ),
            )
        }
    }
}
