package app.onepod.player

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RuntimeShader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.onepod.core.BrickGame
import app.onepod.core.ExtraApp
import app.onepod.core.GameScores
import app.onepod.core.LCDAccent
import app.onepod.core.NavCommand
import app.onepod.core.SleepSetting
import app.onepod.core.SleepTimer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// Ported from iOS/1Pod/Extras.swift.

/** What an Extras app wants felt after it handles a wheel command. */
enum class ExtraFeedback { none, tick, press, bump, shutter }

/**
 * State for the programs under Extras. They take the wheel while their page is open. Nothing here
 * leaves the device: frames come from the camera and photos go to `root/Photos`, beside the
 * library. Photos shows the pictures Camera took, as on the iPhone, not the phone's own gallery.
 */
class Extras(
    root: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    sound: QuizSound,
    makeCamera: () -> CameraFeed,
) {
    val camera by lazy(LazyThreadSafetyMode.NONE, makeCamera)
    var photos by mutableStateOf<List<File>>(emptyList())
        private set
    var photoIndex by mutableIntStateOf(0)
        private set
    var deleteArmed by mutableStateOf(false)
        private set
    private val scoresFile = File(root, "scores.json")
    private var scores = try {
        Json.decodeFromString(GameScores.serializer(), scoresFile.readText())
    } catch (_: Exception) {
        GameScores()
    }
    var snake by mutableStateOf(SnakeGame(best = scores.snake))
        private set
    private val wall = BrickGame(best = scores.brick)

    /** Brick as it is now. The game changes in place, which the views do not see, so they get a copy. */
    var brick by mutableStateOf(wall.copy())
        private set

    /** Where Brick's paddle is drawn, on its way to where the wheel put it. */
    var paddle by mutableDoubleStateOf(BrickGame.width / 2)
        private set
    val quiz = QuizRunner(scores.quiz, scope, sound)
    var stopwatch = Stopwatch()
        private set
    var shutterCount by mutableIntStateOf(0)
        private set

    private val directory = File(root, "Photos")
    private var gameTimer: Job? = null
    private var turnDebt = 0
    var onGameEvent: ((ExtraFeedback) -> Unit)? = null

    init {
        directory.mkdirs()
        reloadPhotos()
        quiz.onEvent = { onGameEvent?.invoke(it) }
        quiz.onBest = { best -> keep { it.copy(quiz = best) } }
    }

    private fun keep(change: (GameScores) -> GameScores) {
        val now = change(scores)
        if (now == scores) return
        scores = now
        writeAtomically(scoresFile, Json.encodeToString(GameScores.serializer(), now).toByteArray(Charsets.UTF_8))
    }

    fun open(app: ExtraApp) {
        when (app) {
            ExtraApp.camera -> camera.start()
            ExtraApp.photos -> {
                reloadPhotos()
                photoIndex = max(0, photos.size - 1)
                deleteArmed = false
            }
            ExtraApp.snake -> if (snake.phase == SnakeGame.Phase.over) snake = SnakeGame(best = snake.best)
            ExtraApp.brick -> if (wall.phase == BrickGame.Phase.over) {
                wall.press()
                brick = wall.copy()
            }
            ExtraApp.clock, ExtraApp.quiz -> {}
        }
    }

    fun close(app: ExtraApp) {
        when (app) {
            ExtraApp.camera -> camera.stop()
            ExtraApp.snake -> {
                pause()
                stopGame()
            }
            ExtraApp.brick -> pause()
            ExtraApp.quiz -> quiz.close()
            ExtraApp.photos, ExtraApp.clock -> {}
        }
    }

    /** The player is not on screen any more. A game that is running waits. */
    fun pause() {
        if (snake.phase == SnakeGame.Phase.running) {
            snake.phase = SnakeGame.Phase.paused
            stopGame()
        }
        wall.pause()
        brick = wall.copy()
        keep { it.copy(brick = brick.best) }
        quiz.pause()
    }

    /** Returns null for commands the app leaves to the player, such as MENU and play or pause. */
    fun handle(app: ExtraApp, command: NavCommand): ExtraFeedback? {
        when (app) {
            ExtraApp.camera -> when (command) {
                NavCommand.Select -> {
                    val file = camera.capture(directory) ?: return ExtraFeedback.bump
                    photos = photos + file
                    shutterCount += 1
                    return ExtraFeedback.shutter
                }
                is NavCommand.Wheel -> return if (camera.zoom(command.steps)) ExtraFeedback.tick else ExtraFeedback.none
                NavCommand.Previous, NavCommand.Next -> {
                    camera.flip()
                    return ExtraFeedback.press
                }
                else -> return null
            }

            ExtraApp.photos -> when (command) {
                is NavCommand.Wheel -> return browsePhotos(command.steps)
                NavCommand.Previous -> return browsePhotos(-1)
                NavCommand.Next -> return browsePhotos(1)
                NavCommand.Select -> {
                    if (photoIndex !in photos.indices) return ExtraFeedback.none
                    if (deleteArmed) {
                        photos[photoIndex].delete()
                        reloadPhotos()
                        photoIndex = min(photoIndex, max(0, photos.size - 1))
                        deleteArmed = false
                    } else {
                        deleteArmed = true
                    }
                    return ExtraFeedback.press
                }
                else -> return null
            }

            ExtraApp.clock -> when (command) {
                NavCommand.Select -> {
                    stopwatch.toggle()
                    return ExtraFeedback.press
                }
                NavCommand.Next, NavCommand.Previous -> {
                    stopwatch.reset()
                    return ExtraFeedback.press
                }
                else -> return null
            }

            ExtraApp.snake -> when (command) {
                NavCommand.Select -> {
                    when (snake.phase) {
                        SnakeGame.Phase.ready, SnakeGame.Phase.paused -> {
                            snake.phase = SnakeGame.Phase.running
                            startGame()
                        }
                        SnakeGame.Phase.running -> {
                            snake.phase = SnakeGame.Phase.paused
                            stopGame()
                        }
                        SnakeGame.Phase.over -> snake = SnakeGame(best = snake.best)
                    }
                    return ExtraFeedback.press
                }
                NavCommand.Previous -> {
                    snake.turn(-1)
                    return ExtraFeedback.tick
                }
                NavCommand.Next -> {
                    snake.turn(1)
                    return ExtraFeedback.tick
                }
                is NavCommand.Wheel -> {
                    // Two detents make a quarter turn, so a resting thumb does not steer.
                    turnDebt += command.steps
                    if (abs(turnDebt) < 2) return ExtraFeedback.none
                    snake.turn(if (turnDebt > 0) 1 else -1)
                    turnDebt = 0
                    return ExtraFeedback.tick
                }
                else -> return null
            }

            ExtraApp.brick -> when (command) {
                NavCommand.Select -> {
                    wall.press()
                    brick = wall.copy()
                    return ExtraFeedback.press
                }
                is NavCommand.Wheel -> return movePaddle(command.steps)
                NavCommand.Previous -> return movePaddle(-1)
                NavCommand.Next -> return movePaddle(1)
                else -> return null
            }

            ExtraApp.quiz -> when (command) {
                // The quiz plays songs of its own, so play and pause are for them.
                NavCommand.Select, NavCommand.PlayPause -> {
                    quiz.press()
                    return ExtraFeedback.none
                }
                is NavCommand.Wheel -> return quiz.turn(command.steps)
                NavCommand.Previous -> return quiz.turn(-1)
                NavCommand.Next -> return quiz.turn(1)
                else -> return null
            }
        }
    }

    private fun movePaddle(steps: Int): ExtraFeedback {
        if (!wall.move(steps)) return ExtraFeedback.none
        brick = wall.copy()
        return ExtraFeedback.tick
    }

    /** Swift's `browsePhotos(by:)`. */
    private fun browsePhotos(by: Int): ExtraFeedback {
        deleteArmed = false
        if (photos.isEmpty()) return ExtraFeedback.none
        val next = min(max(photoIndex + by, 0), photos.size - 1)
        if (next == photoIndex) return ExtraFeedback.bump
        photoIndex = next
        return ExtraFeedback.tick
    }

    private fun reloadPhotos() {
        val found = directory.listFiles()?.toList() ?: emptyList()
        photos = found.filter { it.extension == "jpg" }.sortedBy { it.name }
    }

    private fun startGame() {
        stopGame()
        gameTimer = scope.launch {
            while (isActive) {
                delay((snake.interval * 1000).toLong())
                advanceGame()
            }
        }
    }

    private fun stopGame() {
        gameTimer?.cancel()
        gameTimer = null
        turnDebt = 0
    }

    private fun advanceGame() {
        val before = snake.interval
        when (snake.step()) {
            SnakeGame.Outcome.ate -> {
                onGameEvent?.invoke(ExtraFeedback.press)
                if (snake.interval != before) startGame()
            }
            SnakeGame.Outcome.died -> {
                stopGame()
                keep { it.copy(snake = snake.best) }
                onGameEvent?.invoke(ExtraFeedback.bump)
            }
            SnakeGame.Outcome.moved -> {}
        }
    }

    /** Moves Brick on by some seconds. Called for each frame its page draws. */
    internal fun advanceBrick(seconds: Double) {
        // Most of the way in a twentieth of a second, so a step of the wheel is not seen as a jump.
        val away = wall.paddleX - paddle
        if (away != 0.0) paddle = if (abs(away) < 0.05) wall.paddleX else paddle + away * (1 - exp(-seconds * 45))
        if (wall.phase != BrickGame.Phase.running) return
        val outcome = wall.step(seconds)
        brick = wall.copy()
        when (outcome) {
            BrickGame.Outcome.moved, BrickGame.Outcome.bounced -> {}
            BrickGame.Outcome.hit -> onGameEvent?.invoke(ExtraFeedback.tick)
            BrickGame.Outcome.cleared -> onGameEvent?.invoke(ExtraFeedback.shutter)
            BrickGame.Outcome.lost -> onGameEvent?.invoke(ExtraFeedback.bump)
            BrickGame.Outcome.over -> {
                onGameEvent?.invoke(ExtraFeedback.bump)
                keep { it.copy(brick = wall.best) }
            }
        }
    }
}

// MARK: Camera

/**
 * A plain VGA feed from the wide camera. Frames arrive as pictures for the LCD, and a shutter press
 * writes the frame on screen as a JPEG. No microphone, so music keeps playing.
 *
 * CameraX stands in for AVCaptureSession: an analysis stream at 640×480, turned upright and, for the
 * front camera, mirrored. The camera permission is asked for only when Camera opens: `start()` sets
 * `asking`, and the camera screen puts the question and reports the answer.
 */
class CameraFeed(context: Context) {
    enum class Status { idle, starting, running, denied, unavailable }

    var status by mutableStateOf(Status.idle)
        private set
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var front by mutableStateOf(false)
        private set
    /** True while the camera waits for the listener to allow it. */
    var asking by mutableStateOf(false)
        private set

    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val queue = Executors.newSingleThreadExecutor { Thread(it, "app.onepod.player.camera") }
    private val owner = FeedLifecycle()
    private var provider: ProcessCameraProvider? = null
    private var device: Camera? = null
    private var wanted = false

    /** Whether the app is in front. Android takes the camera from an app in the background. */
    internal var foreground = true
        set(value) {
            field = value
            owner.running = wanted && value
        }

    fun start() {
        wanted = true
        // The camera is bound anew each time, at 1×.
        zoom = 1f
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            configure()
        } else {
            status = Status.starting
            asking = true
        }
    }

    /** Back in the app, perhaps from Settings, where the camera can be allowed after all. */
    fun cameBack() {
        val allowed = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (wanted && status == Status.denied && allowed) configure()
    }

    /** The listener's answer to the camera permission. */
    fun permissionAnswered(granted: Boolean) {
        asking = false
        if (!wanted) return
        if (granted) configure() else status = Status.denied
    }

    fun stop() {
        wanted = false
        asking = false
        status = Status.idle
        frame = null
        owner.running = false
        provider?.unbindAll()
        device = null
    }

    fun flip() {
        if (status != Status.running) return
        front = !front
        zoom = 1f
        configure()
    }

    /** Swift's `zoom(by:)`. Returns false at either end of the zoom range. */
    fun zoom(by: Int): Boolean {
        val device = device
        if (status != Status.running || device == null) return false
        val ceiling = min(6f, device.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f)
        val next = min(max(zoom + by * 0.25f, 1f), ceiling)
        if (next == zoom) return false
        zoom = next
        device.cameraControl.setZoomRatio(next)
        return true
    }

    /** Swift's `capture(into:)`: the frame on screen, as a JPEG named for the moment it was taken. */
    fun capture(into: File): File? {
        val frame = frame
        if (status != Status.running || frame == null) return null
        val file = File(into, "IMG-${System.currentTimeMillis()}.jpg")
        val partial = File(into, file.name + ".partial")
        return runCatching {
            partial.outputStream().use { frame.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (!partial.renameTo(file)) error("rename")
            file
        }.getOrElse {
            partial.delete()
            null
        }
    }

    private fun configure() {
        status = Status.starting
        val mirrored = front
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull()
            if (!wanted) return@addListener
            if (provider == null) {
                status = Status.unavailable
                return@addListener
            }
            this.provider = provider
            val wide = if (mirrored) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            // The wide camera on that side, or any camera there is.
            val selector = when {
                runCatching { provider.hasCamera(wide) }.getOrDefault(false) -> wide
                provider.availableCameraInfos.isNotEmpty() -> provider.availableCameraInfos.first().cameraSelector
                else -> null
            }
            if (selector == null) {
                status = Status.unavailable
                return@addListener
            }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(android.util.Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                        )
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(queue) { image ->
                val upright = runCatching {
                    val source = image.toBitmap()
                    val turn = android.graphics.Matrix().apply {
                        postRotate(image.imageInfo.rotationDegrees.toFloat())
                        if (mirrored) postScale(-1f, 1f)
                    }
                    Bitmap.createBitmap(source, 0, 0, source.width, source.height, turn, false)
                }.getOrNull()
                image.close()
                if (upright != null) main.post { if (wanted) frame = upright.asImageBitmap() }
            }
            provider.unbindAll()
            owner.running = foreground
            device = runCatching { provider.bindToLifecycle(owner, selector, analysis) }.getOrNull()
            status = if (device != null) Status.running else Status.unavailable
        }, context.mainExecutor)
    }
}

/** The camera runs while Camera is open and the app is in front. */
private class FeedLifecycle : LifecycleOwner {
    private val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
    override val lifecycle: Lifecycle get() = registry

    var running: Boolean = false
        set(value) {
            field = value
            registry.currentState = if (value) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
        }
}

// MARK: Clock

/** `banked` is seconds; `startedAt` is when it was last started, in epoch milliseconds. */
class Stopwatch {
    var banked by mutableDoubleStateOf(0.0)
        private set
    var startedAt by mutableStateOf<Long?>(null)
        private set

    val running: Boolean get() = startedAt != null

    /** Swift's `elapsed(at:)`, `at` in epoch milliseconds. */
    fun elapsed(at: Long): Double = banked + (startedAt?.let { (at - it) / 1000.0 } ?: 0.0)

    fun toggle(now: Long = System.currentTimeMillis()) {
        val started = startedAt
        if (started != null) {
            banked += (now - started) / 1000.0
            startedAt = null
        } else {
            startedAt = now
        }
    }

    fun reset() {
        banked = 0.0
        startedAt = null
    }
}

// MARK: Snake

/** A snake on a two-tone grid. Left and right turn it a quarter from where it is heading. */
class SnakeGame(seed: ULong = System.currentTimeMillis().toULong(), best: Int = 0) {
    enum class Phase { ready, running, paused, over }

    enum class Outcome { moved, ate, died }

    data class Cell(val x: Int, val y: Int)

    var body by mutableStateOf(listOf(Cell(6, rows / 2), Cell(5, rows / 2), Cell(4, rows / 2)))
        private set
    var heading by mutableStateOf(Cell(1, 0))
        private set
    var food by mutableStateOf(Cell(14, rows / 2))
        private set
    var score by mutableIntStateOf(0)
        private set
    var best by mutableIntStateOf(best)
        private set
    var phase by mutableStateOf(Phase.ready)
    private var turned = false
    /** A turn asked for after this move's turn. It is taken on the next move instead of being lost. */
    private var queued = 0
    private var seed: ULong = seed or 1uL

    /** Seconds per move. It tightens every five points and stops at a pace a thumb on a wheel can keep. */
    val interval: Double get() = max(0.11, 0.22 - (score / 5) * 0.01)

    /**
     * One quarter turn per move, so two quick presses cannot fold the snake onto itself. A second
     * turn inside the same move waits for the next one, which is how a U-turn is made.
     */
    fun turn(direction: Int) {
        if (phase != Phase.running || direction == 0) return
        if (turned) {
            queued = direction
            return
        }
        heading = if (direction > 0) Cell(-heading.y, heading.x) else Cell(heading.y, -heading.x)
        turned = true
    }

    fun step(): Outcome {
        val head = body.firstOrNull()
        if (phase != Phase.running || head == null) return Outcome.moved
        turned = false
        val next = Cell(head.x + heading.x, head.y + heading.y)
        val outside = next.x < 0 || next.y < 0 || next.x >= columns || next.y >= rows
        if (outside || body.dropLast(1).contains(next)) {
            phase = Phase.over
            best = max(best, score)
            queued = 0
            return Outcome.died
        }
        var grown = listOf(next) + body
        var outcome = Outcome.moved
        if (next == food) {
            score += 1
            body = grown
            placeFood()
            outcome = Outcome.ate
        } else {
            grown = grown.dropLast(1)
            body = grown
        }
        if (queued != 0) {
            val direction = queued
            queued = 0
            turn(direction)
        }
        return outcome
    }

    private fun placeFood() {
        val taken = body.toSet()
        val open = (0 until rows).flatMap { y -> (0 until columns).map { Cell(it, y) } }.filter { it !in taken }
        if (open.isEmpty()) return
        seed = seed * 6364136223846793005uL + 1442695040888963407uL
        food = open[((seed shr 33) % open.size.toULong()).toInt()]
    }

    companion object {
        const val columns = 21
        const val rows = 13
    }
}

// MARK: Screens

/**
 * An Extras app on the LCD. On the iPhone this reads AppModel for `extras`, the sleep timer and the
 * accent; here it is handed them.
 */
@Composable
fun ExtraScreen(extras: Extras, app: ExtraApp, sleep: SleepTimer, sleepSetting: SleepSetting, metrics: LCDMetrics, accent: LCDAccent) {
    when (app) {
        ExtraApp.camera -> CameraScreen(extras, metrics, accent)
        ExtraApp.photos -> PhotosScreen(extras, metrics)
        ExtraApp.clock -> ClockScreen(extras, sleep, sleepSetting, metrics, accent)
        ExtraApp.snake -> SnakeScreen(extras.snake, metrics, accent)
        ExtraApp.brick -> BrickScreen(extras, metrics, accent)
        ExtraApp.quiz -> QuizScreen(extras.quiz, metrics, accent)
    }
}

/** Swift's `.font(.system(size:weight: .bold, design: .monospaced))`, in pixels. */
private fun LCDMetrics.mono(size: Float, weight: FontWeight = FontWeight.Bold) = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = weight,
    fontSize = pixelsToSp(size, density),
)

@Suppress("UNUSED_PARAMETER")
@Composable
private fun CameraScreen(extras: Extras, metrics: LCDMetrics, accent: LCDAccent) {
    val m = metrics
    val camera = extras.camera
    val reduceMotion = LocalReduceMotion.current
    val flash = remember { Animatable(0f) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { camera.permissionAnswered(it) }
    LaunchedEffect(camera.asking) { if (camera.asking) ask.launch(Manifest.permission.CAMERA) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    camera.foreground = true
                    camera.cameBack()
                }
                Lifecycle.Event.ON_STOP -> camera.foreground = false
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var shutters by remember { mutableIntStateOf(extras.shutterCount) }
    LaunchedEffect(extras.shutterCount) {
        if (extras.shutterCount == shutters) return@LaunchedEffect
        shutters = extras.shutterCount
        if (reduceMotion) return@LaunchedEffect
        flash.snapTo(0.95f)
        flash.animateTo(0f, tween(320, easing = EaseOut))
    }
    val body = m.body
    with(m.density) {
        Box(Modifier.size(body.width.toDp(), body.height.toDp()).background(Color.Black), contentAlignment = Alignment.Center) {
            val frame = camera.frame
            if (frame != null) {
                val panel = remember { if (Shaders.available) sensorShader() else null }
                Image(
                    frame,
                    contentDescription = "Viewfinder",
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.None,
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .graphicsLayer {
                            if (panel != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                renderEffect = sensorEffect(panel, body, (extras.shutterCount % 97).toFloat(), density)
                            }
                        },
                )
                Finder(extras, m)
            } else {
                BasicText(
                    when (camera.status) {
                        CameraFeed.Status.denied -> "Camera access is off.\nAllow it for 1Pod in Settings."
                        CameraFeed.Status.unavailable -> "No camera on this device."
                        else -> "Starting camera…"
                    },
                    style = m.lcd(14 * m.unit, strong = false).copy(color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center),
                    modifier = Modifier.padding((18 * m.unit).toDp()),
                )
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = flash.value }.background(Color.White))
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun sensorShader(): Any = RuntimeShader(Shaders.sensorRaw)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun sensorEffect(picked: Any, size: Size, seed: Float, density: Float): androidx.compose.ui.graphics.RenderEffect {
    val shader = picked as RuntimeShader
    shader.setFloatUniform("size", size.width / density, size.height / density)
    shader.setFloatUniform("cells", 240f)
    shader.setFloatUniform("seed", seed)
    shader.setFloatUniform("density", density)
    return Shaders.layerEffect(shader).asComposeRenderEffect()
}

@Composable
private fun Finder(extras: Extras, m: LCDMetrics) {
    val camera = extras.camera
    val style = m.mono(11 * m.unit).copy(
        color = Color.White,
        shadow = Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, m.points(1f)), m.points(1f)),
    )
    with(m.density) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding((8 * m.unit).toDp()),
                verticalAlignment = Alignment.Bottom,
            ) {
                BasicText(String.format(Locale.ROOT, "%.1f×", camera.zoom), style = style)
                Spacer(Modifier.weight(1f))
                BasicText(if (camera.front) "FRONT" else "VGA", style = style)
                Spacer(Modifier.weight(1f))
                BasicText("${extras.photos.size}", style = style)
            }
            val side = m.body.height * 0.42f
            Canvas(Modifier.align(Alignment.Center).size(side.toDp())) {
                drawPath(FinderMarks().path(Rect(Offset.Zero, size)), Color.White.copy(alpha = 0.85f), style = Stroke(m.points(1.5f)))
            }
        }
    }
}

class FinderMarks {
    fun path(rect: Rect): Path {
        val path = Path()
        val arm = rect.width * 0.22f
        for ((corner, direction) in listOf(
            rect.topLeft to Offset(1f, 1f),
            rect.topRight to Offset(-1f, 1f),
            rect.bottomLeft to Offset(1f, -1f),
            rect.bottomRight to Offset(-1f, -1f),
        )) {
            path.moveTo(corner.x + direction.x * arm, corner.y)
            path.lineTo(corner.x, corner.y)
            path.lineTo(corner.x, corner.y + direction.y * arm)
        }
        return path
    }
}

@Composable
private fun PhotosScreen(extras: Extras, metrics: LCDMetrics) {
    val m = metrics
    val file = extras.photos.getOrNull(extras.photoIndex)
    val longest = max(m.body.width, m.body.height).toInt()
    val image = produceState<ImageBitmap?>(null, file) {
        value = file?.let { withContext(Dispatchers.IO) { decodePhoto(it, longest) } }
    }.value
    with(m.density) {
        Box(Modifier.size(m.body.width.toDp(), m.body.height.toDp()).background(Color.Black), contentAlignment = Alignment.Center) {
            if (file != null && image != null) {
                Image(
                    image,
                    contentDescription = "Photo ${extras.photoIndex + 1} of ${extras.photos.size}",
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
                BasicText(
                    if (extras.deleteArmed) "Press again to delete" else "${extras.photoIndex + 1} / ${extras.photos.size}",
                    style = m.mono(11 * m.unit).copy(
                        color = Color.White,
                        shadow = Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, m.points(1f)), m.points(1f)),
                    ),
                    modifier = Modifier.align(Alignment.BottomStart).padding((8 * m.unit).toDp()),
                )
            } else if (file == null) {
                BasicText(
                    "No photos yet.\nOpen Camera and press the center.",
                    style = m.lcd(14 * m.unit, strong = false).copy(color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center),
                    modifier = Modifier.padding((18 * m.unit).toDp()),
                )
            }
        }
    }
}

/** A photo at about the size the LCD shows it, decoded off the main thread. */
private fun decodePhoto(file: File, longest: Int): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= longest) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

@Composable
private fun ClockScreen(extras: Extras, sleep: SleepTimer, sleepSetting: SleepSetting, metrics: LCDMetrics, accent: LCDAccent) {
    val m = metrics
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val running = extras.stopwatch.running
    LaunchedEffect(running) {
        while (true) {
            now = System.currentTimeMillis()
            delay(if (running) 100 else 500)
        }
    }
    val calendar = Calendar.getInstance().apply { timeInMillis = now }
    val hour = calendar.get(Calendar.HOUR_OF_DAY)
    val minute = calendar.get(Calendar.MINUTE)
    val second = calendar.get(Calendar.SECOND)
    val blink = second % 2 == 0
    val locale = LocalConfiguration.current.locales[0]
    val big = m.lcd(64 * m.unit).monospacedDigit().copy(color = Theme.lcdInk)
    val spoken = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM, locale).format(Date(now))
    val day = DateFormat.format(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), now).toString()
    with(m.density) {
        Column(
            Modifier.size(m.body.width.toDp(), m.body.height.toDp()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((4 * m.unit).toDp()),
        ) {
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.clearAndSetSemantics { contentDescription = spoken },
                verticalAlignment = Alignment.Bottom,
            ) {
                BasicText(String.format(locale, "%02d", hour), style = big, modifier = Modifier.alignByBaseline())
                BasicText(":", style = big.copy(color = Theme.lcdInk.copy(alpha = if (blink) 1f else 0.25f)), modifier = Modifier.alignByBaseline())
                BasicText(String.format(locale, "%02d", minute), style = big, modifier = Modifier.alignByBaseline())
                BasicText(
                    String.format(locale, "%02d", second),
                    style = m.lcd(22 * m.unit).monospacedDigit().copy(color = Theme.lcdSecondary),
                    modifier = Modifier.alignByBaseline().padding(start = (6 * m.unit).toDp()),
                )
            }
            BasicText(day, style = m.lcd(14 * m.unit, strong = false).copy(color = Theme.lcdSecondary))
            Spacer(Modifier.weight(1f))
            Column {
                // The time left, or the setting while there is none to count.
                val left = sleep.left(now)?.let { clock(ceil(it)) } ?: sleepSetting.title
                ClockLine("Sleep timer", left, on = sleepSetting != SleepSetting.off, m, accent)
                ClockLine("Stopwatch", lap(extras.stopwatch.elapsed(now)), on = running, m, accent)
            }
        }
    }
}

@Composable
private fun ClockLine(name: String, value: String, on: Boolean, m: LCDMetrics, accent: LCDAccent) {
    with(m.density) {
        Row(
            Modifier
                .fillMaxWidth()
                .height((m.row * 0.82f).toDp())
                .background(Theme.lcdTitle.copy(alpha = 0.7f))
                .drawBehind { drawRect(Theme.lcdRule, size = Size(size.width, m.points(1f))) }
                .padding(horizontal = (12 * m.unit).toDp())
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(name, style = m.lcd(13 * m.unit).copy(color = Theme.lcdInk))
            Spacer(Modifier.weight(1f))
            BasicText(value, style = m.lcd(17 * m.unit).monospacedDigit().copy(color = if (on) Theme.selection(accent) else Theme.lcdInk))
        }
    }
}

private fun lap(seconds: Double): String {
    val tenths = floor(seconds * 10).toInt()
    return String.format(Locale.ROOT, "%02d:%02d.%d", tenths / 600, (tenths / 10) % 60, tenths % 10)
}

@Composable
private fun SnakeScreen(game: SnakeGame, metrics: LCDMetrics, accent: LCDAccent) {
    val m = metrics
    val header = 20 * m.unit
    val cell = floor(
        min(
            (m.body.width - m.points(8f)) / SnakeGame.columns,
            (m.body.height - header - m.points(6f)) / SnakeGame.rows,
        ),
    )
    val field = Size(cell * SnakeGame.columns, cell * SnakeGame.rows)
    val status = when (game.phase) {
        SnakeGame.Phase.ready -> "Press the center to start."
        SnakeGame.Phase.running -> "Running."
        SnakeGame.Phase.paused -> "Paused."
        SnakeGame.Phase.over -> "Game over."
    }
    with(m.density) {
        Column(
            Modifier
                .size(m.body.width.toDp(), m.body.height.toDp())
                .clearAndSetSemantics { contentDescription = "Snake. Score ${game.score}. $status" },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GameHeader(game.score, max(game.best, game.score), m)
            Box(contentAlignment = Alignment.Center) {
                Canvas(
                    Modifier
                        .size(field.width.toDp(), field.height.toDp())
                        .drawBehind {
                            // A one-point frame just outside the field.
                            val line = m.points(1f)
                            drawRect(Theme.lcdSecondary, topLeft = Offset(-line / 2, -line / 2), size = Size(size.width + line, size.height + line), style = Stroke(line))
                        },
                ) {
                    drawRect(Theme.lcdTitle.copy(alpha = 0.35f))
                    val dot = m.points(1.5f)
                    for (y in 0 until SnakeGame.rows) {
                        for (x in 0 until SnakeGame.columns) {
                            drawRect(
                                Theme.lcdRule.copy(alpha = 0.7f),
                                topLeft = Offset(x * cell + cell / 2 - dot / 2, y * cell + cell / 2 - dot / 2),
                                size = Size(dot, dot),
                            )
                        }
                    }
                    val inset = m.points(1f)
                    game.body.forEachIndexed { index, part ->
                        drawRoundRect(
                            Theme.lcdInk.copy(alpha = if (index == 0) 1f else 0.86f),
                            topLeft = Offset(part.x * cell + inset, part.y * cell + inset),
                            size = Size(cell - inset * 2, cell - inset * 2),
                            cornerRadius = CornerRadius(if (index == 0) cell * 0.3f else m.points(1.5f)),
                        )
                    }
                    val foodInset = m.points(2f)
                    val food = Rect(Offset(game.food.x * cell + foodInset, game.food.y * cell + foodInset), Size(cell - foodInset * 2, cell - foodInset * 2))
                    drawPath(Diamond().path(food), Theme.selection(accent))
                }
                if (game.phase != SnakeGame.Phase.running) {
                    GamePrompt(
                        when (game.phase) {
                            SnakeGame.Phase.over -> "Game over"
                            SnakeGame.Phase.paused -> "Paused"
                            else -> "Snake"
                        },
                        if (game.phase == SnakeGame.Phase.over) "Center to play again" else "Center to start · ◀◀ ▶▶ to turn",
                        m,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}
