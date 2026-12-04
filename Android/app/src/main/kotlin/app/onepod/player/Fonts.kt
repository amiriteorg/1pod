package app.onepod.player

import android.content.res.AssetManager
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * The player's typeface: Source Sans 3, the open successor to the Myriad these players were set
 * in, under the SIL Open Font License (see CREDITS.md). Read from the app's assets.
 */
object Fonts {
    private var family: FontFamily? = null

    fun install(assets: AssetManager) {
        if (family != null) return
        family = FontFamily(
            Font("fonts/SourceSans3-Bold.ttf", assets, FontWeight.Bold),
            Font("fonts/SourceSans3-Semibold.ttf", assets, FontWeight.SemiBold),
        )
    }

    val lcd: FontFamily get() = family ?: FontFamily.SansSerif

    /** It runs a little small for its size next to the system face, so it is set slightly larger, as on the iPhone. */
    fun lcdSize(points: Float): TextUnit = (points * 1.09f).sp
}
