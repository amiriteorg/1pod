package app.onepod.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import app.onepod.core.LCDAccent
import app.onepod.core.ShellFinish
import app.onepod.core.ShellMaterial
import app.onepod.core.WheelTint
import app.onepod.core.formatBookClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Ported from iOS/1Pod/Theme.swift. Lengths here are in pixels of the phone's screen: the
// iPhone lays out in points and snaps the LCD to whole points; Android snaps it to whole pixels.

/** Colors copied from `Figma/design-tokens.json` mode `3:0`. Glacier is absent from that file; it stays `#92bbaa`. */
object Tokens {
    val paper = Color(0.9372549f, 0.93333334f, 0.91764706f)
    val ink = Color(0.14509805f, 0.13725491f, 0.16470589f)
    val muted = Color(0.38431373f, 0.36862746f, 0.4f)
    val hairline = Color(0.7921569f, 0.78431374f, 0.7647059f)
    val lcdSurface = Color(0.9137255f, 0.92941177f, 0.88235295f)
    val lcdInk = Color(0.14509805f, 0.19607843f, 0.17254902f)
    val lcdSecondary = Color(0.2901961f, 0.35686275f, 0.3137255f)
    val lcdTitle = Color(0.79607844f, 0.8352941f, 0.8392157f)
    val lcdSelection = Color(0.21568628f, 0.49803922f, 0.69803923f)
    val lcdProgress = Color(0.40784314f, 0.6431373f, 0.8235294f)
    val lcdRule = Color(0.6117647f, 0.6627451f, 0.6392157f)
    val violet = Color(0.6784314f, 0.5294118f, 0.7921569f)
    val smoke = Color(0.5372549f, 0.5411765f, 0.54901963f)
    val legend = Color(0.9607843f, 0.9529412f, 0.9411765f)
    val glacier = Color(146 / 255f, 187 / 255f, 170 / 255f)
}

/**
 * LCD interior lengths from the player master `5:337`, whose screen is 326×242.
 * `Scripts/check-native-design.py` compares the iPhone's copy of these with the SVG export.
 */
object Measured {
    const val lcdX = 37.3
    const val lcdY = 36.1001
    const val lcdW = 326.0
    const val lcdH = 242.0
    const val statusH = 29.0
    const val coverX = 50.3
    const val coverY = 102.1
    const val coverSide = 105.0
    const val progressX = 50.3
    const val progressY = 231.1
    const val progressW = 299.0
    const val progressH = 9.0
    const val minHit = 44.0
    /** A menu row on the 242-tall master screen. The click wheel is the control; rows are not sized as touch targets. */
    const val menuRow = 27.0
    /** Black kept on each side of the housing, in points (dp), so it has room to tip toward the eye. */
    const val sideInset = 10.0
}

/** Pixel landmarks in the `Faceplate` photograph, 1024×1536. */
object Art {
    const val width = 1024.0
    const val height = 1536.0
    const val shellLeft = 60.0
    const val shellRight = 964.0
    const val shellTop = 10.0
    const val shellBottom = 1523.0
    const val shellCorner = 72.0
    const val glassX = 146.0
    const val glassY = 93.0
    const val glassW = 731.0
    const val glassH = 541.0
    const val wheelX = 511.0
    const val wheelY = 1067.0
    const val wheelR = 283.0
    const val capR = 100.0
    /** The opening in the housing that the circuit board shows through. */
    const val boardX = 114.0
    const val boardY = 802.0
    const val boardW = 797.0
    const val boardH = 660.0
}

/**
 * Pixel landmarks in the `Classic` photograph, 1690×2810: a silver sixth-generation player seen
 * front on. Photograph by Michał Sulik, CC BY 3.0, cropped. See CREDITS.md.
 */
object Classic {
    const val width = 1690.0
    const val height = 2810.0
    const val bodyLeft = 43.0
    const val bodyRight = 1644.0
    const val bodyTop = 45.0
    const val bodyBottom = 2764.0
    const val bodyCorner = 122.0
    /** The black glass over the display. */
    const val windowX = 158.0
    const val windowY = 159.0
    const val windowW = 1370.0
    const val windowH = 1054.0
    const val windowCorner = 24.0
    const val wheelX = 843.0
    const val wheelY = 1967.0
    const val wheelR = 499.0
    const val capR = 181.0
    /** How much of the window's width the lit display fills, as on the player itself. */
    const val displayShare = 0.955
}

/**
 * The photographed player at its own proportions, as wide as the phone allows. It is never
 * cropped or stretched. What the phone has left over, above and below, stays black, which on an
 * OLED panel is simply off.
 *
 * The LCD is placed from the clear housing and stays exactly there in metal. The metal photograph
 * is then laid around it, so its black window frames the same screen.
 */
data class DeviceLayout(
    val canvas: Size,
    /** Screen pixels per photograph pixel. */
    val scale: Float,
    val material: ShellMaterial,
    /** Where the whole photograph lands. */
    val art: Rect,
    /** The housing's outline inside it. */
    val shell: Rect,
    val lcd: Rect,
    val wheel: Rect,
    val capRadius: Float,
    val cornerRadius: Float,
) {
    /** The opening in the clear housing that the circuit board shows through. */
    val boardWindow: Rect
        get() = Rect(
            offset = Offset(art.left + Art.boardX.toFloat() * scale, art.top + Art.boardY.toFloat() * scale),
            size = Size(Art.boardW.toFloat() * scale, Art.boardH.toFloat() * scale),
        )

    /** Where a player laid out here has to be put to sit where `seat` says: how much smaller, and how far over. */
    data class Place(val scale: Float = 1f, val offset: Offset = Offset.Zero)

    fun place(seat: DeviceLayout): Place {
        val ratio = seat.scale / scale
        // Whole pixels, so the LCD's dots stay on the screen's.
        return Place(
            scale = ratio,
            offset = Offset(
                (seat.shell.left - shell.left * ratio).roundToInt().toFloat(),
                (seat.shell.top - shell.top * ratio).roundToInt().toFloat(),
            ),
        )
    }

    companion object {
        /**
         * Lays the player out on a canvas of `canvas` pixels. `density` is pixels per dp; the
         * insets are in pixels.
         */
        fun measure(
            canvas: Size,
            density: Float,
            safeTop: Float,
            safeBottom: Float,
            material: ShellMaterial = ShellMaterial.clear,
            lowered: Boolean = false,
        ): DeviceLayout {
            val shellW = (Art.shellRight - Art.shellLeft).toFloat()
            val shellH = (Art.shellBottom - Art.shellTop).toFloat()
            val top = max(safeTop, 8 * density)
            val bottom = max(safeBottom, 8 * density)
            val room = Size(
                max(1f, canvas.width - Measured.sideInset.toFloat() * density * 2),
                max(1f, canvas.height - top - bottom),
            )
            val scale = min(room.width / shellW, room.height / shellH)
            // Centered between the insets, or resting on the bottom one to bring the wheel lower.
            val slack = room.height - shellH * scale
            val shell = Rect(
                offset = Offset((canvas.width - shellW * scale) / 2, top + if (lowered) slack else slack / 2),
                size = Size(shellW * scale, shellH * scale),
            )
            val art = Rect(
                offset = Offset(shell.left - Art.shellLeft.toFloat() * scale, shell.top - Art.shellTop.toFloat() * scale),
                size = Size(Art.width.toFloat() * scale, Art.height.toFloat() * scale),
            )
            val lcd = Rect(
                offset = Offset(art.left + Art.glassX.toFloat() * scale, art.top + Art.glassY.toFloat() * scale),
                size = Size(Art.glassW.toFloat() * scale, Art.glassH.toFloat() * scale),
            ).snapped()
            if (material != ShellMaterial.metal) {
                val radius = Art.wheelR.toFloat() * scale
                val center = Offset(art.left + Art.wheelX.toFloat() * scale, art.top + Art.wheelY.toFloat() * scale)
                return DeviceLayout(
                    canvas = canvas,
                    scale = scale,
                    material = ShellMaterial.clear,
                    art = art,
                    shell = shell,
                    lcd = lcd,
                    wheel = Rect(center, radius),
                    capRadius = Art.capR.toFloat() * scale,
                    cornerRadius = Art.shellCorner.toFloat() * scale,
                )
            }
            // The same LCD, centered in the black window of the metal photograph.
            val metal = lcd.width / (Classic.displayShare * Classic.windowW).toFloat()
            val window = Size(Classic.windowW.toFloat() * metal, Classic.windowH.toFloat() * metal)
            val classic = Rect(
                offset = Offset(
                    lcd.center.x - window.width / 2 - Classic.windowX.toFloat() * metal,
                    lcd.center.y - window.height / 2 - Classic.windowY.toFloat() * metal,
                ),
                size = Size(Classic.width.toFloat() * metal, Classic.height.toFloat() * metal),
            )
            val radius = Classic.wheelR.toFloat() * metal
            val center = Offset(classic.left + Classic.wheelX.toFloat() * metal, classic.top + Classic.wheelY.toFloat() * metal)
            return DeviceLayout(
                canvas = canvas,
                scale = metal,
                material = ShellMaterial.metal,
                art = classic,
                shell = Rect(
                    offset = Offset(classic.left + Classic.bodyLeft.toFloat() * metal, classic.top + Classic.bodyTop.toFloat() * metal),
                    size = Size(((Classic.bodyRight - Classic.bodyLeft) * metal).toFloat(), ((Classic.bodyBottom - Classic.bodyTop) * metal).toFloat()),
                ),
                lcd = lcd,
                wheel = Rect(center, radius),
                capRadius = Classic.capR.toFloat() * metal,
                cornerRadius = Classic.bodyCorner.toFloat() * metal,
            )
        }

        /** Whole pixels, so the LCD pixel grid lands on the screen's. */
        private fun Rect.snapped(): Rect {
            val x = left.roundToInt().toFloat()
            val y = top.roundToInt().toFloat()
            return Rect(x, y, x + (right - x).roundToInt(), y + (bottom - y).roundToInt())
        }
    }
}

object Theme {
    val paper get() = Tokens.paper
    val ink get() = Tokens.ink
    val muted get() = Tokens.muted
    val hairline get() = Tokens.hairline
    val lcdSurface get() = Tokens.lcdSurface
    val lcdInk get() = Tokens.lcdInk
    val lcdSecondary get() = Tokens.lcdSecondary
    val lcdTitle get() = Tokens.lcdTitle
    val lcdSelection get() = Tokens.lcdSelection
    val lcdProgress get() = Tokens.lcdProgress
    val lcdRule get() = Tokens.lcdRule
    val violet get() = Tokens.violet
    val smoke get() = Tokens.smoke
    val glacier get() = Tokens.glacier
    val legend get() = Tokens.legend
    /** No gold token exists. The center cap stays this contact color. */
    val gold = Color(0.78f, 0.63f, 0.36f)
    val carbon = Color(16 / 255f, 17 / 255f, 23 / 255f)
    val plum = Color(89 / 255f, 56 / 255f, 92 / 255f)
    val accentViolet = Color(101 / 255f, 75 / 255f, 145 / 255f)
    val accentVioletLight = Color(175 / 255f, 153 / 255f, 206 / 255f)
    val accentGreen = Color(56 / 255f, 113 / 255f, 94 / 255f)
    val accentGreenLight = Color(135 / 255f, 179 / 255f, 155 / 255f)
    val accentPink = Color(196 / 255f, 62 / 255f, 116 / 255f)
    val accentPinkLight = Color(232 / 255f, 146 / 255f, 180 / 255f)
    val board = Color(0.09f, 0.08f, 0.10f)
    val copper = Color(0.72f, 0.45f, 0.28f)

    /**
     * What the silver photograph is multiplied by to give each anodized color. Silver is left
     * alone. Rose goes over 1, which lightens: a pink that only darkened the silver came out dusty.
     * Kept as three floats because a Compose Color cannot hold a channel over 1.
     */
    fun anodize(finish: ShellFinish): FloatArray = when (finish) {
        ShellFinish.violet -> floatArrayOf(0.78f, 0.66f, 1.0f)
        ShellFinish.smoke -> floatArrayOf(0.33f, 0.33f, 0.35f)
        ShellFinish.glacier -> floatArrayOf(0.62f, 0.95f, 0.86f)
        ShellFinish.cobalt -> floatArrayOf(0.36f, 0.58f, 1.0f)
        ShellFinish.ember -> floatArrayOf(1.0f, 0.58f, 0.34f)
        ShellFinish.rose -> floatArrayOf(1.24f, 0.66f, 0.86f)
        ShellFinish.bone -> floatArrayOf(1.0f, 1.0f, 1.0f)
    }

    fun selection(accent: LCDAccent): Color = when (accent) {
        LCDAccent.blue -> lcdSelection
        LCDAccent.violet -> accentViolet
        LCDAccent.green -> accentGreen
        LCDAccent.pink -> accentPink
    }

    fun progress(accent: LCDAccent): Color = when (accent) {
        LCDAccent.blue -> lcdProgress
        LCDAccent.violet -> accentVioletLight
        LCDAccent.green -> accentGreenLight
        LCDAccent.pink -> accentPinkLight
    }

    fun wheelTint(tint: WheelTint): Color? = when (tint) {
        WheelTint.original -> null
        WheelTint.carbon -> carbon.copy(alpha = 0.55f)
        WheelTint.plum -> plum.copy(alpha = 0.55f)
    }
}

fun clock(seconds: Double): String = formatBookClock(seconds)

fun shownTitle(title: String): String = title.trim().ifEmpty { "Untitled" }

fun shownArtist(artist: String): String = artist.trim().ifEmpty { "Unknown artist" }
