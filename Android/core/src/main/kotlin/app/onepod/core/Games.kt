package app.onepod.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Games.swift. The games are each kept by one
// owner, so they are classes with their own state where Swift has structs. The same seed gives the
// same numbers as in Swift, so the same questions in the quiz.

/** A generator that gives the same numbers for the same seed, so a game can be played again in a test. */
internal class SeededGenerator(seed: Long) : RandomNumberGenerator {
    private var state = seed

    // SplitMix64.
    override fun next(): Long {
        state += 0x9E37_79B9_7F4A_7C15uL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58_476D_1CE4_E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D0_49BB_1331_11EBuL.toLong()
        return z xor (z ushr 31)
    }

    /** Another that goes on from where this one is, as assigning Swift's struct makes. */
    fun copy() = SeededGenerator(state)
}

/** Swift's `Bool.random(using:)`. */
internal fun RandomNumberGenerator.nextBoolean(): Boolean = (next() ushr 17) and 1L == 0L

/** Swift's `Double.random(in: from...through, using:)`: one of 2^53 + 1 places from end to end. */
internal fun RandomNumberGenerator.nextDouble(from: Double, through: Double): Double {
    val places = 1L shl 53
    val place = next(upperBound = places + 1)
    if (place == places) return through
    return (through - from) * (place.toDouble() / places) + from
}

/** Swift's `randomElement(using:)`. */
internal fun <T> List<T>.randomElement(using: RandomNumberGenerator): T? =
    if (isEmpty()) null else this[using.next(upperBound = size.toLong()).toInt()]

/** Swift's `shuffled(using:)`. */
private fun <T> List<T>.shuffled(using: RandomNumberGenerator): List<T> = toMutableList().also { it.shuffle(using) }

/**
 * Brick: the wheel moves the paddle, and the ball takes the wall down. Three balls, and a new, faster
 * wall each time one is cleared. Lengths are in units of a field 100 wide.
 */
class BrickGame(seed: Long = SystemRandomNumberGenerator().next(), best: Int = 0) {
    enum class Phase {
        /** The ball sits on the paddle. The center sends it off. */
        ready,
        running,
        paused,
        over,
    }

    /** The most telling thing that happened in a step, for what is felt. The later ones tell more. */
    enum class Outcome { moved, bounced, hit, cleared, lost, over }

    data class Size(val width: Double, val height: Double)

    /** The paddle's size, and how far down it is. */
    data class Paddle(val width: Double, val height: Double, val y: Double)

    data class Point(val x: Double, val y: Double)

    var phase = Phase.ready
        private set

    /** The middle of the paddle. */
    var paddleX = width / 2
        private set
    var ball = Point(width / 2, paddle.y - radius)
        private set
    private var speed = Point(0.0, 0.0)

    /** Whether each brick stands, row by row from the top. */
    var wall = wholeWall
        private set
    var score = 0
        private set
    var best = best
        private set
    var level = 1
        private set

    /** Balls left, the one in play with them. */
    var balls = 3
        private set
    private var generator = SeededGenerator(seed)

    /** The game as it is now, which stays so while this one goes on: Swift's struct assigned. */
    fun copy(): BrickGame = BrickGame(seed = 0).also { it.become(this) }

    private fun become(other: BrickGame) {
        phase = other.phase
        paddleX = other.paddleX
        ball = other.ball
        speed = other.speed
        wall = other.wall
        score = other.score
        best = other.best
        level = other.level
        balls = other.balls
        generator = other.generator.copy()
    }

    /** All but the generator, as in Swift. */
    override fun equals(other: Any?): Boolean = other is BrickGame && seen == other.seen

    override fun hashCode(): Int = seen.hashCode()

    private val seen: List<Any> get() = listOf(phase, paddleX, ball, speed, wall, score, best, level, balls)

    /** Units a second. Each wall is a little faster than the one before, up to a pace a thumb can follow. */
    internal val pace: Double get() = minOf(78.0, 44 + (level - 1) * 5.0)

    /** The center: sends the ball off, stops the game, goes on, or starts another. */
    fun press() {
        when (phase) {
            Phase.ready -> {
                // Off to one side or the other, never straight up.
                val angle = generator.nextDouble(0.3, 0.6) * (if (generator.nextBoolean()) 1 else -1)
                speed = Point(sin(angle) * pace, -cos(angle) * pace)
                phase = Phase.running
            }
            Phase.running -> phase = Phase.paused
            Phase.paused -> phase = Phase.running
            Phase.over -> become(BrickGame(seed = generator.next(), best = best))
        }
    }

    fun pause() {
        if (phase == Phase.running) phase = Phase.paused
    }

    /** The wheel. False when the paddle is at the side already, or the game is not on. */
    fun move(steps: Int): Boolean {
        if (phase != Phase.running && phase != Phase.ready) return false
        val half = paddle.width / 2
        val next = minOf(maxOf(paddleX + steps * stride, half), width - half)
        if (next == paddleX) return false
        paddleX = next
        if (phase == Phase.ready) ball = ball.copy(x = next)
        return true
    }

    /** Moves the ball on by some seconds. */
    fun step(seconds: Double): Outcome {
        if (phase != Phase.running || !(seconds > 0)) return Outcome.moved
        var told = Outcome.moved
        // A late frame is played as a short one: the ball must not jump past the paddle unseen.
        var left = minOf(seconds, 0.05) * pace
        // In pieces shorter than a brick is thick, so nothing is passed through.
        while (left > 0 && phase == Phase.running) {
            val piece = minOf(left, 0.6)
            left -= piece
            told = maxOf(told, advance(piece / pace))
        }
        return told
    }

    private fun advance(seconds: Double): Outcome {
        val from = ball
        ball = Point(ball.x + speed.x * seconds, ball.y + speed.y * seconds)
        var told = Outcome.moved
        val r = radius
        if (ball.x < r || ball.x > width - r) {
            speed = speed.copy(x = if (ball.x < r) abs(speed.x) else -abs(speed.x))
            ball = ball.copy(x = minOf(maxOf(ball.x, r), width - r))
            told = Outcome.bounced
        }
        if (ball.y < r) {
            speed = speed.copy(y = abs(speed.y))
            ball = ball.copy(y = r)
            told = Outcome.bounced
        }
        val index = brickIndex(ball.x, ball.y)
        if (index != null) {
            wall = wall.toMutableList().also { it[index] = false }
            score += (rows - index / columns) * 10
            best = maxOf(best, score)
            // Which side it came to: from above or below unless it was level with the brick already.
            val top = wallTop + index / columns * brick.height
            speed = if (from.y - r < top + brick.height && from.y + r > top) speed.copy(x = -speed.x) else speed.copy(y = -speed.y)
            ball = from
            if (true !in wall) {
                nextWall()
                return Outcome.cleared
            }
            return Outcome.hit
        }
        val reach = paddle.width / 2 + r
        if (speed.y > 0 && from.y + r <= paddle.y + 0.7 && ball.y + r >= paddle.y && abs(ball.x - paddleX) <= reach) {
            // Where it lands on the paddle says where it goes: straight up from the middle, wide from an end.
            val angle = (ball.x - paddleX) / reach * 1.05
            speed = Point(sin(angle) * pace, -cos(angle) * pace)
            ball = ball.copy(y = paddle.y - r)
            return maxOf(told, Outcome.bounced)
        }
        if (ball.y - r > height) {
            balls -= 1
            if (balls <= 0) {
                phase = Phase.over
                return Outcome.over
            }
            serve()
            return Outcome.lost
        }
        return told
    }

    /** The standing brick the ball touches, if any: the one nearest its middle. */
    private fun brickIndex(x: Double, y: Double): Int? {
        val r = radius
        if (y - r > wallTop + rows * brick.height) return null
        var nearest: Int? = null
        var least = Double.POSITIVE_INFINITY
        for (index in wall.indices) {
            if (!wall[index]) continue
            val left = index % columns * brick.width
            val top = wallTop + index / columns * brick.height
            val dx = x - minOf(maxOf(x, left), left + brick.width)
            val dy = y - minOf(maxOf(y, top), top + brick.height)
            val distance = dx * dx + dy * dy
            if (distance <= r * r && distance < least) {
                nearest = index
                least = distance
            }
        }
        return nearest
    }

    private fun serve() {
        phase = Phase.ready
        ball = Point(paddleX, paddle.y - radius)
        speed = Point(0.0, 0.0)
    }

    private fun nextWall() {
        level += 1
        wall = wholeWall
        serve()
    }

    companion object {
        const val width = 100.0
        const val height = 62.0
        const val columns = 10
        const val rows = 5
        val brick = Size(width = 10.0, height = 3.6)

        /** How far down the first row of bricks starts. */
        const val wallTop = 7.0
        val paddle = Paddle(width = 17.0, height = 2.2, y = 56.0)
        const val radius = 1.3

        /** How far one step of the wheel moves the paddle: across the field in a little over half a turn. */
        internal const val stride = 6.0

        private val wholeWall: List<Boolean> = List(columns * rows) { true }
    }
}

/** A song the quiz can ask about. */
data class QuizSong(val id: TrackID, val title: String, val artist: String) {
    constructor(track: Track) : this(id = track.id, title = track.title, artist = track.artist)
}

/**
 * Music Quiz: a few seconds of a song from the listener's own library play, and the wheel picks its
 * title out of four. Quick answers score more. Wrong titles go one by one as the time runs, and the
 * third miss ends the game.
 */
class MusicQuiz(seed: Long = SystemRandomNumberGenerator().next(), best: Int = 0) {
    sealed interface Phase {
        data object Ready : Phase

        data object Asking : Phase

        /** Answered, or out of time. The right title is shown until the next question. */
        data class Told(val right: Boolean) : Phase

        data object Over : Phase
    }

    data class Question(
        val songs: List<QuizSong>,
        /** Which of them plays. */
        val answer: Int,
        /** Titles taken away as the time runs. */
        val gone: Set<Int> = emptySet(),
        /** What the listener chose, if they did. */
        val picked: Int? = null,
        /** How far into the song it starts, as a share of its length: past the opening. */
        val start: Double,
    )

    var phase: Phase = Phase.Ready
        private set
    var question: Question? = null
        private set
    var highlight = 0
        private set
    var left = time
        private set
    var score = 0
        private set
    var best = best
        private set
    var missed = 0
        private set
    var asked = 0
        private set
    private val generator = SeededGenerator(seed)

    /** Songs asked about lately, which are not asked again while there are others. */
    private val recent = ArrayList<TrackID>()

    /**
     * Asks about another song out of what `askable` gave. After the last miss, or before the first
     * question, a new game starts. False when there are too few songs.
     */
    fun ask(from: List<QuizSong>): Boolean {
        if (from.size < choices) return false
        if (phase == Phase.Over || phase == Phase.Ready) {
            score = 0
            missed = 0
            asked = 0
        }
        val held = recent.toSet()
        val fresh = from.filter { it.id !in held }
        val song = fresh.ifEmpty { from }.randomElement(generator) ?: return false
        recent.add(song.id)
        if (recent.size > minOf(60, from.size / 2)) recent.removeAt(0)
        // The others are by the same artist where there are such, which is harder.
        val near = from.filter { it.id != song.id && sameText(it.artist, song.artist) }.shuffled(generator).take(2)
        val taken = near.map { it.id }.toSet() + song.id
        val others = near.toMutableList()
        val rest = from.filter { it.id !in taken }.toMutableList()
        while (others.size < choices - 1 && rest.isNotEmpty()) {
            others += rest.removeAt(generator.next(upperBound = rest.size.toLong()).toInt())
        }
        val list = (others + song).shuffled(generator)
        question = Question(songs = list, answer = list.indexOf(song), start = generator.nextDouble(0.15, 0.6))
        highlight = 0
        left = time
        asked += 1
        phase = Phase.Asking
        return true
    }

    /** The wheel. Titles that are gone are passed over. False when there is none further that way. */
    fun turn(steps: Int): Boolean {
        val question = question
        if (phase != Phase.Asking || question == null || steps == 0) return false
        var place = highlight
        for (ignored in 0 until abs(steps)) {
            var next = place + steps.sign
            while (next in question.gone) next += steps.sign
            if (next !in question.songs.indices) break
            place = next
        }
        if (place == highlight) return false
        highlight = place
        return true
    }

    /** The center: the title under the highlight is the answer. True when it is right. */
    fun pick(): Boolean {
        val question = question
        if (phase != Phase.Asking || question == null) return false
        this.question = question.copy(picked = highlight)
        val right = highlight == question.answer
        if (right) {
            // A hundred at once, and ten at the last moment. Swift's rounded() takes a half away
            // from zero; the time left is never negative.
            score += 10 + Math.round(90 * left / time).toInt()
            best = maxOf(best, score)
        }
        tell(right)
        return right
    }

    /** Time passes. True when something on the screen changed that is felt: a title went, or the time is up. */
    fun tick(seconds: Double): Boolean {
        val question = question
        if (phase != Phase.Asking || question == null) return false
        left = swiftMax(0.0, left - seconds)
        if (left == 0.0) {
            tell(right = false)
            return true
        }
        // One wrong title goes at half time and another at a quarter.
        val due = if (left < time / 4) 2 else if (left < time / 2) 1 else 0
        if (question.gone.size >= due) return false
        val wrong = question.songs.indices.filter { it != question.answer && it !in question.gone }
        val out = wrong.randomElement(generator) ?: return false
        val gone = question.gone + out
        this.question = question.copy(gone = gone)
        if (highlight == out) {
            highlight = question.songs.indices.filter { it !in gone }.minByOrNull { abs(it - out) } ?: question.answer
        }
        return true
    }

    private fun tell(right: Boolean) {
        if (!right) missed += 1
        phase = Phase.Told(right)
    }

    /** After an answer was shown: true when the game goes on with another question. */
    fun goOn(): Boolean {
        if (phase !is Phase.Told) return false
        if (missed >= misses) {
            phase = Phase.Over
            return false
        }
        return true
    }

    companion object {
        const val choices = 4

        /** Seconds to answer in. */
        const val time = 12.0
        const val misses = 3

        /** Songs with different titles, one of each. The quiz needs four. */
        fun askable(songs: List<QuizSong>): List<QuizSong> {
            // By canonical form, as a Swift Set of Strings keeps them.
            val titles = HashSet<String>()
            return songs.filter { song ->
                val title = canonicalForm(sortName(song.title))
                title.isNotEmpty() && titles.add(title)
            }
        }
    }
}

/** The best score in each game. */
@Serializable
data class GameScores(val snake: Int = 0, val brick: Int = 0, val quiz: Int = 0)
