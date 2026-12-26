package app.onepod.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.onepod.core.BrickGame
import app.onepod.core.LCDAccent
import app.onepod.core.MusicQuiz
import app.onepod.core.QuizSong
import app.onepod.core.TrackID
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Ported from iOS/1Pod/Games.swift. Its FrameClock is Compose's own frame clock here, which stops
// by itself while the app is not in front.

/** The player Music Quiz plays its songs on, apart from the one the music plays on. */
interface QuizSound {
    /** Plays the song at `url` from `start`, a share of its length. */
    fun play(url: String, start: Double)

    fun pause()

    /** Nothing plays any more, and what it took to play is given back. */
    fun stop()

    /** The song can be heard now. */
    val heard: Boolean

    /** The song cannot be played. */
    val failed: Boolean
}

/** The quiz's songs on an ExoPlayer of their own. It is there only while a game is on. */
@OptIn(UnstableApi::class)
class ExoQuizSound(context: Context) : QuizSound {
    private val app = context.applicationContext
    private var player: ExoPlayer? = null

    /** Where the song is to begin, until its length is known. */
    private var start: Double? = null

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val exo = player ?: return
            val from = start
            if (playbackState != Player.STATE_READY || from == null) return
            start = null
            if (exo.duration != C.TIME_UNSET) exo.seekTo((exo.duration * from).toLong())
            if (SystemAudio.activatePlayback()) exo.playWhenReady = true
        }

        override fun onPlayerError(error: PlaybackException) {
            failed = true
        }
    }

    override var failed = false
        private set

    override val heard: Boolean get() = player?.isPlaying == true

    override fun play(url: String, start: Double) {
        val exo = player ?: ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(app, extractors)).build().also {
            it.addListener(listener)
            player = it
        }
        failed = false
        this.start = start
        exo.playWhenReady = false
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.prepare()
    }

    override fun pause() {
        start = null
        player?.playWhenReady = false
    }

    override fun stop() {
        start = null
        player?.release()
        player = null
    }
}

/**
 * Asks the questions of Music Quiz: it finds the songs, plays a few seconds of each, and keeps the
 * time. The rules are `MusicQuiz`, in the core. Everything here runs on the main thread.
 */
class QuizRunner(best: Int, private val scope: CoroutineScope, private val sound: QuizSound) {
    /** What the screen shows of the quiz. The quiz itself changes in place, which the views do not see. */
    data class View(
        val phase: MusicQuiz.Phase,
        val question: MusicQuiz.Question?,
        val highlight: Int,
        val left: Double,
        val score: Int,
        val best: Int,
        val missed: Int,
    ) {
        constructor(quiz: MusicQuiz) : this(quiz.phase, quiz.question, quiz.highlight, quiz.left, quiz.score, quiz.best, quiz.missed)
    }

    private var game = MusicQuiz(best = best)
    var quiz by mutableStateOf(View(game))
        private set

    /** Set when there are too few songs on the phone to ask about. */
    var tooFew by mutableStateOf(false)
        private set
    var paused by mutableStateOf(false)
        private set

    /** The songs to ask about, and where each is. */
    var songs: () -> List<QuizSong> = { emptyList() }
    var place: (TrackID) -> String? = { null }

    /** The quiz starts to play songs of its own, or is done with it. */
    var onSound: ((Boolean) -> Unit)? = null
    var onEvent: ((ExtraFeedback) -> Unit)? = null
    var onBest: ((Int) -> Unit)? = null

    private var pool: List<QuizSong> = emptyList()
    private var beat: Job? = null
    private var last = 0L

    /** Whether the song asked about has been heard. The time to answer runs from then. */
    private var heard = false

    /** Seconds waited for a song to be heard, or for the next question. */
    private var waited = 0.0

    /** The center. */
    fun press() {
        if (paused) {
            goOn()
            return
        }
        when (game.phase) {
            MusicQuiz.Phase.Ready, MusicQuiz.Phase.Over -> {
                pool = MusicQuiz.askable(songs())
                tooFew = pool.size < MusicQuiz.choices
                if (tooFew) return
                onSound?.invoke(true)
                startBeat()
                next()
            }
            MusicQuiz.Phase.Asking -> {
                val right = game.pick()
                waited = 0.0
                show()
                if (right) onBest?.invoke(game.best)
                onEvent?.invoke(if (right) ExtraFeedback.press else ExtraFeedback.bump)
            }
            is MusicQuiz.Phase.Told -> afterTelling()
        }
    }

    fun turn(steps: Int): ExtraFeedback {
        if (paused || game.phase != MusicQuiz.Phase.Asking) return ExtraFeedback.none
        val moved = game.turn(steps)
        show()
        return if (moved) ExtraFeedback.tick else ExtraFeedback.bump
    }

    /** A touch on a title: the highlight goes there, and that is the answer. */
    fun tap(index: Int) {
        val question = game.question ?: return
        if (paused || game.phase != MusicQuiz.Phase.Asking || index in question.gone) return
        while (game.highlight != index && game.turn(if (index > game.highlight) 1 else -1)) Unit
        press()
    }

    fun pause() {
        if (game.phase == MusicQuiz.Phase.Ready || game.phase == MusicQuiz.Phase.Over || paused) return
        paused = true
        sound.pause()
        stopBeat()
    }

    /** The page is left. The best score stays; the game does not. */
    fun close() {
        val playing = game.phase != MusicQuiz.Phase.Ready
        sound.stop()
        stopBeat()
        paused = false
        tooFew = false
        game = MusicQuiz(best = game.best)
        show()
        if (playing) onSound?.invoke(false)
    }

    private fun show() {
        quiz = View(game)
    }

    private fun goOn() {
        paused = false
        onSound?.invoke(true)
        startBeat()
        if (game.phase == MusicQuiz.Phase.Asking) playQuestion()
    }

    private fun next() {
        if (!game.ask(pool)) {
            // Songs that would not play were left out until too few were left.
            close()
            tooFew = true
            return
        }
        show()
        playQuestion()
    }

    private fun playQuestion() {
        heard = false
        waited = 0.0
        val question = game.question
        val url = question?.let { place(it.songs[it.answer].id) }
        if (question == null || url == null) {
            leaveOut()
            return
        }
        sound.play(url, question.start)
    }

    /** The song asked about cannot be played. Another is asked about, and nothing is counted. */
    private fun leaveOut() {
        game.question?.let { question -> pool = pool.filter { it.id != question.songs[question.answer].id } }
        next()
    }

    private fun afterTelling() {
        if (game.goOn()) {
            next()
        } else {
            show()
            sound.stop()
            stopBeat()
        }
    }

    private fun startBeat() {
        stopBeat()
        last = System.nanoTime()
        beat = scope.launch {
            while (isActive) {
                delay(100)
                tick()
            }
        }
    }

    private fun stopBeat() {
        beat?.cancel()
        beat = null
    }

    private fun tick() {
        val now = System.nanoTime()
        val went = (now - last) / 1e9
        last = now
        waited += went
        when (game.phase) {
            MusicQuiz.Phase.Asking -> {
                if (!heard) {
                    heard = sound.heard
                    if (!heard && (waited > 4 || sound.failed)) leaveOut()
                    return
                }
                val felt = game.tick(went)
                show()
                if (!felt) return
                if (game.phase == MusicQuiz.Phase.Asking) {
                    onEvent?.invoke(ExtraFeedback.tick)
                } else {
                    waited = 0.0
                    onEvent?.invoke(ExtraFeedback.bump)
                }
            }
            is MusicQuiz.Phase.Told -> if (waited > 2) afterTelling()
            MusicQuiz.Phase.Ready, MusicQuiz.Phase.Over -> {}
        }
    }
}

// MARK: Screens

/** A few words over a game that waits. */
@Composable
fun GamePrompt(title: String, line: String, metrics: LCDMetrics, modifier: Modifier = Modifier) {
    val m = metrics
    with(m.density) {
        Column(
            modifier
                .background(Theme.lcdSurface)
                .strokeBorder(Theme.lcdInk, m.points(1.5f))
                .padding(horizontal = (12 * m.unit).toDp(), vertical = (8 * m.unit).toDp()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((3 * m.unit).toDp()),
        ) {
            BasicText(title, style = m.lcd(17 * m.unit).copy(color = Theme.lcdInk))
            BasicText(line, style = m.lcd(11.5f * m.unit, strong = false).copy(color = Theme.lcdSecondary, textAlign = TextAlign.Center))
        }
    }
}

/** The score on the left, the best on the right, and what is left of the game between them. */
@Composable
internal fun GameHeader(score: Int, best: Int, m: LCDMetrics, between: @Composable (TextStyle) -> Unit = {}) {
    val small = m.lcd(11.5f * m.unit).monospacedDigit().copy(color = Theme.lcdSecondary)
    with(m.density) {
        Row(
            Modifier.fillMaxWidth().height((20 * m.unit).toDp()).padding(horizontal = (8 * m.unit).toDp()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText("Score $score", style = small, modifier = Modifier.weight(1f))
            between(small)
            BasicText("Best $best", style = small.copy(textAlign = TextAlign.End), modifier = Modifier.weight(1f))
        }
    }
}

@Composable
fun BrickScreen(extras: Extras, metrics: LCDMetrics, accent: LCDAccent) {
    LaunchedEffect(extras) {
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            extras.advanceBrick((now - last) / 1e9)
            last = now
        }
    }
    val game = extras.brick
    val m = metrics
    val header = 20 * m.unit
    val scale = min(
        (m.body.width - m.points(8f)) / BrickGame.width.toFloat(),
        (m.body.height - header - m.points(6f)) / BrickGame.height.toFloat(),
    )
    val status = when (game.phase) {
        BrickGame.Phase.ready -> "Press the center to send the ball off."
        BrickGame.Phase.running -> "Running."
        BrickGame.Phase.paused -> "Paused."
        BrickGame.Phase.over -> "Game over."
    }
    with(m.density) {
        Column(
            Modifier
                .size(m.body.width.toDp(), m.body.height.toDp())
                .clearAndSetSemantics { contentDescription = "Brick. Score ${game.score}. ${game.balls} balls left. $status" },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GameHeader(game.score, game.best, m) {
                Row(horizontalArrangement = Arrangement.spacedBy((4 * m.unit).toDp())) {
                    repeat(max(0, game.balls)) {
                        Canvas(Modifier.size((5.5f * m.unit).toDp())) { drawCircle(Theme.lcdSecondary) }
                    }
                }
            }
            Box(contentAlignment = Alignment.Center) {
                Canvas(
                    Modifier
                        .size((BrickGame.width.toFloat() * scale).toDp(), (BrickGame.height.toFloat() * scale).toDp())
                        .drawBehind {
                            // A one-point frame just outside the field.
                            val line = m.points(1f)
                            drawRect(Theme.lcdSecondary, topLeft = Offset(-line / 2, -line / 2), size = Size(size.width + line, size.height + line), style = Stroke(line))
                        },
                ) {
                    fun box(x: Double, y: Double, width: Double, height: Double) =
                        Rect(Offset((x * scale).toFloat(), (y * scale).toFloat()), Size((width * scale).toFloat(), (height * scale).toFloat()))
                    clipRect {
                        drawRect(Theme.lcdTitle.copy(alpha = 0.35f))
                        game.wall.forEachIndexed { index, stands ->
                            if (!stands) return@forEachIndexed
                            val row = index / BrickGame.columns
                            val brick = box(
                                index % BrickGame.columns * BrickGame.brick.width,
                                BrickGame.wallTop + row * BrickGame.brick.height,
                                BrickGame.brick.width,
                                BrickGame.brick.height,
                            ).deflate(m.points(0.75f))
                            // The rows that score more are darker.
                            drawRect(Theme.selection(accent).copy(alpha = 1 - row * 0.15f), brick.topLeft, brick.size)
                        }
                        val paddle = extras.paddle
                        val bar = box(paddle - BrickGame.paddle.width / 2, BrickGame.paddle.y, BrickGame.paddle.width, BrickGame.paddle.height)
                        drawRoundRect(Theme.lcdInk, bar.topLeft, bar.size, CornerRadius(bar.height / 2))
                        // The ball waits on the paddle, so it slides with it.
                        val x = if (game.phase == BrickGame.Phase.ready) paddle else game.ball.x
                        drawCircle(Theme.lcdInk, (BrickGame.radius * scale).toFloat(), Offset((x * scale).toFloat(), (game.ball.y * scale).toFloat()))
                    }
                }
                val words = when (game.phase) {
                    BrickGame.Phase.running -> null
                    BrickGame.Phase.paused -> "Paused" to "Center to go on"
                    BrickGame.Phase.over -> "Game over" to "Center to play again"
                    BrickGame.Phase.ready -> (if (game.level > 1) "Wall ${game.level}" else "Brick") to "Center to send the ball off"
                }
                // Between the wall and the paddle, so neither is covered.
                words?.let { (title, line) -> GamePrompt(title, line, m, Modifier.offset(y = (BrickGame.height.toFloat() * scale * 0.09f).toDp())) }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
fun QuizScreen(runner: QuizRunner, metrics: LCDMetrics, accent: LCDAccent) {
    val m = metrics
    val quiz = runner.quiz
    val question = quiz.question
    val told = quiz.phase as? MusicQuiz.Phase.Told
    with(m.density) {
        Box(Modifier.size(m.body.width.toDp(), m.body.height.toDp()), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                GameHeader(quiz.score, quiz.best, m) { small ->
                    Row(
                        Modifier.clearAndSetSemantics { contentDescription = "${quiz.missed} of ${MusicQuiz.misses} misses" },
                        horizontalArrangement = Arrangement.spacedBy((4 * m.unit).toDp()),
                    ) {
                        repeat(MusicQuiz.misses) { miss ->
                            BasicText("✕", style = small, modifier = Modifier.graphicsLayer { alpha = if (miss < quiz.missed) 1f else 0.22f })
                        }
                    }
                }
                if (question != null && (quiz.phase == MusicQuiz.Phase.Asking || told != null)) {
                    val left = (quiz.left / MusicQuiz.time).toFloat()
                    Canvas(Modifier.size((m.body.width - 20 * m.unit).toDp(), (9 * m.unit).toDp())) {
                        val line = m.points(1f)
                        drawRect(Theme.lcdTitle)
                        drawRect(Theme.selection(accent), size = Size(size.width * left, size.height))
                        drawRect(Theme.lcdRule, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), style = Stroke(line))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        BasicText(quizLine(quiz), style = m.lcd(14 * m.unit).copy(color = Theme.lcdInk))
                    }
                    question.songs.forEachIndexed { index, song ->
                        val gone = index in question.gone
                        val hint = if (told == null) "" else if (index == question.answer) "✓" else if (index == question.picked) "✕" else ""
                        // While it is asked the wheel's title is lit, and once it is told, the right one.
                        val lit = index == if (told != null) question.answer else quiz.highlight
                        LCDButton(
                            onClick = { runner.tap(index) },
                            modifier = Modifier
                                .height(m.row.toDp())
                                .graphicsLayer { alpha = if (gone) 0.18f else 1f }
                                .then(if (gone) Modifier.clearAndSetSemantics {} else Modifier),
                        ) {
                            LCDRowView(LCDRow(title = song.title, hint = hint), selected = lit, accent = accent, metrics = m)
                        }
                    }
                    Spacer(Modifier.height((6 * m.unit).toDp()))
                } else {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        GamePrompt(if (quiz.phase == MusicQuiz.Phase.Over) "${quiz.score} points" else "Music Quiz", quizInvitation(quiz, runner.tooFew), m)
                    }
                }
            }
            if (runner.paused) GamePrompt("Paused", "Center to go on", m)
        }
    }
}

private fun quizLine(quiz: QuizRunner.View): String {
    val told = quiz.phase as? MusicQuiz.Phase.Told ?: return "Which song is this?"
    if (told.right) return "That's it!"
    return if (quiz.question?.picked == null) "Time's up" else "No, it was this one"
}

private fun quizInvitation(quiz: QuizRunner.View, tooFew: Boolean): String {
    if (tooFew) return "It takes four songs on this phone.\nAdd some under Import."
    if (quiz.phase != MusicQuiz.Phase.Over) return "Name the song from a few seconds of it.\nCenter to start"
    return if (quiz.score > 0 && quiz.score == quiz.best) "Your best so far.\nCenter to play again" else "Center to play again"
}
