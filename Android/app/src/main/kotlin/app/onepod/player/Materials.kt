package app.onepod.player

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.onepod.core.ShellFinish
import app.onepod.core.ShellMaterial
import app.onepod.core.TiltFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Ported from iOS/1Pod/Materials.swift. Lengths that SwiftUI gives in points are dp here, turned
// into pixels with the screen's density; lengths read off the photographs are already pixels,
// because DeviceLayout works in pixels.

/**
 * Where the light sits relative to the face. Device motion moves it, through `TiltFilter`, so
 * however the phone is held counts as level and only movement off that pose shows. Without a
 * motion sensor it drifts slowly, so the plastic and glass are not frozen.
 *
 * On Android the gravity sensor stands in for CoreMotion's device motion. Its readings are fed to
 * the filter as if they came 60 times a second, whatever rate the sensor keeps, because the
 * filter's time constants count samples at that rate.
 */
class Light(context: Context) {
    /** Each way between -1 and 1. Width is across the face, height is down it. */
    var tilt by mutableStateOf(Size.Zero)
        private set

    /** A push from a finger dragging the housing, added to wherever the light already is. */
    var nudge: Size = Size.Zero

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var filter = TiltFilter()

    /** The tilt before a finger's push is added. */
    private var base = Size.Zero
    private var listener: SensorEventListener? = null
    private var ticking = false
    private var clock = 0.0

    /** When the filter was last fed, in the sensor's nanoseconds. */
    private var fedAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            drift()
            main.postDelayed(this, 1000L / 30)
        }
    }

    fun start(still: Boolean) {
        stop()
        if (still) {
            base = Size.Zero
            tilt = Size.Zero
            return
        }
        // Device motion's gravity is the gravity sensor. A phone with no gyroscope has no gravity
        // sensor, and its accelerometer gives the same reading with the hand's movement left in,
        // which the filter's tremor band and smoothing take out.
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor != null) {
            filter = TiltFilter()
            fedAt = 0L
            val listening = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) = feed(event)
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            listener = listening
            sensors?.registerListener(listening, sensor, sampleMicros, main)
            return
        }
        ticking = true
        main.postDelayed(tick, 1000L / 30)
    }

    fun stop() {
        ticking = false
        main.removeCallbacks(tick)
        listener?.let { sensors?.unregisterListener(it) }
        listener = null
    }

    private fun feed(event: SensorEvent) {
        // Android reports the reaction to gravity in m/s²: lying face up reads +9.8 on z. CoreMotion
        // reports gravity itself in g, -1 on z. The axes are the same: x to the right, y to the top.
        val gravityX = -event.values[0] / SensorManager.GRAVITY_EARTH.toDouble()
        val gravityY = -event.values[1] / SensorManager.GRAVITY_EARTH.toDouble()
        var due = 1
        if (fedAt != 0L) {
            due = ((event.timestamp - fedAt) / samplePeriod).toInt()
            if (due <= 0) return
            fedAt += due * samplePeriod
            // A long gap, after a pause or a stall, is not caught up sample by sample.
            if (due > 4) {
                due = 4
                fedAt = event.timestamp
            }
        } else {
            fedAt = event.timestamp
        }
        var settled = TiltFilter.Tilt(filter.x, filter.y)
        repeat(due) { settled = filter.feed(gravityX, gravityY) }
        // The filter already smooths, so its result is used as it comes.
        base = Size(settled.x.toFloat(), settled.y.toFloat())
        publish()
    }

    private fun drift() {
        clock += 1.0 / 30
        // Small and slow. Without a sensor the player should rest nearly square to the eye.
        ease(Size((sin(clock * 0.31) * 0.14).toFloat(), (cos(clock * 0.23) * 0.10).toFloat()))
    }

    /** Swift's `ease(toward:)`. */
    private fun ease(toward: Size) {
        base = Size(base.width + (toward.width - base.width) * 0.16f, base.height + (toward.height - base.height) * 0.16f)
        publish()
    }

    /** Publishes a new tilt only when it has moved enough to see, so a phone lying still redraws nothing. */
    private fun publish() {
        val next = Size(
            min(1f, max(-1f, base.width + nudge.width)),
            min(1f, max(-1f, base.height + nudge.height)),
        )
        if (abs(next.width - tilt.width) > 0.002f || abs(next.height - tilt.height) > 0.002f) {
            tilt = next
        }
    }

    private companion object {
        /** CoreMotion was asked for 60 updates a second. */
        const val samplePeriod = 1_000_000_000L / 60
        const val sampleMicros = 1_000_000 / 60
    }
}

/**
 * Tips the whole player with the light, in perspective, as one rigid body. Every part is inside
 * this, so nothing can slide against anything else. The angle is kept small: the phone is already
 * turning in the hand, and this only has to hint at it.
 *
 * The same layer also moves and scales the player whole to where `place` puts it, so the tilt and
 * the place are one transform and no part is ever offset on its own.
 */
@Composable
fun Tilted(
    light: Light,
    modifier: Modifier = Modifier,
    place: DeviceLayout.Place = DeviceLayout.Place(),
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                // SwiftUI turns the content about its center with a vanishing point max(w, h) / 0.3
                // away, then scales it from its top left corner and moves it. One layer does all of it:
                // scaling about the center instead and moving by what that leaves over lands every
                // point in the same place. Skia's camera distance is in inches of 72 pixels.
                // Compose turns the same way as SwiftUI for the same angle: a positive turn about
                // the vertical axis brings the left edge forward, and about the horizontal axis the
                // bottom. Measured on both.
                val tilt = light.tilt
                rotationY = tilt.width * 3f
                rotationX = -tilt.height * 2.4f
                cameraDistance = max(size.width, size.height) / perspective / 72f
                transformOrigin = TransformOrigin.Center
                scaleX = place.scale
                scaleY = place.scale
                translationX = place.offset.x + (place.scale - 1f) * size.width / 2f
                translationY = place.offset.y + (place.scale - 1f) * size.height / 2f
            },
        content = content,
    )
}

private const val perspective = 0.3f

/**
 * The photograph, placed for a layout. `Housing` cuts its layers out of this. It is decoded at the
 * size it is drawn, off the main thread, and is nothing for the frame or two that takes.
 */
@Composable
fun ShellArt(layout: DeviceLayout, modifier: Modifier = Modifier) {
    val picture = rememberShellPicture(layout) ?: return
    Canvas(modifier.fillMaxSize().clearAndSetSemantics {}) { drawArt(picture, layout) }
}

/**
 * Decodes and keeps the two photographs at the size a layout draws them. A picture within a couple
 * of pixels of the size asked for is used as it is: it is drawn scaled to the layout anyway.
 */
internal object ShellPictures {
    private class Kept(val material: ShellMaterial, val picture: ImageBitmap)

    private val kept = ArrayList<Kept>()

    private fun size(layout: DeviceLayout) = Pair(max(1, layout.art.width.roundToInt()), max(1, layout.art.height.roundToInt()))

    @Synchronized
    fun cached(material: ShellMaterial, width: Int, height: Int): ImageBitmap? =
        kept.firstOrNull { it.material == material && abs(it.picture.width - width) <= 2 && abs(it.picture.height - height) <= 2 }?.picture

    fun cached(layout: DeviceLayout): ImageBitmap? = size(layout).let { (width, height) -> cached(layout.material, width, height) }

    suspend fun load(context: Context, layout: DeviceLayout): ImageBitmap {
        val (width, height) = size(layout)
        return load(context, layout.material, width, height)
    }

    /**
     * Decodes the other material's photograph ahead of time, so a change of material has it at
     * once, as the iPhone's asset catalog does. The LCD is the same in both layouts, so its size
     * gives the other photograph's.
     */
    suspend fun prepareOther(context: Context, layout: DeviceLayout) {
        val lcd = layout.lcd.width
        if (layout.material == ShellMaterial.metal) {
            val scale = lcd / Art.glassW.toFloat()
            load(context, ShellMaterial.clear, (Art.width * scale).roundToInt(), (Art.height * scale).roundToInt())
        } else {
            val scale = lcd / (Classic.displayShare * Classic.windowW).toFloat()
            load(context, ShellMaterial.metal, (Classic.width * scale).roundToInt(), (Classic.height * scale).roundToInt())
        }
    }

    private suspend fun load(context: Context, material: ShellMaterial, width: Int, height: Int): ImageBitmap {
        cached(material, width, height)?.let { return it }
        val name = if (material == ShellMaterial.metal) "art/Classic.jpg" else "art/Faceplate.png"
        val picture = withContext(Dispatchers.Default) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.assets, name)) { decoder, _, _ ->
                decoder.setTargetSize(max(1, width), max(1, height))
                // A software bitmap, so it can be sampled through a BitmapShader on every version.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }.asImageBitmap()
        }
        synchronized(this) {
            // One of each material at the current size is all the player ever shows.
            kept.removeAll { it.material == material }
            kept.add(Kept(material, picture))
        }
        return picture
    }
}

@Composable
internal fun rememberShellPicture(layout: DeviceLayout): ImageBitmap? {
    val context = LocalContext.current
    return produceState(ShellPictures.cached(layout), layout.material, layout.art.size) {
        value = ShellPictures.load(context.applicationContext, layout)
        ShellPictures.prepareOther(context.applicationContext, layout)
    }.value
}

/** Draws the photograph where the layout puts it. */
internal fun DrawScope.drawArt(picture: ImageBitmap, layout: DeviceLayout, colorFilter: ColorFilter? = null) {
    val art = layout.art
    withTransform({
        translate(art.left, art.top)
        scale(art.width / picture.width, art.height / picture.height, pivot = Offset.Zero)
    }) {
        drawImage(picture, colorFilter = colorFilter)
    }
}

/** The photograph as a shader, for the runtime shaders to sample. */
internal fun artShader(picture: ImageBitmap, layout: DeviceLayout): BitmapShader =
    BitmapShader(picture.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        val art = layout.art
        setLocalMatrix(Matrix().apply {
            setScale(art.width / picture.width, art.height / picture.height)
            postTranslate(art.left, art.top)
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) filterMode = BitmapShader.FILTER_MODE_LINEAR
    }

/**
 * Each transparent finish is the violet photograph regraded, the way `Source/style.css` does it.
 * SwiftUI's hue rotation and saturation are the CSS filter matrices, brightness adds and contrast
 * turns about the middle, all on gamma-encoded sRGB, so each grade is one color matrix.
 */
internal class FinishGrade(finish: ShellFinish) {
    /** The 4×5 color matrix, offsets 0 to 255 as Android takes them. Null for the photograph as it is. */
    val matrix: FloatArray? = when (finish) {
        ShellFinish.violet -> null
        ShellFinish.smoke -> grade(saturation = 0.01f, contrast = 1.04f)
        ShellFinish.glacier -> grade(hue = 250f, saturation = 0.8f)
        ShellFinish.cobalt -> grade(hue = -48f, saturation = 1.05f)
        ShellFinish.ember -> grade(hue = 96f, saturation = 1.08f)
        // Lighter than the others, or it reads as magenta. The contrast keeps the wheel black.
        ShellFinish.rose -> grade(hue = 42f, saturation = 1.08f, brightness = 0.04f, contrast = 1.1f)
        ShellFinish.bone -> grade(saturation = 0.12f, brightness = 0.05f, contrast = 0.96f)
    }

    val filter: ColorFilter? by lazy { matrix?.let { ColorFilter.colorMatrix(ColorMatrix(it)) } }

    companion object {
        /** In SwiftUI's order: hue, then saturation, then brightness, then contrast. */
        fun grade(hue: Float = 0f, saturation: Float = 1f, brightness: Float = 0f, contrast: Float = 1f): FloatArray {
            var matrix = hueMatrix(hue)
            matrix = then(matrix, saturationMatrix(saturation))
            matrix = then(matrix, linear(1f, brightness))
            matrix = then(matrix, linear(contrast, 0.5f * (1f - contrast)))
            return matrix
        }

        fun hueMatrix(degrees: Float): FloatArray {
            val angle = degrees * PI.toFloat() / 180f
            val c = cos(angle)
            val s = sin(angle)
            return floatArrayOf(
                0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f, 0f, 0f,
                0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f, 0f, 0f,
                0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        }

        fun saturationMatrix(s: Float): FloatArray = floatArrayOf(
            0.213f + 0.787f * s, 0.715f - 0.715f * s, 0.072f - 0.072f * s, 0f, 0f,
            0.213f - 0.213f * s, 0.715f + 0.285f * s, 0.072f - 0.072f * s, 0f, 0f,
            0.213f - 0.213f * s, 0.715f - 0.715f * s, 0.072f + 0.928f * s, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )

        /** Each channel times `scale`, plus `offset` (0 to 1). */
        fun linear(scale: Float, offset: Float): FloatArray = floatArrayOf(
            scale, 0f, 0f, 0f, offset * 255f,
            0f, scale, 0f, 0f, offset * 255f,
            0f, 0f, scale, 0f, offset * 255f,
            0f, 0f, 0f, 1f, 0f,
        )

        /** `first`, then `second`. */
        fun then(first: FloatArray, second: FloatArray): FloatArray {
            val out = FloatArray(20)
            for (row in 0 until 4) {
                for (column in 0 until 5) {
                    var sum = if (column == 4) second[row * 5 + 4] else 0f
                    for (k in 0 until 4) sum += second[row * 5 + k] * first[k * 5 + column]
                    out[row * 5 + column] = sum
                }
            }
            return out
        }
    }
}

/**
 * The housing. Both are photographs, and nothing in them moves against anything else. Depth comes
 * from shading that stays put: the frame's shadow on the board, and the wheel's shadow, which leans
 * a point or two away from the light.
 *
 * As on the iPhone the photograph is the layout's: a clear body drawn for a metal layout, as it is
 * while the metal one fades in over it, shows the metal photograph.
 */
@Composable
fun Housing(
    layout: DeviceLayout,
    finish: ShellFinish,
    material: ShellMaterial,
    light: Light,
    modifier: Modifier = Modifier,
) {
    val picture = rememberShellPicture(layout)
    val reduceMotion = LocalReduceMotion.current
    // A change of finish fades the old grade out and the new one in, as SwiftUI does when the
    // grade's branch changes. The metal finish is a shader's argument, which changes at once.
    val fade = if (reduceMotion) snap() else tween<Float>(250, easing = EaseInOut)
    // Its own layer, kept between frames: the housing changes only with the light and the finish,
    // and the wheel and the LCD in front of it change far more often.
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .background(Color.Black)
            .clearAndSetSemantics {},
    ) {
        if (picture == null) return@Box
        if (material == ShellMaterial.metal) {
            Metal(layout, finish, light, picture)
        } else {
            Crossfade(finish, animationSpec = fade, label = "plastic") { shown ->
                Plastic(layout, light, picture, FinishGrade(shown))
            }
            Canvas(Modifier.fillMaxSize()) { boardShade(layout) }
            Crossfade(finish, animationSpec = fade, label = "wheel") { shown ->
                val grade = FinishGrade(shown)
                // The wheel drawn again over its own shadow, in exactly the place the photograph has it.
                Box(Modifier.fillMaxSize()) {
                    WheelShadow(layout, light)
                    Canvas(Modifier.fillMaxSize()) {
                        val disc = layout.wheel
                        clipPath(Path().apply { addOval(disc) }) { drawArt(picture, layout, grade.filter) }
                    }
                }
            }
        }
    }
}

/** The frame around the opening throws its shadow onto the board behind it. */
private fun DrawScope.boardShade(layout: DeviceLayout) {
    val opening = layout.boardWindow
    val shape = continuousRoundRect(opening, 14 * layout.scale)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val bounds = opening.inflate(8.dp.toPx())
        val count = native.saveLayer(bounds.left, bounds.top, bounds.right, bounds.bottom, null)
        val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 7.dp.toPx()
            color = android.graphics.Color.argb(0.7f, 0f, 0f, 0f)
            maskFilter = blur(4.dp.toPx())
        }
        native.drawPath(shape, stroke)
        val mask = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        native.drawPath(shape, mask)
        native.restoreToCount(count)
    }
}

/** The base photograph with its dye answering the light. */
@Composable
private fun Plastic(layout: DeviceLayout, light: Light, picture: ImageBitmap, grade: FinishGrade) {
    val shader = remember(picture, layout) {
        if (Shaders.available) plasticShader(picture, layout) else null
    }
    Canvas(Modifier.fillMaxSize()) {
        if (shader == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            drawArt(picture, layout, grade.filter)
            return@Canvas
        }
        drawPlastic(shader, layout, light, grade)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun DrawScope.drawPlastic(shader: Any, layout: DeviceLayout, light: Light, grade: FinishGrade) {
    shader as RuntimeShader
    val shell = layout.shell
    val tilt = light.tilt
    shader.setFloatUniform("shell", shell.left / density, shell.top / density, shell.width / density, shell.height / density)
    shader.setFloatUniform("tilt", tilt.width, tilt.height)
    shader.setFloatUniform("density", density)
    drawRect(ShaderBrush(shader), topLeft = layout.art.topLeft, size = layout.art.size, colorFilter = grade.filter)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun plasticShader(picture: ImageBitmap, layout: DeviceLayout): Any =
    Shaders.colorEffect(RuntimeShader(Shaders.shellPlastic), artShader(picture, layout))

/** The wheel stands off the board, so it shades the side away from the light. */
@Composable
private fun WheelShadow(layout: DeviceLayout, light: Light) {
    Canvas(Modifier.fillMaxSize()) {
        val disc = layout.wheel
        val tilt = light.tilt
        val shifted = disc.translate((2f - tilt.width * 1.5f).dp.toPx(), (4.5f - tilt.height * 1.5f).dp.toPx())
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(0.6f, 0f, 0f, 0f)
                maskFilter = blur(6.dp.toPx())
            }
            canvas.nativeCanvas.drawOval(shifted.left, shifted.top, shifted.right, shifted.bottom, paint)
        }
    }
}

/** The metal player: the silver photograph, dyed and lit for the chosen finish. */
@Composable
private fun Metal(layout: DeviceLayout, finish: ShellFinish, light: Light, picture: ImageBitmap) {
    val shader = remember(picture, layout) {
        if (Shaders.available) metalShader(picture, layout) else null
    }
    Canvas(Modifier.fillMaxSize()) {
        // Just inside the photographed edge, so none of the backdrop comes along.
        val inset = 1.5f.dp.toPx()
        val outline = continuousRoundRect(
            layout.shell.deflate(inset),
            max(0f, layout.cornerRadius - inset),
        )
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val count = native.saveLayer(0f, 0f, size.width, size.height, null)
            if (shader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                drawClassicFinish(shader, layout, finish, light)
            } else {
                plainMetal(picture, layout, finish)
            }
            // The softened outline goes into a layer of its own, which then keeps only what lies
            // under it. A blurred path drawn straight with DST_IN is drawn as if it had no blend mode.
            val keep = android.graphics.Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
            val mask = native.saveLayer(0f, 0f, size.width, size.height, keep)
            val soft = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                maskFilter = blur(0.6f.dp.toPx())
            }
            native.drawPath(outline, soft)
            native.restoreToCount(mask)
            native.restoreToCount(count)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun metalShader(picture: ImageBitmap, layout: DeviceLayout): Any =
    Shaders.colorEffect(RuntimeShader(Shaders.classicFinish), artShader(picture, layout))

/** The black glass over the display in the metal photograph. */
private fun classicWindow(layout: DeviceLayout): Rect {
    val scale = layout.scale
    return Rect(
        offset = Offset(layout.art.left + Classic.windowX.toFloat() * scale, layout.art.top + Classic.windowY.toFloat() * scale),
        size = Size(Classic.windowW.toFloat() * scale, Classic.windowH.toFloat() * scale),
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun DrawScope.drawClassicFinish(picked: Any, layout: DeviceLayout, finish: ShellFinish, light: Light) {
    val shader = picked as RuntimeShader
    val d = density
    val window = classicWindow(layout)
    val shell = layout.shell
    val wheel = layout.wheel
    val dye = Theme.anodize(finish)
    val tilt = light.tilt
    shader.setFloatUniform("shell", shell.left / d, shell.top / d, shell.width / d, shell.height / d)
    shader.setFloatUniform("window", window.left / d, window.top / d, window.width / d, window.height / d)
    shader.setFloatUniform("windowRadius", Classic.windowCorner.toFloat() * layout.scale / d)
    shader.setFloatUniform("wheel", wheel.center.x / d, wheel.center.y / d, wheel.width / 2 / d)
    shader.setFloatUniform("capRadius", layout.capRadius / d)
    shader.setFloatUniform("dye", dye[0], dye[1], dye[2])
    shader.setFloatUniform("dark", if (finish == ShellFinish.smoke) 1f else 0f)
    shader.setFloatUniform("tilt", tilt.width, tilt.height)
    shader.setFloatUniform("density", d)
    drawRect(ShaderBrush(shader), topLeft = layout.art.topLeft, size = layout.art.size)
}

/**
 * Below Android 13: the photograph with the dye multiplied in. The studio light is evened out
 * across the face, the wheel stays pale (or turns dark for the black player) and the glass is left
 * as it was. The pool of light, the flecks and the light's answer to the tilt need the shader.
 */
private fun DrawScope.plainMetal(picture: ImageBitmap, layout: DeviceLayout, finish: ShellFinish) {
    val dye = Theme.anodize(finish)
    // The shader keeps 35% of the color and takes the rest from the luminance, then dyes it.
    fun dyed(r: Float, g: Float, b: Float, gain: Float): FloatArray {
        val out = FloatArray(20)
        val tint = floatArrayOf(r, g, b)
        for (row in 0 until 3) {
            out[row * 5 + 0] = gain * tint[row] * 0.65f * 0.299f
            out[row * 5 + 1] = gain * tint[row] * 0.65f * 0.587f
            out[row * 5 + 2] = gain * tint[row] * 0.65f * 0.114f
            out[row * 5 + row] += gain * tint[row] * 0.35f
        }
        out[18] = 1f
        return out
    }
    val aluminum = ColorFilter.colorMatrix(ColorMatrix(dyed(dye[0], dye[1], dye[2], 1f)))
    drawArt(picture, layout, aluminum)
    // The lamp sat to the left: the face is lifted by up to half toward the right, added on top.
    val shell = layout.shell
    drawContext.canvas.saveLayer(layout.art, Paint().apply { blendMode = BlendMode.Plus })
    drawArt(picture, layout, aluminum)
    drawRect(
        Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 0f),
            1f to Color.Black.copy(alpha = 0.5f * 0.88f),
            startX = shell.left + 0.12f * shell.width,
            endX = shell.right,
        ),
        topLeft = layout.art.topLeft,
        size = layout.art.size,
        blendMode = BlendMode.DstIn,
    )
    drawContext.canvas.restore()
    // The wheel's ring, without the dye, at the light the face has at the wheel's center.
    val wheel = layout.wheel
    val u = (wheel.center.x - shell.left) / shell.width
    val v = (wheel.center.y - shell.top) / shell.height
    val lift = 1f + 0.5f * (u - 0.12f).coerceIn(0f, 1f) + 0.06f * (v - 0.5f).coerceIn(0f, 1f)
    val ring = Path().apply {
        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        addOval(wheel)
        addOval(Rect(wheel.center, layout.capRadius))
    }
    clipPath(ring) {
        if (finish == ShellFinish.smoke) {
            // The negative of the pale wheel, in two steps so the clamp falls where the shader's does.
            val level = FloatArray(20).apply {
                for (row in 0 until 3) {
                    this[row * 5 + 0] = -3.02f * lift * 0.299f
                    this[row * 5 + 1] = -3.02f * lift * 0.587f
                    this[row * 5 + 2] = -3.02f * lift * 0.114f
                    this[row * 5 + 4] = 2.36f * 255f
                }
                this[18] = 1f
            }
            drawContext.canvas.saveLayer(layout.art, Paint().apply { colorFilter = ColorFilter.colorMatrix(ColorMatrix(FinishGrade.linear(0.92f, 0.035f))) })
            drawArt(picture, layout, ColorFilter.colorMatrix(ColorMatrix(level)))
            drawContext.canvas.restore()
        } else {
            drawArt(picture, layout, ColorFilter.colorMatrix(ColorMatrix(dyed(1f, 1f, 1f, lift * 0.97f))))
        }
    }
    // The black glass stays as it was photographed.
    clipPath(continuousRoundRect(classicWindow(layout), Classic.windowCorner.toFloat() * layout.scale).asComposePath()) {
        drawArt(picture, layout)
    }
}

/**
 * One light over the whole face: housing bevels and gloss, glare on the LCD glass, the matte sheen
 * of the wheel, and the hot spot on the center cap. `press.depth` is eased out by the caller when
 * the finger lifts.
 */
@Composable
fun LightPass(
    layout: DeviceLayout,
    light: Light,
    press: WheelPress,
    material: ShellMaterial,
    modifier: Modifier = Modifier,
) {
    val shader = remember { if (Shaders.available) lightShader() else null }
    val metal = material == ShellMaterial.metal
    Canvas(modifier.fillMaxSize().clearAndSetSemantics {}) {
        if (shader == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            plainLight(layout)
            return@Canvas
        }
        drawLight(shader, layout, light, press, metal)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun DrawScope.drawLight(picked: Any, layout: DeviceLayout, light: Light, press: WheelPress, metal: Boolean) {
    val shader = picked as RuntimeShader
    val d = density
    val shell = layout.shell
    val lcd = layout.lcd
    val wheel = layout.wheel
    val tilt = light.tilt
    shader.setFloatUniform("shell", shell.left / d, shell.top / d, shell.width / d, shell.height / d)
    shader.setFloatUniform("radius", layout.cornerRadius / d)
    shader.setFloatUniform("lcd", lcd.left / d, lcd.top / d, lcd.width / d, lcd.height / d)
    shader.setFloatUniform("wheel", wheel.center.x / d, wheel.center.y / d, wheel.width / 2 / d)
    shader.setFloatUniform("capRadius", layout.capRadius / d)
    shader.setFloatUniform("tilt", tilt.width, tilt.height)
    shader.setFloatUniform("press", press.offset.width / d, press.offset.height / d, press.depth)
    shader.setFloatUniform("shine", if (metal) 0.12f else 1f)
    shader.setFloatUniform("relief", if (metal) 0f else 1f)
    shader.setFloatUniform("density", d)
    // The shader leaves everything outside the housing unlit, so only the housing is drawn.
    drawRect(ShaderBrush(shader), topLeft = shell.topLeft, size = shell.size)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun lightShader(): Any = RuntimeShader(Shaders.deviceLight)

/** Below Android 13: only the shadow the bezel throws onto the LCD, which gives the glass its depth. */
private fun DrawScope.plainLight(layout: DeviceLayout) {
    val lcd = layout.lcd
    val shade = Color(0.02f, 0f, 0.04f)
    fun band(alpha: Float, from: Offset, to: Offset) = Brush.linearGradient(
        0f to shade.copy(alpha = alpha),
        1f to shade.copy(alpha = 0f),
        start = from,
        end = to,
    )
    drawRect(band(0.42f, lcd.topLeft, lcd.topLeft + Offset(0f, 7.dp.toPx())), lcd.topLeft, lcd.size)
    drawRect(band(0.26f, lcd.topLeft, lcd.topLeft + Offset(5.dp.toPx(), 0f)), lcd.topLeft, lcd.size)
    drawRect(band(0.12f, lcd.topRight, lcd.topRight - Offset(3.dp.toPx(), 0f)), lcd.topLeft, lcd.size)
    drawRect(band(0.10f, lcd.bottomLeft, lcd.bottomLeft - Offset(0f, 3.dp.toPx())), lcd.topLeft, lcd.size)
}

/**
 * The LCD glass: content goes through the panel shader, then picks up the backlight state.
 * `size` is in pixels and already whole. `power` is eased by the caller as the backlight ramps up
 * at boot. Below Android 13 the panel is flat, dimmed by the backlight.
 */
@Composable
fun LCDGlass(
    size: Size,
    light: Light,
    power: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val shader = remember { if (Shaders.available) panelShader() else null }
    val shape = remember(density) { ContinuousRoundedShape(2.5f * density.density) }
    with(density) {
        Box(modifier.size(size.width.toDp(), size.height.toDp()).clip(shape)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (shader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            renderEffect = panelEffect(shader, size, light.tilt, power, this.density)
                        }
                    }
                    .background(Theme.lcdSurface),
            ) { content() }
            if (shader == null) {
                val lit = 0.16f + (1f - 0.16f) * power
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - lit)))
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun panelShader(): Any = RuntimeShader(Shaders.lcdPanel)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun panelEffect(picked: Any, size: Size, tilt: Size, power: Float, density: Float): androidx.compose.ui.graphics.RenderEffect {
    val shader = picked as RuntimeShader
    // Four device pixels to one LCD pixel on a 3x phone, three below that: about 280 across.
    val pitch = (if (density >= 3f) 4f else 3f) / max(density, 1f)
    shader.setFloatUniform("size", size.width / density, size.height / density)
    shader.setFloatUniform("pitch", pitch)
    shader.setFloatUniform("tilt", tilt.width, tilt.height)
    shader.setFloatUniform("power", power)
    shader.setFloatUniform("density", density)
    return Shaders.layerEffect(shader).asComposeRenderEffect()
}

/** Where the wheel is being pushed, for the light pass. `offset` is from the wheel center, in pixels. */
data class WheelPress(val offset: Size = Size.Zero, val depth: Float = 0f)

// MARK: Shapes and helpers

/**
 * SwiftUI's continuous rounded rectangle: the curvature eases into the straight edges instead of
 * starting at once, as a circular corner does. These are the curves UIKit draws.
 */
internal fun continuousRoundRect(rect: Rect, radius: Float): android.graphics.Path {
    val path = android.graphics.Path()
    val r = max(0f, min(radius, min(rect.width, rect.height) / 2f / 1.52866483f))
    if (r <= 0f) {
        path.addRect(rect.left, rect.top, rect.right, rect.bottom, android.graphics.Path.Direction.CW)
        return path
    }
    // Each corner as (back along the edge coming in, along the edge going out), in radii.
    val corners = arrayOf(
        floatArrayOf(rect.right, rect.top, 1f, 0f, 0f, 1f),
        floatArrayOf(rect.right, rect.bottom, 0f, 1f, -1f, 0f),
        floatArrayOf(rect.left, rect.bottom, -1f, 0f, 0f, -1f),
        floatArrayOf(rect.left, rect.top, 0f, -1f, 1f, 0f),
    )
    fun x(c: FloatArray, back: Float, out: Float) = c[0] - back * r * c[2] + out * r * c[4]
    fun y(c: FloatArray, back: Float, out: Float) = c[1] - back * r * c[3] + out * r * c[5]
    val last = corners[3]
    path.moveTo(x(last, 0f, 1.52866483f), y(last, 0f, 1.52866483f))
    for (c in corners) {
        path.lineTo(x(c, 1.52866483f, 0f), y(c, 1.52866483f, 0f))
        path.cubicTo(x(c, 1.08849323f, 0f), y(c, 1.08849323f, 0f), x(c, 0.86840689f, 0f), y(c, 0.86840689f, 0f), x(c, 0.66993427f, 0.06549600f), y(c, 0.66993427f, 0.06549600f))
        path.lineTo(x(c, 0.63149399f, 0.07491100f), y(c, 0.63149399f, 0.07491100f))
        path.cubicTo(x(c, 0.37282392f, 0.16905899f), y(c, 0.37282392f, 0.16905899f), x(c, 0.16905899f, 0.37282392f), y(c, 0.16905899f, 0.37282392f), x(c, 0.07491100f, 0.63149399f), y(c, 0.07491100f, 0.63149399f))
        path.lineTo(x(c, 0.06549600f, 0.66993427f), y(c, 0.06549600f, 0.66993427f))
        path.cubicTo(x(c, 0f, 0.86840689f), y(c, 0f, 0.86840689f), x(c, 0f, 1.08849323f), y(c, 0f, 1.08849323f), x(c, 0f, 1.52866483f), y(c, 0f, 1.52866483f))
    }
    path.close()
    return path
}

/** `RoundedRectangle(cornerRadius:style: .continuous)` as a Compose shape. The radius is in pixels. */
internal class ContinuousRoundedShape(private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(continuousRoundRect(Rect(Offset.Zero, size), radius).asComposePath())
}

/** SwiftUI's blur radius is the Gaussian's standard deviation. Android's mask filter takes a radius it turns into one. */
internal fun blur(sigma: Float): BlurMaskFilter =
    BlurMaskFilter(max(0.01f, (sigma - 0.5f) / 0.57735f), BlurMaskFilter.Blur.NORMAL)
