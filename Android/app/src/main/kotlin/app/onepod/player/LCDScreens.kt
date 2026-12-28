package app.onepod.player

import android.content.Context
import android.graphics.ImageDecoder
import android.util.Xml
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.zIndex
import app.onepod.core.Album
import app.onepod.core.ArchiveShelf
import app.onepod.core.NavCommand
import app.onepod.core.RepeatMode
import app.onepod.core.ShuffleMode
import app.onepod.core.SleepSetting
import app.onepod.core.Track
import app.onepod.core.groupAlbums
import java.util.Locale
import kotlin.math.abs
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideIn
import androidx.compose.animation.slideOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.onepod.core.LCDAccent
import app.onepod.core.Marquee
import app.onepod.core.Page
import app.onepod.core.TrackID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.animation.core.EaseInOut
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import app.onepod.core.Lyrics
import app.onepod.core.currentLyricLine

// Ported from iOS/1Pod/LCDScreens.swift: the parts every page is built from. The LCDScreens view
// itself, the shelf, Now Playing and the other pages read AppModel and are ported with it, into
// this file. Lengths are pixels: `LCDMetrics.unit` is pixels per point of the 326-wide master
// screen, and the few lengths SwiftUI gives in plain points are dp times `LCDMetrics.density`.

/**
 * The player's typeface at `size` pixels: Swift's `Font.lcd(_:strong:)`. Bold, or semibold when not
 * strong, and set 9% larger, as on the iPhone. It ignores the phone's text size, as the LCD's rows
 * are a fixed height.
 */
fun lcdFont(size: Float, density: Density, strong: Boolean = true): TextStyle = TextStyle(
    fontFamily = Fonts.lcd,
    fontWeight = if (strong) FontWeight.Bold else FontWeight.SemiBold,
    fontSize = pixelsToSp(size * 1.09f, density),
)

/** Digits of one width, Swift's `.monospacedDigit()`. */
fun TextStyle.monospacedDigit(): TextStyle = copy(fontFeatureSettings = "tnum")

/** Sizes for everything drawn on the LCD, scaled from the 326-wide master screen. `size` is in pixels. */
data class LCDMetrics(val size: Size, val density: Density) {
    /** Pixels per point of the master screen. */
    val unit: Float = size.width / Measured.lcdW.toFloat()
    val title: Float = max(24f * density.density, (Measured.statusH.toFloat() * unit * 0.86f).roundToInt().toFloat())
    val rows: Int
    val row: Float

    init {
        val free = max(0f, size.height - title)
        rows = max(4, (free / (Measured.menuRow.toFloat() * unit)).roundToInt())
        row = free / rows
    }

    val body: Size get() = Size(size.width, max(0f, size.height - title))

    /** The typeface at `size` pixels. */
    fun lcd(size: Float, strong: Boolean = true): TextStyle = lcdFont(size, density, strong)

    /** Points to pixels, for the lengths SwiftUI gives in plain points. */
    fun points(value: Float): Float = value * density.density

    companion object {
        /** First visible row. The highlight moves inside the window and only pushes it at the edges. */
        fun window(previous: Int, selection: Int, visible: Int, count: Int): Int {
            var top = previous
            if (selection < top) top = selection
            if (selection > top + visible - 1) top = selection - visible + 1
            return max(0, min(top, max(0, count - visible)))
        }
    }
}

/**
 * When the page that is sliding in will have arrived. What is still loading waits for that, so
 * nothing on a page changes while it moves.
 */
object PageClock {
    const val slide = 0.3

    /**
     * When the slide under way ends, on `System.nanoTime`. It starts at now, so nothing waits
     * before the first page moves. (It started at Long.MIN_VALUE once; `arrives - now` then
     * overflowed into a wait of centuries.)
     */
    @Volatile private var arrives = System.nanoTime()

    fun pageChanged() {
        arrives = System.nanoTime() + ((slide + 0.04) * 1e9).toLong()
    }

    suspend fun settled() {
        while (true) {
            val left = arrives - System.nanoTime()
            if (left <= 0) return
            delay(max(5L, left / 1_000_000))
        }
    }
}

/**
 * A page moving in from one side while another moves out to the other. The direction is read as it
 * moves, so the page that leaves goes the way the new one came, whichever way it came itself.
 *
 * Swift's PageSlide is a transition keyed on `Page.screen` that reads `model.forward`; here it is a
 * container: `page` changes, `screen` names it, and a change of name slides. A change that keeps the
 * name, such as the highlight moving, redraws in place. The page that leaves keeps what it showed,
 * takes no touches and is hidden from accessibility. With reduce motion the page changes at once.
 */
@Composable
fun <T> PageSlide(
    page: T,
    screen: (T) -> String,
    forward: () -> Boolean,
    width: Float,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    AnimatedContent(
        targetState = page,
        modifier = modifier,
        contentKey = { screen(it) },
        contentAlignment = Alignment.TopStart,
        transitionSpec = {
            if (reduceMotion) {
                (EnterTransition.None togetherWith ExitTransition.None).using(SizeTransform(clip = false))
            } else {
                val side = if (forward()) 1 else -1
                val motion = tween<IntOffset>((PageClock.slide * 1000).toInt(), easing = pageEasing)
                (
                    slideIn(motion) { IntOffset((side * width).roundToInt(), 0) } togetherWith
                        slideOut(motion) { IntOffset((-side * width).roundToInt(), 0) }
                    ).using(SizeTransform(clip = false))
            }
        },
        label = "page",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics {} else Modifier) {
            content(shown)
            if (leaving) {
                // Over the page, so a touch on it lands here and goes no further.
                Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
            }
        }
    }
}

/** `.timingCurve(0.3, 0, 0.2, 1)`. */
val pageEasing = CubicBezierEasing(0.3f, 0f, 0.2f, 1f)

/** Which screen this is, ignoring the highlighted row. A change here slides the LCD. */
val Page.screen: String
    get() = when (this) {
        is Page.Home -> "home"
        is Page.Music -> "music"
        is Page.Shelf -> "shelf"
        is Page.Album -> "album/${key.artist}/${key.title}"
        is Page.Songs -> "songs"
        is Page.Artists -> "artists"
        is Page.Artist -> "artist/$name"
        is Page.ArtistSongs -> "artist-songs/$name"
        is Page.Folders -> "folders"
        is Page.Folder -> "folder/$name"
        is Page.Albums -> "albums"
        is Page.Compilations -> "compilations"
        is Page.Genres -> "genres"
        is Page.Genre -> "genre/$name"
        is Page.GenreSongs -> "genre-songs/$name"
        is Page.SongMenu -> "song-menu/${id.rawValue}"
        is Page.AlbumMenu -> "album-menu/${key.artist}/${key.title}"
        is Page.OnTheGo -> "on-the-go"
        is Page.UserPlaylist -> "user-playlist/$id"
        is Page.AddToPlaylist -> "add-to-playlist"
        is Page.ConfirmDelete -> "confirm-delete"
        is Page.Audiobooks -> "audiobooks"
        is Page.Audiobook -> "audiobook/${key.author}/${key.title}"
        is Page.Settings -> "settings"
        is Page.ImportMusic -> "import"
        is Page.Extras -> "extras"
        is Page.Extra -> "extra/${app.name}"
        is Page.Podcasts -> "podcasts"
        is Page.PodcastSearch -> "podcasts/search"
        is Page.ServerSearch -> "server/search"
        is Page.PodcastShow -> "podcasts/${show.feed}"
        is Page.Search -> "search"
        is Page.Playlists -> "playlists"
        is Page.Playlist -> "playlist/${kind.name}"
        is Page.GenreMixes -> "genre-mixes"
        is Page.MoodMixes -> "mood-mixes"
        is Page.Mix -> "mix/${mix.key}"
        is Page.ArtistInfo -> "artist-info/$name"
        is Page.About -> "about"
        is Page.Cloud -> "cloud/$path"
        is Page.Server -> "server/${place.key}"
        is Page.MediaLibrary -> "media-library"
        is Page.MediaPlaylist -> "media-playlist/${ref.id}"
        is Page.Icons -> "icons"
        is Page.Equalizer -> "equalizer"
        is Page.SettingsGroup -> "settings/${group.name}"
        is Page.Accounts -> "accounts"
        is Page.Storage -> "storage"
        is Page.StoragePart -> "storage/${part.name}"
        is Page.Advanced -> "advanced"
        is Page.Watch -> "watch"
        is Page.LatestEpisodes -> "podcasts-latest"
        is Page.PodcastMenu -> "podcast-menu/${show.feed}"
        is Page.EpisodeMenu -> "episode-menu/$episode"
        is Page.Radio -> "radio"
        is Page.RadioGenres -> "radio-genres"
        is Page.RadioList -> "radio/${list.title}"
        is Page.RadioSearch -> "radio-search"
        is Page.Archive -> "archive/${shelf.name}"
        is Page.ArchiveSearch -> "archive-search/${shelf.name}"
        is Page.ArchiveItem -> "archive-item/${item.id}"
        is Page.BookServer -> "book-server/${place.key}"
        is Page.NowPlaying -> "now"
    }

// MARK: Menu parts

/**
 * A touch on the LCD. Nothing dims under the finger: the highlight moving to the row is the answer.
 * Compose animates nothing on its own, so the iPhone's rule, that a row changes at once as it does
 * under the wheel, holds without more. A hold of half a second is `onLongClick`, as the iPhone's
 * long press on a row, and the release after it does not also press.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LCDButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    /** What accessibility calls the hold, "Options" on a row. */
    onLongClickLabel: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val base = LocalViewConfiguration.current
    val config = remember(base) { HeldHalfSecond(base) }
    CompositionLocalProvider(LocalViewConfiguration provides config) {
        Box(
            modifier.combinedClickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onLongClickLabel = onLongClickLabel,
                onLongClick = onLongClick,
                onClick = onClick,
            ),
            content = content,
        )
    }
}

private class HeldHalfSecond(base: ViewConfiguration) : ViewConfiguration by base {
    override val longPressTimeoutMillis: Long get() = 500
}

/** Where a row's cover comes from. */
sealed interface CoverRef {
    data class Server(val id: String?) : CoverRef
    data class Track(val id: TrackID) : CoverRef

    /** An item on the Internet Archive, and one on the listener's Audiobookshelf. */
    data class Archive(val id: String) : CoverRef
    data class Shelf(val id: String) : CoverRef
}

/** One line of a list on the LCD. `hint` of "›" draws the chevron for a row that opens something. */
data class LCDRow(
    val title: String,
    val hint: String = "",
    /** A download in flight, 0 to 1, drawn along the bottom of the row. */
    val progress: Double? = null,
    val thumb: Thumb = Thumb.None,
    /**
     * The thumbnail is a book's cover, shown whole rather than cut to the square: book covers are
     * tall, and cut to a square they lose their title.
     */
    val wholeThumb: Boolean = false,
) {
    /** A small cover at the start of the row. `Image(null)` keeps the space while it loads. */
    sealed interface Thumb {
        data object None : Thumb
        data class Image(val image: ImageBitmap?) : Thumb
        /**
         * A cover looked for only when the row is drawn. A page makes all its rows, and asking for
         * every row's cover then asked a music server for a thousand covers to show eight.
         */
        data class Cover(val ref: CoverRef) : Thumb
    }
}

@Composable
fun LCDRowView(
    row: LCDRow,
    selected: Boolean,
    accent: LCDAccent,
    metrics: LCDMetrics,
    modifier: Modifier = Modifier,
) {
    val m = metrics
    val ink = if (selected) Color.White else Theme.lcdInk
    val density = m.density
    with(density) {
        Row(
            modifier
                .fillMaxWidth()
                .height(m.row.toDp())
                .drawBehind {
                    if (selected) {
                        drawRect(Theme.selection(accent))
                        drawRect(
                            Brush.verticalGradient(
                                0f to Color.White.copy(alpha = 0.34f),
                                0.5f to Color.White.copy(alpha = 0.08f),
                                1f to Color.Black.copy(alpha = 0.14f),
                            ),
                        )
                    }
                }
                .drawWithProgress(row.progress, if (selected) Color.White else Theme.progress(accent), 3 * m.unit)
                .padding(start = (10 * m.unit).toDp(), end = (9 * m.unit).toDp()),
            horizontalArrangement = Arrangement.spacedBy((8 * m.unit).toDp()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val thumb = row.thumb
            if (thumb is LCDRow.Thumb.Image) {
                RowThumb(thumb.image, row.wholeThumb, m)
            }
            SlidingText(
                text = shownTitle(row.title),
                font = m.lcd(m.row * 0.58f).copy(color = ink),
                active = selected,
                unit = m.unit,
                modifier = Modifier.weight(1f),
            )
            if (row.hint == "›") {
                Canvas(Modifier.size((6 * m.unit).toDp(), (11 * m.unit).toDp())) {
                    drawPath(
                        Chevron().path(Rect(Offset.Zero, size)),
                        ink,
                        style = Stroke(width = 2.4f * m.unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            } else {
                // A hint takes what it needs, up to a third of the row, and the title gives way. Given
                // what a long title left over, an artist's name came down to a letter.
                BasicText(
                    row.hint,
                    style = m.lcd(m.row * 0.46f, strong = false).copy(color = ink),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = (m.size.width * 0.34f).toDp()).alpha(if (selected) 0.92f else 0.62f),
                )
            }
        }
    }
}

/** A download's progress along the bottom of a row or a banner. */
private fun Modifier.drawWithProgress(progress: Double?, color: Color, height: Float): Modifier =
    if (progress == null) this else drawBehind {
        val share = min(1.0, max(0.02, progress)).toFloat()
        drawRect(color, topLeft = Offset(0f, size.height - height), size = Size(size.width * share, height))
    }

@Composable
private fun RowThumb(picture: ImageBitmap?, whole: Boolean, m: LCDMetrics) {
    val side = m.row - m.points(6f)
    val edge = Theme.lcdInk.copy(alpha = 0.35f)
    val shown by animateFloatAsState(if (picture != null) 1f else 0f, tween(180, easing = EaseOut), label = "thumb")
    with(m.density) {
        Box(Modifier.size(side.toDp()).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            if (whole && picture != null) {
                // In the middle of the square, edged where the cover ends.
                Image(
                    picture,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier
                        .aspectRatio(picture.width.toFloat() / max(1, picture.height))
                        .alpha(shown)
                        .strokeBorder(edge, m.points(0.75f)),
                )
            } else {
                Box(Modifier.fillMaxSize().background(Theme.lcdTitle).clipToBounds()) {
                    if (picture != null) {
                        Image(
                            picture,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.Medium,
                            modifier = Modifier.fillMaxSize().alpha(shown),
                        )
                    }
                }
                Box(Modifier.fillMaxSize().strokeBorder(edge, m.points(0.75f)))
            }
        }
    }
}

/** SwiftUI's `strokeBorder` on a rectangle: a line of `width` pixels drawn inside the edge. */
internal fun Modifier.strokeBorder(color: Color, width: Float): Modifier = drawBehind {
    drawRect(color, topLeft = Offset(width / 2, width / 2), size = Size(size.width - width, size.height - width), style = Stroke(width))
}

/**
 * One line of text that takes the width it is given. Where it is too long for that it ends in an
 * ellipsis. When it is the line the listener is on, it fades out at the edge instead, waits a
 * second, and then slides past so the rest can be read.
 *
 * Everything it draws is there from the first frame. What changes later is only how much of each is
 * seen and how far it has slid, so nothing is added to a page that is already moving. `font` carries
 * the color. `alignment` places the line when it fits.
 */
@Composable
fun SlidingText(
    text: String,
    font: TextStyle,
    /** True for the highlighted row, the title bar, and the lines on Now Playing. */
    active: Boolean,
    unit: Float,
    modifier: Modifier = Modifier,
    alignment: Alignment.Horizontal = Alignment.Start,
) {
    val reduceMotion = LocalReduceMotion.current
    val measurer = rememberTextMeasurer()
    val whole = remember(text, font) { measurer.measure(AnnotatedString(text), font, softWrap = false, maxLines = 1) }
    var box by remember { mutableIntStateOf(0) }
    val line = Marquee(text = whole.size.width.toDouble(), box = box.toDouble(), gap = 38.0 * unit, speed = 30.0 * unit, hold = rest)
    val slides = active && !reduceMotion
    val wanted = slides && line.overflows
    // When the line started sliding, in frame nanoseconds, and the frame drawn now.
    var since by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(text, wanted) {
        since = null
        if (!wanted) return@LaunchedEffect
        delay(1000)
        since = withFrameNanos { it }
        while (true) withFrameNanos { now = it }
    }
    val density = LocalDensity.current
    with(density) {
        Box(
            modifier
                .fillMaxWidth()
                .height(whole.size.height.toDp())
                .onSizeChanged { box = it.width }
                // The line reads the same to accessibility whether it is at rest or sliding.
                .clearAndSetSemantics { contentDescription = text }
                .drawBehind {
                    val start = since
                    if (!wanted) {
                        val fitted = measurer.measure(
                            AnnotatedString(text),
                            font,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                            maxLines = 1,
                            constraints = Constraints(maxWidth = max(0, size.width.roundToInt())),
                        )
                        val x = alignment.align(fitted.size.width, size.width.roundToInt(), layoutDirection).toFloat()
                        drawText(fitted, topLeft = Offset(x, 0f))
                        return@drawBehind
                    }
                    // The first lap starts moving at once: the wait was spent standing still.
                    val moved = if (start != null) line.offset((now - start) / 1e9 + rest).toFloat() else 0f
                    val canvas = drawContext.canvas
                    canvas.saveLayer(Rect(Offset.Zero, size), Paint())
                    clipRect {
                        drawText(whole, topLeft = Offset(-moved, 0f))
                        drawText(whole, topLeft = Offset(-moved + whole.size.width + line.gap.toFloat(), 0f))
                    }
                    edges(moved, unit)
                    canvas.restore()
                },
        )
    }
}

/** Seconds the line rests each time it comes round, so its start can be read again. */
private const val rest = 1.4

/**
 * Letters leave and arrive through a fade about two letters wide, so none is seen cut down to a
 * stroke. The leading one is off while the line is at rest.
 */
private fun DrawScope.edges(moved: Float, unit: Float) {
    val lead = min(1f, max(0f, moved / (8 * unit)))
    val leadWidth = 14 * unit
    val tailWidth = 28 * unit
    drawRect(
        Brush.horizontalGradient(0f to Color.Black.copy(alpha = 1f - lead), 1f to Color.Black, startX = 0f, endX = leadWidth),
        size = Size(leadWidth, size.height),
        blendMode = BlendMode.DstIn,
    )
    drawRect(
        Brush.horizontalGradient(
            0f to Color.Black,
            0.35f to Color.Black.copy(alpha = 0.75f),
            1f to Color.Transparent,
            startX = size.width - tailWidth,
            endX = size.width,
        ),
        topLeft = Offset(size.width - tailWidth, 0f),
        size = Size(tailWidth, size.height),
        blendMode = BlendMode.DstIn,
    )
}

/** Where the list is: a track with a thumb whose length is the share of the list on screen. */
@Composable
fun ScrollGauge(top: Int, visible: Int, count: Int, accent: LCDAccent, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    Canvas(modifier.clearAndSetSemantics {}) {
        val height = size.height
        val thumb = max(14 * density, height * visible / max(count, 1))
        val span = max(1, count - visible).toFloat()
        val corner = CornerRadius(2 * density)
        drawRoundRect(Theme.lcdTitle, cornerRadius = corner)
        val line = 1 * density
        drawRoundRect(
            Theme.lcdRule,
            topLeft = Offset(line / 2, line / 2),
            size = Size(size.width - line, size.height - line),
            cornerRadius = CornerRadius(2 * density - line / 2),
            style = Stroke(line),
        )
        val inset = 1.5f * density
        val y = (height - thumb) * top / span
        val bar = Rect(Offset(inset, y + inset), Size(size.width - inset * 2, thumb - inset * 2))
        val round = CornerRadius(1.5f * density)
        drawRoundRect(Theme.selection(accent), topLeft = bar.topLeft, size = bar.size, cornerRadius = round)
        drawRoundRect(
            Brush.horizontalGradient(0f to Color.White.copy(alpha = 0.4f), 1f to Color.Transparent, startX = bar.left, endX = bar.right),
            topLeft = bar.topLeft,
            size = bar.size,
            cornerRadius = round,
        )
    }
}

/**
 * Progress as a filled track. In seek mode the fill drains and a diamond marks the play head. The
 * change into and out of seek mode eases over 0.18 s here, where on the iPhone the page asks for it.
 */
@Composable
fun PlayheadBar(fraction: Double, seeking: Boolean, accent: LCDAccent, modifier: Modifier = Modifier) {
    val reduceMotion = LocalReduceMotion.current
    val seek by animateFloatAsState(
        if (seeking) 1f else 0f,
        if (reduceMotion) snap() else tween(180, easing = EaseOut),
        label = "seek",
    )
    val density = LocalDensity.current.density
    Canvas(modifier) {
        val h = size.height
        val trackH = h * 0.78f
        val inner = size.width - 2 * density
        val x = 1 * density + inner * fraction.toFloat()
        val top = (h - trackH) / 2
        val corner = CornerRadius(2 * density)
        drawRoundRect(
            Brush.verticalGradient(
                listOf(Theme.lcdRule.copy(alpha = 0.9f), Theme.lcdTitle, Color.White.copy(alpha = 0.9f)),
                startY = top,
                endY = top + trackH,
            ),
            topLeft = Offset(0f, top),
            size = Size(size.width, trackH),
            cornerRadius = corner,
        )
        val line = 1 * density
        drawRoundRect(
            Theme.lcdSecondary.copy(alpha = 0.75f),
            topLeft = Offset(line / 2, top + line / 2),
            size = Size(size.width - line, trackH - line),
            cornerRadius = CornerRadius(2 * density - line / 2),
            style = Stroke(line),
        )
        val fillH = trackH - 3 * density
        val fill = Rect(Offset(1.5f * density, (h - fillH) / 2), Size(max(0f, inner * fraction.toFloat()), fillH))
        val fillAlpha = 1f - 0.72f * seek
        val round = CornerRadius(1 * density)
        drawRoundRect(Theme.progress(accent), topLeft = fill.topLeft, size = fill.size, cornerRadius = round, alpha = fillAlpha)
        drawRoundRect(
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.55f),
                0.48f to Color.White.copy(alpha = 0.05f),
                1f to Theme.selection(accent).copy(alpha = 0.55f),
                startY = fill.top,
                endY = fill.bottom,
            ),
            topLeft = fill.topLeft,
            size = fill.size,
            cornerRadius = round,
            alpha = fillAlpha,
        )
        if (seek > 0f) {
            val side = h * 1.05f
            val scaled = 0.4f + 0.6f * seek
            val diamond = Rect(Offset(x - h * 0.525f, (h - side) / 2), Size(side, side))
            scale(scaled, pivot = diamond.center) {
                val path = Diamond().path(diamond)
                drawPath(path, Theme.selection(accent), alpha = seek)
                drawPath(path, Color.White.copy(alpha = 0.9f), alpha = seek, style = Stroke(1 * density))
            }
        }
    }
}

// MARK: Covers

/**
 * A cover. `image` is one read from the file or found online and wins over the built-in sleeves.
 * Without one a demo album has its drawn sleeve, and anything else the grooves.
 */
@Composable
fun SleeveArt(
    album: String,
    missing: Boolean,
    image: ImageBitmap?,
    modifier: Modifier = Modifier,
    /** A book's cover is shown whole, in the middle of the square and edged where it ends. */
    whole: Boolean = false,
) {
    val density = LocalDensity.current.density
    val edge = Theme.lcdInk.copy(alpha = 0.35f)
    if (whole && image != null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier.aspectRatio(image.width.toFloat() / max(1, image.height)).strokeBorder(edge, density),
            )
        }
        return
    }
    // The picture fills the square the sleeve is given and is cut to it. Filled on its own, a cover
    // that is not square grows past that square and over the screen around it.
    val sleeve = if (image == null && !missing) sleeveAsset(album)?.let { rememberSleeve(it) } else null
    Box(modifier.clipToBounds()) {
        when {
            image != null -> Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
            sleeve != null -> Image(sleeve, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
            !missing && sleeveAsset(album) != null -> Box(Modifier.fillMaxSize().background(Theme.lcdTitle))
            else -> GrooveCover(Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().strokeBorder(edge, density))
    }
}

/** The built-in sleeve for a demo album, as a file in the app's assets. */
fun sleeveAsset(album: String): String? = when (album) {
    "Soft Relay" -> "art/Soft-Relay.png"
    "Crosslight" -> "art/Crosslight.svg"
    "Tidal Forms" -> "art/Tidal-Forms.svg"
    else -> null
}

fun knownSleeve(album: String): Boolean = sleeveAsset(album) != null

/** The fallback sleeve for a file with no cover: concentric grooves. */
@Composable
fun GrooveCover(modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    Canvas(modifier.semantics { contentDescription = "Missing cover" }) {
        val side = min(size.width, size.height)
        drawRect(Theme.lcdTitle)
        for (ring in 1 until 6) {
            drawCircle(Theme.lcdRule, radius = side / 2 - ring * side * 0.075f, style = Stroke(max(1 * density, side * 0.02f)))
        }
        drawCircle(Theme.lcdInk.copy(alpha = 0.8f), radius = side * 0.05f)
    }
}

@Composable
private fun rememberSleeve(name: String): ImageBitmap? {
    val context = LocalContext.current
    return produceState(Sleeves.cached(name), name) { value = Sleeves.load(context.applicationContext, name) }.value
}

/** The three demo sleeves, read once. Two are drawings, kept as SVG on the iPhone. */
internal object Sleeves {
    private val kept = HashMap<String, ImageBitmap>()
    private const val side = 512

    @Synchronized
    fun cached(name: String): ImageBitmap? = kept[name]

    suspend fun load(context: Context, name: String): ImageBitmap? {
        cached(name)?.let { return it }
        val picture = withContext(Dispatchers.Default) {
            runCatching {
                if (name.endsWith(".svg")) {
                    context.assets.open(name).use { SleeveDrawing.render(it, side) }
                } else {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.assets, name)).asImageBitmap()
                }
            }.getOrNull()
        } ?: return null
        synchronized(this) { kept[name] = picture }
        return picture
    }
}

/**
 * Draws the demo sleeves' SVG: a gradient-filled rectangle and stroked polylines or rotated
 * ellipses, which is all those two files hold. Not a general SVG reader.
 */
private object SleeveDrawing {
    private class Gradient(val x2: Float, val y2: Float, val stops: MutableList<Pair<Float, Int>> = mutableListOf())

    fun render(input: java.io.InputStream, side: Int): ImageBitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val parser = Xml.newPullParser()
        parser.setInput(input, null)
        val gradients = HashMap<String, Gradient>()
        var current: Gradient? = null
        var inClip = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.END_TAG) {
                if (parser.name == "clipPath") inClip = false
                continue
            }
            if (parser.eventType != XmlPullParser.START_TAG) continue
            fun attr(name: String) = parser.getAttributeValue(null, name)
            fun number(name: String, fallback: Float = 0f) = attr(name)?.toFloatOrNull() ?: fallback
            when (parser.name) {
                "svg" -> {
                    val box = attr("viewBox")?.split(' ', ',')?.mapNotNull { it.toFloatOrNull() }
                    val width = box?.getOrNull(2) ?: number("width", side.toFloat())
                    canvas.scale(side / width, side / width)
                }
                "linearGradient" -> {
                    val gradient = Gradient(number("x2", 1f), number("y2", 0f))
                    current = gradient
                    attr("id")?.let { gradients[it] = gradient }
                }
                "stop" -> current?.stops?.add(number("offset") to color(attr("stop-color")))
                "clipPath" -> inClip = true
                "rect" -> if (!inClip) {
                    val rect = android.graphics.RectF(number("x"), number("y"), number("x") + number("width"), number("y") + number("height"))
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    val fill = attr("fill") ?: "#000"
                    val gradient = Regex("url\\(#(\\w+)\\)").find(fill)?.groupValues?.get(1)?.let { gradients[it] }
                    if (gradient != null) {
                        paint.shader = android.graphics.LinearGradient(
                            rect.left, rect.top,
                            rect.left + gradient.x2 * rect.width(), rect.top + gradient.y2 * rect.height(),
                            gradient.stops.map { it.second }.toIntArray(),
                            gradient.stops.map { it.first }.toFloatArray(),
                            android.graphics.Shader.TileMode.CLAMP,
                        )
                    } else {
                        paint.color = color(fill)
                    }
                    canvas.drawRect(rect, paint)
                }
                "path" -> {
                    val numbers = Regex("-?\\d*\\.?\\d+(?:e-?\\d+)?").findAll(attr("d") ?: "").map { it.value.toFloat() }.toList()
                    val path = android.graphics.Path()
                    for (index in 0 until numbers.size / 2) {
                        val x = numbers[index * 2]
                        val y = numbers[index * 2 + 1]
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    canvas.drawPath(path, stroke(attr("stroke"), number("stroke-width", 1f)))
                }
                "ellipse" -> {
                    val cx = number("cx")
                    val cy = number("cy")
                    val rx = number("rx")
                    val ry = number("ry")
                    canvas.save()
                    Regex("rotate\\(([-\\d.e]+)[ ,]+([-\\d.e]+)[ ,]+([-\\d.e]+)\\)").find(attr("transform") ?: "")?.let {
                        val (angle, px, py) = it.destructured
                        canvas.rotate(angle.toFloat(), px.toFloat(), py.toFloat())
                    }
                    canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, stroke(attr("stroke"), number("stroke-width", 1f)))
                    canvas.restore()
                }
            }
        }
        return bitmap.asImageBitmap()
    }

    private fun stroke(color: String?, width: Float) = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = width
        this.color = color(color)
    }

    private fun color(text: String?): Int {
        val hex = text?.removePrefix("#") ?: return android.graphics.Color.BLACK
        val full = if (hex.length == 3) hex.map { "$it$it" }.joinToString("") else hex
        return (0xFF000000 or full.toLong(16)).toInt()
    }
}

// MARK: Glyphs

/** Five stars in a row. Filled ones take the accent, the rest are outlines. */
@Composable
fun StarRow(stars: Int, accent: LCDAccent, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    Canvas(modifier) {
        val side = min(size.height, size.width / 5)
        val spacing = (size.width - side * 5) / 4
        val top = (size.height - side) / 2
        for (index in 1..5) {
            val rect = Rect(Offset((index - 1) * (side + spacing), top), Size(side, side))
            val path = Star().path(rect)
            val filled = index <= stars
            if (filled) drawPath(path, Theme.selection(accent))
            drawPath(
                path,
                if (filled) Theme.selection(accent) else Theme.lcdSecondary.copy(alpha = 0.7f),
                style = Stroke(max(1 * density, side * 0.07f)),
            )
        }
    }
}

class Star {
    fun path(rect: Rect): Path {
        val path = Path()
        val center = Offset(rect.center.x, rect.center.y + rect.height * 0.04f)
        val outer = min(rect.width, rect.height) / 2
        val inner = outer * 0.42f
        for (point in 0 until 10) {
            val angle = -PI / 2 + point * PI / 5
            val radius = if (point % 2 == 0) outer else inner
            val x = center.x + cos(angle).toFloat() * radius
            val y = center.y + sin(angle).toFloat() * radius
            if (point == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }
}

/** A play triangle or two pause bars, drawn in the same box. */
class PlayStateGlyph(val playing: Boolean) {
    fun path(rect: Rect): Path {
        val path = Path()
        if (playing) {
            path.moveTo(rect.left + rect.width * 0.12f, rect.top)
            path.lineTo(rect.right, rect.center.y)
            path.lineTo(rect.left + rect.width * 0.12f, rect.bottom)
            path.close()
        } else {
            val bar = rect.width * 0.30f
            path.addRect(Rect(Offset(rect.left + rect.width * 0.12f, rect.top), Size(bar, rect.height)))
            path.addRect(Rect(Offset(rect.right - bar - rect.width * 0.06f, rect.top), Size(bar, rect.height)))
        }
        return path
    }
}

/** A crescent: a disc with a smaller one taken out of its upper right. */
class Moon {
    fun path(rect: Rect): Path {
        val disc = Path().apply { addOval(rect) }
        val bite = Path().apply { addOval(Rect(Offset(rect.left + rect.width * 0.34f, rect.top - rect.height * 0.14f), Size(rect.width * 0.8f, rect.height * 0.8f))) }
        return Path.combine(PathOperation.Difference, disc, bite)
    }
}

class Chevron {
    fun path(rect: Rect): Path = Path().apply {
        moveTo(rect.left, rect.top)
        lineTo(rect.right, rect.center.y)
        lineTo(rect.left, rect.bottom)
    }
}

class Diamond {
    fun path(rect: Rect): Path = Path().apply {
        moveTo(rect.center.x, rect.top)
        lineTo(rect.right, rect.center.y)
        lineTo(rect.center.x, rect.bottom)
        lineTo(rect.left, rect.center.y)
        close()
    }
}

/** The phone's own charge, read from the system. */
@Composable
fun BatteryGlyph(level: Double, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    Canvas(modifier) {
        val nub = size.width * 0.08f
        val gap = 1 * density
        val body = Size(size.width - nub - gap, size.height)
        val fill = max(0.06, min(1.0, level)).toFloat()
        drawRoundRect(Color.White.copy(alpha = 0.85f), size = body, cornerRadius = CornerRadius(1.5f * density))
        val inset = 1.5f * density
        val bar = Size(max(4 * density, body.width * fill) - inset * 2, body.height - inset * 2)
        val colors = if (level < 0.2) {
            listOf(Color(0.93f, 0.45f, 0.36f), Color(0.72f, 0.20f, 0.16f))
        } else {
            listOf(Color(0.62f, 0.86f, 0.42f), Color(0.30f, 0.62f, 0.22f))
        }
        drawRoundRect(
            Brush.verticalGradient(colors, startY = inset, endY = inset + bar.height),
            topLeft = Offset(inset, inset),
            size = bar,
            cornerRadius = CornerRadius(1 * density),
        )
        val line = 1 * density
        drawRoundRect(
            Theme.lcdSecondary,
            topLeft = Offset(line / 2, line / 2),
            size = Size(body.width - line, body.height - line),
            cornerRadius = CornerRadius(1.5f * density - line / 2),
            style = Stroke(line),
        )
        val nubHeight = size.height * 0.42f
        drawRoundRect(
            Theme.lcdSecondary,
            topLeft = Offset(body.width + gap, (size.height - nubHeight) / 2),
            size = Size(nub, nubHeight),
            cornerRadius = CornerRadius(0.5f * density),
        )
    }
}


// MARK: The LCD's pages

/** A notice is shown for this long. A selection being copied in stays up until it is done. */
private const val noticeSeconds = 5L

/**
 * The LCD: the title bar, the page below it, and the notices over its foot. Every list is drawn
 * from `AppModel.rows(page)`, and a change of `Page.screen` slides one page out and the next in.
 * `size` is the glass, in pixels.
 */
@Composable
fun LCDScreens(model: AppModel, size: Size) {
    val density = LocalDensity.current
    val m = remember(size, density) { LCDMetrics(size, density) }
    val page = model.navigation.page
    // Where each list's window stood, so coming back to a list shows the rows it showed. Written
    // as the page is drawn, as the iPhone writes it when the page changes; it is not observed.
    val windows = remember { HashMap<String, Int>() }
    var banner by remember { mutableStateOf("") }
    LaunchedEffect(model.notices) {
        if (model.notices == model.noticesShown) return@LaunchedEffect
        model.noticesShown = model.notices
        banner = model.notice
        if (banner.isEmpty()) return@LaunchedEffect
        delay(noticeSeconds * 1000)
        banner = ""
    }
    with(density) {
        Box(Modifier.size(size.width.toDp(), size.height.toDp())) {
            Column(Modifier.fillMaxSize()) {
                TitleBar(model, m, page)
                PageSlide(
                    page = page,
                    screen = { it.screen },
                    forward = { model.forward },
                    width = size.width,
                    modifier = Modifier.size(m.body.width.toDp(), m.body.height.toDp()).clipToBounds(),
                ) { shown ->
                    Screen(model, shown, m, windows)
                }
            }
            Banner(model, m, banner, Modifier.align(Alignment.BottomStart))
            RunningLetter(model, m, Modifier.align(Alignment.Center))
        }
    }
}

/** The letter a running list is at, over its rows. */
@Composable
private fun RunningLetter(model: AppModel, m: LCDMetrics, modifier: Modifier) {
    val reduceMotion = LocalReduceMotion.current
    val motion = tween<Float>(if (reduceMotion) 0 else 180, easing = EaseOut)
    // What leaves keeps its letter while it goes. Not observed: a change of letter draws this again anyway.
    val said = remember { arrayOf("") }
    model.letter?.let { said[0] = it }
    AnimatedVisibility(visible = model.letter != null, modifier = modifier, enter = fadeIn(motion), exit = fadeOut(motion)) {
        with(m.density) {
            Box(
                Modifier
                    .padding(top = m.title.toDp())
                    .size((74 * m.unit).toDp())
                    .background(Theme.lcdInk.copy(alpha = 0.86f), RoundedCornerShape((6 * m.unit).toDp()))
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                BasicText(said[0], style = m.lcd(44 * m.unit).copy(color = Theme.lcdSurface))
            }
        }
    }
}

// MARK: Title bar

@Composable
private fun TitleBar(model: AppModel, m: LCDMetrics, page: Page) {
    val accent = model.navigation.settings.lcd
    val ink = Theme.lcdInk
    with(m.density) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(m.title.toDp())
                .clipToBounds()
                .drawBehind {
                    drawRect(Theme.lcdRule)
                    drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.95f), 0.55f to Theme.lcdTitle, 1f to Theme.lcdTitle.copy(alpha = 0.82f)))
                }
                .drawWithContent {
                    drawContent()
                    drawRect(Theme.lcdRule, topLeft = Offset(0f, size.height - m.points(1f)), size = Size(size.width, m.points(1f)))
                },
            contentAlignment = Alignment.Center,
        ) {
            // The title moves with its page, as far and as fast, and is seen between the play mark and
            // the battery only. Two titles are a screen apart, so they never meet.
            val edge = 8 * m.unit
            PageSlide(
                page = page,
                screen = { it.screen },
                forward = { model.forward },
                width = m.size.width,
                modifier = Modifier
                    .size(max(0f, m.size.width - 148 * m.unit).toDp(), m.title.toDp())
                    .clipToBounds()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.horizontalGradient(
                                0f to Color.Transparent,
                                edge / size.width to Color.Black,
                                1f - edge / size.width to Color.Black,
                                1f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            ) { shown ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    SlidingText(
                        text = shownTitle(
                            when {
                                model.rating -> "Rating"
                                model.showsLyrics -> "Lyrics"
                                else -> model.title(shown)
                            },
                        ),
                        font = m.lcd(15 * m.unit).copy(color = ink),
                        active = true,
                        unit = m.unit,
                        alignment = Alignment.CenterHorizontally,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = (8 * m.unit).toDp()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((5 * m.unit).toDp()),
            ) {
                val playing = model.isPlaying
                Canvas(Modifier.size((13 * m.unit).toDp()).semantics { contentDescription = if (playing) "Playing" else "Paused" }) {
                    drawPath(PlayStateGlyph(playing).path(Rect(Offset.Zero, size)), Theme.selection(accent))
                }
                if (model.sleepSetting != SleepSetting.off) {
                    Canvas(Modifier.size((9.5f * m.unit).toDp()).semantics { contentDescription = "Sleep timer on" }) {
                        drawPath(Moon().path(Rect(Offset.Zero, size)), Theme.lcdSecondary)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (model.navigation.settings.clicks) {
                    Canvas(Modifier.size((5 * m.unit).toDp()).semantics { contentDescription = "Click sound on" }) {
                        drawCircle(Theme.lcdSecondary)
                    }
                }
                // Where the sound comes from: the phone, the listener's own music server, or a radio station.
                BasicText(
                    model.source,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = pixelsToSp(8.5f * m.unit, m.density),
                        color = Theme.lcdSecondary,
                    ),
                )
                val level = model.battery
                BatteryGlyph(
                    level,
                    Modifier
                        .size((24 * m.unit).toDp(), (11 * m.unit).toDp())
                        .semantics { contentDescription = "Battery ${(level * 100).roundToInt()} percent" },
                )
            }
        }
    }
}

// MARK: Screens

@Composable
private fun Screen(model: AppModel, page: Page, m: LCDMetrics, windows: HashMap<String, Int>) {
    val accent = model.navigation.settings.lcd
    with(m.density) {
        Box(Modifier.size(m.body.width.toDp(), m.body.height.toDp()).background(Theme.lcdSurface)) {
            when (page) {
                is Page.NowPlaying -> NowPlaying(model, m, page.seekMode)
                is Page.Shelf -> ShelfScreen(model, m, page.index)
                is Page.Extra -> ExtraScreen(model.extras, page.app, model.sleep, model.sleepSetting, m, accent)
                is Page.PodcastSearch -> {
                    val podcasts = model.podcasts
                    SearchScreen(
                        metrics = m,
                        accent = accent,
                        placeholder = "Search podcasts",
                        query = podcasts.query,
                        keyIndex = podcasts.keyIndex,
                        index = page.index,
                        results = podcasts.results.map { LCDRow(title = it.title, hint = it.author, thumb = LCDRow.Thumb.Image(podcasts.cover(it.feed))) },
                        note = when {
                            podcasts.searching -> "Searching…"
                            podcasts.searchNote.isEmpty() -> "Turn the wheel to pick letters.\nPress the center to type one."
                            else -> podcasts.searchNote
                        },
                        onQueryTap = { model.wantsKeyboard = true },
                        onPick = { model.pickSearchResult(it) },
                    )
                }
                is Page.ServerSearch -> SearchScreen(
                    metrics = m,
                    accent = accent,
                    placeholder = "Search the server",
                    query = model.server.query,
                    keyIndex = model.server.keyIndex,
                    index = page.index,
                    results = model.serverSearchRows,
                    note = when {
                        model.server.searching -> "Searching…"
                        model.server.searchNote.isEmpty() -> "Artist, album or song.\nTurn the wheel to pick letters."
                        else -> model.server.searchNote
                    },
                    onQueryTap = { model.wantsKeyboard = true },
                    onPick = { model.pickSearchResult(it) },
                )
                is Page.RadioSearch -> SearchScreen(
                    metrics = m,
                    accent = accent,
                    placeholder = "Search stations",
                    query = model.radio.query,
                    keyIndex = model.radio.keyIndex,
                    index = page.index,
                    results = model.radioSearchRows,
                    note = when {
                        model.radio.searching -> "Searching…"
                        model.radio.searchNote.isEmpty() -> "Name or kind of station.\nTurn the wheel to pick letters."
                        else -> model.radio.searchNote
                    },
                    onQueryTap = { model.wantsKeyboard = true },
                    onPick = { model.pickSearchResult(it) },
                )
                is Page.ArchiveSearch -> SearchScreen(
                    metrics = m,
                    accent = accent,
                    placeholder = if (page.shelf == ArchiveShelf.books) "Search LibriVox" else "Search free music",
                    query = model.archive.query,
                    keyIndex = model.archive.keyIndex,
                    index = page.index,
                    results = model.archiveSearchRows,
                    note = when {
                        model.archive.searching -> "Searching…"
                        model.archive.searchNote.isEmpty() ->
                            (if (page.shelf == ArchiveShelf.books) "Title or author." else "Band, album or place.") + "\nTurn the wheel to pick letters."
                        else -> model.archive.searchNote
                    },
                    drawn = { model.drawn(it) },
                    onQueryTap = { model.wantsKeyboard = true },
                    onPick = { model.pickSearchResult(it) },
                )
                is Page.Search -> SearchScreen(
                    metrics = m,
                    accent = accent,
                    placeholder = "Search your library",
                    query = model.songQuery,
                    keyIndex = model.songKey,
                    index = page.index,
                    results = model.searchRows,
                    note = if (isBlankSpaces(model.songQuery)) "Song, artist, album, book or episode.\nTurn the wheel to pick letters." else "Nothing matches.",
                    onQueryTap = { model.wantsKeyboard = true },
                    onPick = { model.pickSearchResult(it) },
                )
                is Page.ArtistInfo -> ArtistInfoScreen(model, page.name, m)
                Page.About -> AboutScreen(m)
                else -> Menu(model, page, m, windows)
            }
        }
    }
}

@Composable
private fun Menu(model: AppModel, page: Page, m: LCDMetrics, windows: HashMap<String, Int>) {
    val rows = model.rows(page)
    val accent = model.navigation.settings.lcd
    val top = LCDMetrics.window(previous = windows[page.screen] ?: 0, selection = page.index, visible = m.rows, count = rows.size)
    if (rows.isNotEmpty()) windows[page.screen] = top
    val live = page.screen == model.navigation.page.screen
    if (rows.isEmpty()) {
        EmptyCollection(model, m, if (page is Page.Playlists) "No playlists yet." else "Your collection is empty.")
        return
    }
    with(m.density) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                for (index in top until min(rows.size, top + m.rows)) {
                    // A hold opens the song's menu; its release does not also press the row.
                    LCDButton(
                        onClick = { if (live) model.tapRow(index) },
                        onLongClick = { if (live) model.holdRow(index) },
                        onLongClickLabel = "Options",
                        modifier = Modifier.height(m.row.toDp()),
                    ) {
                        LCDRowView(model.drawn(rows[index]), selected = index == page.index, accent = accent, metrics = m)
                    }
                }
            }
            if (rows.size > m.rows) {
                ScrollGauge(
                    top,
                    m.rows,
                    rows.size,
                    accent,
                    Modifier
                        .width((9 * m.unit).toDp())
                        .fillMaxHeight()
                        .padding(vertical = (3 * m.unit).toDp())
                        .padding(end = (2 * m.unit).toDp()),
                )
            }
        }
    }
}

/** An underlined line that does something when touched, in the accent: "Add audio files". */
@Composable
private fun LCDLink(title: String, style: TextStyle, accent: LCDAccent, action: () -> Unit) {
    LCDButton(onClick = action, modifier = Modifier.heightIn(min = Measured.minHit.dp)) {
        BasicText(
            title,
            style = style.copy(color = Theme.selection(accent), textDecoration = TextDecoration.Underline),
            modifier = Modifier.align(Alignment.CenterStart),
        )
    }
}

@Composable
private fun EmptyCollection(model: AppModel, m: LCDMetrics, line: String) {
    val accent = model.navigation.settings.lcd
    with(m.density) {
        Column(
            Modifier.fillMaxSize().padding((12 * m.unit).toDp()),
            verticalArrangement = Arrangement.spacedBy((4 * m.unit).toDp()),
        ) {
            BasicText(line, style = m.lcd(15 * m.unit, strong = false).copy(color = Theme.lcdInk))
            LCDLink("Add audio files", m.lcd(15 * m.unit), accent) { model.send(NavCommand.OpenImport) }
            if (!model.navigation.settings.mediaLibrary) {
                LCDLink("Connect phone music", m.lcd(14 * m.unit, strong = false), accent) { model.send(NavCommand.OpenMediaLibrary) }
            }
        }
    }
}

// MARK: Now Playing

@Composable
private fun NowPlaying(model: AppModel, m: LCDMetrics, seek: Boolean) {
    val track = model.shownTrack
    if (track == null) {
        EmptyCollection(model, m, "Your collection is empty.")
        return
    }
    if (model.showsLyrics) {
        LyricsScreen(model, track, m)
        return
    }
    val settings = model.navigation.settings
    val accent = settings.lcd
    // The master cover is 105 on a 242-tall screen. A taller glass gives it the same share.
    val side = max(Measured.coverSide.toFloat() * m.unit, m.size.height * (Measured.coverSide / Measured.lcdH).toFloat() * 1.06f)
    val secondary = m.lcd(11.5f * m.unit).copy(color = Theme.lcdSecondary)
    with(m.density) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = (13 * m.unit).toDp(), end = (13 * m.unit).toDp(), top = (9 * m.unit).toDp(), bottom = (10 * m.unit).toDp()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((5 * m.unit).toDp())) {
                BasicText("${position(model, track)} of ${model.playingList.size}", style = secondary)
                // What Settings says about the list, as the hardware showed it beside the count.
                if (settings.shuffle != ShuffleMode.off) {
                    val label = if (settings.shuffle == ShuffleMode.albums) "Shuffle albums" else "Shuffle songs"
                    Canvas(Modifier.size((12 * m.unit).toDp(), (9.5f * m.unit).toDp()).semantics { contentDescription = label }) {
                        drawShuffle(Theme.lcdSecondary, 1.6f * m.unit)
                    }
                }
                if (settings.repeatMode != RepeatMode.off) {
                    val one = settings.repeatMode == RepeatMode.one
                    Canvas(Modifier.size((12 * m.unit).toDp(), (9.5f * m.unit).toDp()).semantics { contentDescription = if (one) "Repeat one" else "Repeat all" }) {
                        drawRepeat(Theme.lcdSecondary, 1.6f * m.unit, one)
                    }
                }
                Spacer(Modifier.weight(1f))
                val stars = model.stars(track)
                if (stars > 0 && !model.rating) {
                    StarRow(stars, accent, Modifier.size((62 * m.unit).toDp(), (11 * m.unit).toDp()))
                    Spacer(Modifier.weight(1f))
                }
                BasicText(formatBadge(model, track), style = secondary)
            }
            Spacer(Modifier.weight(1f).heightIn(min = (4 * m.unit).toDp()))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((12 * m.unit).toDp())) {
                val cover = model.cover(track)
                // A book's cover keeps its shape. A tall one takes less width, and the words come up
                // beside it rather than leaving a gap.
                val widthShare = if (track.isAudiobook) min(1f, cover?.let { it.width.toFloat() / max(1, it.height) } ?: 1f) else 1f
                val described = if (cover != null || knownSleeve(track.album)) track.album else "Missing cover"
                SleeveArt(
                    album = track.album,
                    missing = !knownSleeve(track.album),
                    image = cover,
                    whole = track.isAudiobook,
                    modifier = Modifier
                        .size((side * widthShare).toDp(), side.toDp())
                        .dropShadow(Theme.lcdInk.copy(alpha = 0.28f), 2.5f * m.unit, 1.5f * m.unit)
                        .semantics { contentDescription = described },
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy((5 * m.unit).toDp())) {
                    SlidingText(shownTitle(track.title), m.lcd(18 * m.unit).copy(color = Theme.lcdInk), active = true, unit = m.unit)
                    val byline = if (track.id.isRadio && model.radioTitle.isNotEmpty()) model.radioTitle else shownArtist(track.artist)
                    SlidingText(byline, m.lcd(14.5f * m.unit, strong = false).copy(color = Theme.lcdInk), active = true, unit = m.unit)
                    SlidingText(
                        shownTitle(model.activeChapterTitle(track) ?: track.album),
                        m.lcd(13 * m.unit, strong = false).copy(color = Theme.lcdSecondary),
                        active = true,
                        unit = m.unit,
                    )
                }
            }
            Spacer(Modifier.weight(1f).heightIn(min = (4 * m.unit).toDp()))
            if (model.rating) {
                val stars = model.stars(track)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height((13 * m.unit + 5 * m.unit + 17 * m.unit).toDp())
                        .clearAndSetSemantics {
                            contentDescription = "Rating"
                            stateDescription = "$stars of 5 stars"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    StarRow(stars, accent, Modifier.size((150 * m.unit).toDp(), (26 * m.unit).toDp()))
                }
            } else {
                val radio = track.id.isRadio
                val elapsed = model.elapsed
                val length = model.duration
                // A live stream has no length to be part way through.
                PlayheadBar(
                    fraction = if (length > 0) min(1.0, max(0.0, elapsed / length)) else 0.0,
                    seeking = seek,
                    accent = accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((13 * m.unit).toDp())
                        .alpha(if (radio) 0f else 1f)
                        .then(
                            if (radio) Modifier.clearAndSetSemantics {} else Modifier.semantics {
                                contentDescription = "Playback position"
                                stateDescription = clock(elapsed)
                            },
                        ),
                )
                val clockStyle = m.lcd(13.5f * m.unit).monospacedDigit().copy(color = Theme.lcdInk)
                Row(
                    Modifier.fillMaxWidth().height((17 * m.unit + 5 * m.unit).toDp()).padding(top = (5 * m.unit).toDp()),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    BasicText(clock(elapsed), style = clockStyle)
                    Spacer(Modifier.weight(1f))
                    val left = when {
                        radio -> if (model.isPlaying) "On air" else "Paused"
                        length > 0 -> "−" + clock(max(0.0, length - elapsed))
                        else -> "–:––"
                    }
                    BasicText(left, style = clockStyle)
                }
            }
        }
    }
}

/**
 * Now Playing's lyrics, the step after the stars when Settings › Advanced › Lyrics is on. Timed lines follow the
 * song, the line being sung highlighted as a menu row is. Plain lines are scrolled by the wheel,
 * and so are timed ones, which go back to following the song when the wheel stops.
 */
@Composable
private fun LyricsScreen(model: AppModel, track: Track, m: LCDMetrics) {
    // Asked for when the screen shows a song, and again when the song changes under it.
    LaunchedEffect(track.id) { model.wantLyrics(track) }
    val secondary = m.lcd(11.5f * m.unit).copy(color = Theme.lcdSecondary)
    with(m.density) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = (13 * m.unit).toDp(), end = (13 * m.unit).toDp(), top = (8 * m.unit).toDp(), bottom = (5 * m.unit).toDp()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((6 * m.unit).toDp()),
            ) {
                SlidingText(
                    "${shownTitle(track.title)} · ${shownArtist(track.artist)}",
                    secondary,
                    active = true,
                    unit = m.unit,
                    modifier = Modifier.weight(1f),
                )
                BasicText(clock(if (model.playback.track?.id == track.id) model.elapsed else 0.0), style = secondary.monospacedDigit())
            }
            when (val state = model.lyricsState(track)) {
                is LyricsServer.State.Found -> LyricsLines(model, track, state.lyrics, m)
                LyricsServer.State.NotFound -> LyricsNote("No lyrics found", m)
                LyricsServer.State.Failed ->
                    LyricsNote("Could not get lyrics from ${model.navigation.settings.lyricsServer?.let { hostOf(it) } ?: "the server"}.", m)
                LyricsServer.State.Loading, null -> LyricsNote("Looking for lyrics…", m)
            }
        }
    }
}

@Composable
private fun LyricsNote(line: String, m: LCDMetrics) {
    with(m.density) {
        BasicText(
            line,
            style = m.lcd(15 * m.unit, strong = false).copy(color = Theme.lcdInk),
            modifier = Modifier.padding(start = (13 * m.unit).toDp(), end = (13 * m.unit).toDp(), top = (6 * m.unit).toDp()),
        )
    }
}

@Composable
private fun LyricsLines(model: AppModel, track: Track, lyrics: Lyrics, m: LCDMetrics) {
    val accent = model.navigation.settings.lcd
    val reduceMotion = LocalReduceMotion.current
    val sung = if (lyrics.isTimed) currentLyricLine(lyrics, model.playingMillis(track)) else null
    // The line the list is kept at: the one the wheel moved to, else the one being sung.
    val focus = model.lyricsLine(track) ?: sung ?: 0
    val scroll = rememberScrollState()
    // Where each line was placed, read when the list moves. Not state: placing them draws nothing.
    val tops = remember(lyrics) { IntArray(lyrics.lines.size) }
    val heights = remember(lyrics) { IntArray(lyrics.lines.size) }
    var viewport by remember { mutableIntStateOf(0) }
    val first = remember(lyrics, track.id) { mutableStateOf(true) }
    LaunchedEffect(focus, viewport, lyrics, track.id) {
        if (viewport == 0 || focus !in tops.indices) return@LaunchedEffect
        withFrameNanos {}
        // Timed lines keep the one being sung a third of the way down, with what comes next below
        // it, as the iPhone's anchor does. Plain lines scroll from the top.
        val share = if (lyrics.isTimed) 0.33f else 0f
        val target = (tops[focus] + heights[focus] * share - viewport * share).roundToInt().coerceIn(0, scroll.maxValue)
        if (first.value || reduceMotion) scroll.scrollTo(target) else scroll.animateScrollTo(target, tween(300, easing = EaseInOut))
        first.value = false
    }
    with(m.density) {
        Row(Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = "Lyrics" }) {
            // The wheel moves the words, not a finger: a drag would fight the song it follows.
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onSizeChanged { viewport = it.height }
                    .verticalScroll(scroll, enabled = false)
                    .padding(bottom = (8 * m.unit).toDp()),
                verticalArrangement = Arrangement.spacedBy((2 * m.unit).toDp()),
            ) {
                lyrics.lines.forEachIndexed { index, line ->
                    val current = index == sung
                    val color = when {
                        current -> Color.White
                        lyrics.isTimed && sung != null && index < sung -> Theme.lcdSecondary
                        else -> Theme.lcdInk
                    }
                    val words = line.text.ifEmpty { " " }
                    // A line too long for the screen goes on to a second row. Each line takes the
                    // rows it needs in the bold face of the line being sung, so it keeps them when
                    // it is sung and nothing below moves.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned {
                                tops[index] = it.positionInParent().y.roundToInt()
                                heights[index] = it.size.height
                            }
                            .drawBehind {
                                if (current) {
                                    drawRect(Theme.selection(accent))
                                    drawRect(
                                        Brush.verticalGradient(
                                            0f to Color.White.copy(alpha = 0.34f),
                                            0.5f to Color.White.copy(alpha = 0.08f),
                                            1f to Color.Black.copy(alpha = 0.14f),
                                        ),
                                    )
                                }
                            }
                            .padding(horizontal = (13 * m.unit).toDp(), vertical = (2 * m.unit).toDp()),
                    ) {
                        BasicText(words, style = m.lcd(14.5f * m.unit, strong = true).copy(color = Color.Transparent))
                        BasicText(words, style = m.lcd(14.5f * m.unit, strong = current).copy(color = color))
                    }
                }
            }
            if (lyrics.lines.size > m.rows) {
                ScrollGauge(
                    max(0, focus - if (lyrics.isTimed) m.rows / 3 else 0),
                    m.rows,
                    lyrics.lines.size,
                    accent,
                    Modifier
                        .width((9 * m.unit).toDp())
                        .fillMaxHeight()
                        .padding(vertical = (3 * m.unit).toDp())
                        .padding(end = (2 * m.unit).toDp()),
                )
            }
        }
    }
}

private fun formatBadge(model: AppModel, track: Track): String {
    if (track.id.isRadio) return "LIVE"
    return track.format.label + (model.speedBadge(track)?.let { " · $it" } ?: "")
}

private fun position(model: AppModel, track: Track): Int {
    val list = model.playingList
    if (model.playback.track?.id == track.id) model.playback.place(list)?.let { return it + 1 }
    return list.indexOfFirst { it.id == track.id }.let { if (it < 0) 0 else it } + 1
}

/** SwiftUI's `.shadow(color:radius:x:y:)` under a rectangle: `radius` is the blur's deviation, in pixels. */
internal fun Modifier.dropShadow(color: Color, radius: Float, y: Float): Modifier = drawBehind {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb()
        maskFilter = blur(radius)
    }
    drawContext.canvas.nativeCanvas.drawRect(0f, y, size.width, size.height + y, paint)
}

/** The shuffle mark: two paths that cross, each ending in an arrow. SF Symbols' "shuffle" on the iPhone. */
private fun DrawScope.drawShuffle(color: Color, line: Float) {
    val w = size.width
    val h = size.height
    val head = h * 0.28f
    val stroke = Stroke(width = line, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val top = h * 0.22f
    val bottom = h * 0.78f
    val a = Path().apply {
        moveTo(0f, bottom)
        cubicTo(w * 0.45f, bottom, w * 0.45f, top, w - line, top)
    }
    val b = Path().apply {
        moveTo(0f, top)
        cubicTo(w * 0.45f, top, w * 0.45f, bottom, w - line, bottom)
    }
    drawPath(a, color, style = stroke)
    drawPath(b, color, style = stroke)
    for (y in listOf(top, bottom)) {
        drawPath(Path().apply { moveTo(w - line - head, y - head); lineTo(w - line, y); lineTo(w - line - head, y + head) }, color, style = stroke)
    }
}

/** The repeat mark: a loop with an arrow, and a 1 inside it for repeat one. SF Symbols' "repeat" and "repeat.1". */
private fun DrawScope.drawRepeat(color: Color, line: Float, one: Boolean) {
    val w = size.width
    val h = size.height
    val stroke = Stroke(width = line, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val inset = line / 2
    val top = h * 0.2f
    val bottom = h * 0.8f
    val radius = (bottom - top) / 2
    val head = h * 0.24f
    // The upper run goes right and turns down; the lower run goes left and turns up.
    drawPath(Path().apply {
        moveTo(inset, bottom - radius * 0.2f)
        lineTo(inset, top + radius)
        quadraticTo(inset, top, inset + radius, top)
        lineTo(w - inset - head, top)
    }, color, style = stroke)
    drawPath(Path().apply { moveTo(w - inset - head * 2, top - head); lineTo(w - inset - head, top); lineTo(w - inset - head * 2, top + head) }, color, style = stroke)
    drawPath(Path().apply {
        moveTo(w - inset, top + radius * 0.2f)
        lineTo(w - inset, bottom - radius)
        quadraticTo(w - inset, bottom, w - inset - radius, bottom)
        lineTo(inset + head, bottom)
    }, color, style = stroke)
    drawPath(Path().apply { moveTo(inset + head * 2, bottom - head); lineTo(inset + head, bottom); lineTo(inset + head * 2, bottom + head) }, color, style = stroke)
    if (one) {
        val x = w / 2
        drawPath(Path().apply { moveTo(x - h * 0.12f, h * 0.42f); lineTo(x, h * 0.34f); lineTo(x, h * 0.66f) }, color, style = Stroke(width = line * 0.8f, cap = StrokeCap.Round))
    }
}

// MARK: Notices

/** Notices come and go. A selection being copied in stays up, with how far it has got. */
@Composable
private fun Banner(model: AppModel, m: LCDMetrics, banner: String, modifier: Modifier) {
    val reduceMotion = LocalReduceMotion.current
    val progress = model.importing
    val text = progress?.let { if (it.done > 0) "Adding ${it.done} of ${it.total}" else "Adding…" } ?: banner
    // What leaves keeps what it said while it goes. Not observed: a change of text draws this again anyway.
    val said = remember { arrayOf(text) }
    if (text.isNotEmpty()) said[0] = text
    val shown = said[0]
    val motion = tween<IntOffset>(220, easing = EaseOut)
    AnimatedVisibility(
        visible = text.isNotEmpty(),
        modifier = modifier,
        enter = if (reduceMotion) fadeIn(tween(220, easing = EaseOut)) else slideInVertically(motion) { it },
        exit = if (reduceMotion) fadeOut(tween(220, easing = EaseOut)) else slideOutVertically(motion) { it },
    ) {
        with(m.density) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Theme.lcdInk.copy(alpha = 0.92f))
                    .drawWithContent {
                        drawContent()
                        if (progress != null) {
                            val bar = 2.5f * m.unit
                            drawRect(
                                Theme.lcdSurface,
                                topLeft = Offset(0f, size.height - bar),
                                size = Size(size.width * min(1.0, max(0.02, progress.fraction)).toFloat(), bar),
                            )
                        }
                    }
                    .padding(horizontal = (10 * m.unit).toDp(), vertical = (7 * m.unit).toDp()),
            ) {
                BasicText(
                    shown,
                    style = m.lcd(12 * m.unit, strong = false).monospacedDigit().copy(color = Theme.lcdSurface),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// MARK: Album shelf

/** Covers on a shelf: the chosen one faces out, its neighbors turn away. */
@Composable
private fun ShelfScreen(model: AppModel, metrics: LCDMetrics, index: Int) {
    val m = metrics
    val reduceMotion = LocalReduceMotion.current
    val albums = groupAlbums(model.tracks)
    val accent = model.navigation.settings.lcd
    with(m.density) {
        if (albums.isEmpty()) {
            Column(Modifier.fillMaxSize().padding((12 * m.unit).toDp()), verticalArrangement = Arrangement.spacedBy((6 * m.unit).toDp())) {
                BasicText("Add a folder to start your album shelf.", style = m.lcd(15 * m.unit, strong = false).copy(color = Theme.lcdInk))
                LCDLink("Add audio files", m.lcd(15 * m.unit), accent) { model.send(NavCommand.OpenImport) }
            }
            return
        }
        val chosen = min(max(index, 0), albums.size - 1)
        val side = min(m.body.height * 0.56f, m.body.width * 0.40f)
        Column(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { model.send(NavCommand.Select) } }
                .clearAndSetSemantics {
                    contentDescription = albums[chosen].title
                    role = Role.Button
                },
        ) {
            Box(
                Modifier.padding(top = (8 * m.unit).toDp()).size(m.body.width.toDp(), (side * 1.24f).toDp()),
                contentAlignment = Alignment.TopCenter,
            ) {
                // Covers within three places of the chosen one. The rest are off the shelf's edge, and
                // building them meant reading every cover in the library.
                for ((slot, album) in albums.withIndex()) {
                    val offset = shelfOffset(slot, chosen, albums.size)
                    if (abs(offset) > 3) continue
                    key(album.key) {
                        ShelfCover(model, album, if (reduceMotion) (if (slot == chosen) 0 else 99) else offset, side, reduceMotion)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth().padding(start = (12 * m.unit).toDp(), end = (12 * m.unit).toDp(), bottom = (9 * m.unit).toDp()),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy((2 * m.unit).toDp())) {
                    SlidingText(shownTitle(albums[chosen].title), m.lcd(16 * m.unit).copy(color = Theme.lcdInk), active = true, unit = m.unit)
                    BasicText(
                        shownArtist(albums[chosen].artist),
                        style = m.lcd(12.5f * m.unit, strong = false).copy(color = Theme.lcdSecondary),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicText(
                    String.format(Locale.ROOT, "%02d / %02d", chosen + 1, albums.size),
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = pixelsToSp(11.5f * m.unit, m.density),
                        color = Theme.lcdSecondary,
                    ),
                )
            }
        }
    }
}

/**
 * Where a cover stands from the chosen one. Going round is hidden only where the shelf is longer
 * than what shows. On a short shelf a cover would fly across the front to get to the other end.
 */
internal fun shelfOffset(slot: Int, chosen: Int, count: Int): Int {
    if (count <= 7) return slot - chosen
    var delta = (slot - chosen) % count
    if (delta > count / 2) delta -= count
    if (delta < -(count - 1) / 2) delta += count
    return delta
}

/** `.timingCurve(0.2, 0.7, 0.2, 1)`, the shelf's turn. */
private val shelfEasing = CubicBezierEasing(0.2f, 0.7f, 0.2f, 1f)

@Composable
private fun ShelfCover(model: AppModel, album: Album, offset: Int, side: Float, reduceMotion: Boolean) {
    val picture = model.cover(album.tracks.firstOrNull())
    // Each cover moves from where it was to where it goes, as SwiftUI moves it: its place, its turn,
    // its size and its fade all follow the one number, which slides.
    val place by animateFloatAsState(
        offset.toFloat(),
        if (reduceMotion) snap() else tween(300, easing = shelfEasing),
        label = "shelf",
    )
    val away = abs(place)
    val direction = if (place < 0) -1f else 1f
    val x = if (away <= 1) place * side * 0.66f else direction * (side * 0.66f + (away - 1) * side * 0.30f)
    val turn = if (away <= 1) -place * 62f else -direction * 62f
    val scale = 1f - 0.2f * min(1f, away)
    val seen = min(1f, max(0f, 3f - away))
    val missing = !knownSleeve(album.title)
    with(LocalDensity.current) {
        Column(
            Modifier
                .zIndex(10f - away)
                // SwiftUI turns the cover about its middle, then scales it from the top and moves it.
                .graphicsLayer {
                    translationX = x
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    scaleX = scale
                    scaleY = scale
                    alpha = seen
                }
                .graphicsLayer {
                    rotationY = turn
                    cameraDistance = max(side, side * 1.22f) / 0.62f / 72f
                }
                .width(side.toDp()),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            SleeveArt(
                album = album.title,
                missing = missing,
                image = picture,
                modifier = Modifier.size(side.toDp()).dropShadow(Theme.lcdInk.copy(alpha = if (offset == 0) 0.30f else 0.16f), 3 * density, 2 * density),
            )
            // The reflection: the cover upside down, fading to nothing by its middle.
            Box(
                Modifier
                    .size(side.toDp(), (side * 0.22f).toDp())
                    .clipToBounds()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.34f), 1f to Color.Transparent, startY = 0f, endY = side / 2),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    .clearAndSetSemantics {},
            ) {
                SleeveArt(
                    album = album.title,
                    missing = missing,
                    image = picture,
                    modifier = Modifier
                        .requiredSize(side.toDp())
                        .align(Alignment.TopCenter)
                        .offset { IntOffset(0, (side * 0.5f - side * 0.11f).roundToInt()) }
                        .graphicsLayer { scaleY = -1f },
                )
            }
        }
    }
}
