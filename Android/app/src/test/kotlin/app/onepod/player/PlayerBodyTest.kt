package app.onepod.player

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import app.onepod.core.ShellFinish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The pure parts of the player's body: the Extras' rules, the LCD's sizes, the haptics' choices and the finish grades. */
class PlayerBodyTest {
    // MARK: Snake

    private fun running(seed: ULong = 7uL) = SnakeGame(seed = seed).apply { phase = SnakeGame.Phase.running }

    @Test
    fun snakeStartsInTheMiddleRowHeadingRight() {
        val game = SnakeGame(seed = 1uL)
        assertEquals(listOf(SnakeGame.Cell(6, 6), SnakeGame.Cell(5, 6), SnakeGame.Cell(4, 6)), game.body)
        assertEquals(SnakeGame.Cell(1, 0), game.heading)
        assertEquals(SnakeGame.Cell(14, 6), game.food)
        assertEquals(SnakeGame.Phase.ready, game.phase)
        assertEquals(0.22, game.interval, 1e-12)
    }

    @Test
    fun snakeDoesNotMoveUntilRunning() {
        val game = SnakeGame(seed = 1uL)
        assertEquals(SnakeGame.Outcome.moved, game.step())
        assertEquals(SnakeGame.Cell(6, 6), game.body.first())
        game.turn(1)
        assertEquals(SnakeGame.Cell(1, 0), game.heading)
    }

    @Test
    fun aSecondTurnInOneMoveWaitsForTheNext() {
        val game = running()
        game.turn(1)
        // A right turn on a screen whose y grows downward: heading right becomes heading down.
        assertEquals(SnakeGame.Cell(0, 1), game.heading)
        game.turn(1)
        assertEquals(SnakeGame.Cell(0, 1), game.heading)
        game.step()
        assertEquals(SnakeGame.Cell(6, 7), game.body.first())
        // The queued turn is taken after that move: now heading left, a U-turn over two moves.
        assertEquals(SnakeGame.Cell(-1, 0), game.heading)
        game.step()
        assertEquals(SnakeGame.Cell(5, 7), game.body.first())
    }

    @Test
    fun eatingGrowsAndScoresAndMovesTheFoodOffTheSnake() {
        val game = running()
        repeat(7) { assertEquals(SnakeGame.Outcome.moved, game.step()) }
        assertEquals(SnakeGame.Outcome.ate, game.step())
        assertEquals(1, game.score)
        assertEquals(4, game.body.size)
        assertFalse(game.food in game.body)
        // The same seed puts the food in the same place.
        val again = running()
        repeat(8) { again.step() }
        assertEquals(game.food, again.food)
    }

    @Test
    fun hittingTheWallEndsTheGameAndKeepsTheBest() {
        val game = running()
        var outcome = SnakeGame.Outcome.moved
        var moves = 0
        while (outcome != SnakeGame.Outcome.died && moves < 50) {
            outcome = game.step()
            moves += 1
        }
        assertEquals(SnakeGame.Outcome.died, outcome)
        assertEquals(SnakeGame.Phase.over, game.phase)
        assertTrue(game.score >= 1)
        assertEquals(game.score, game.best)
        // Columns 7 to 20 are open ahead of the head, then the wall.
        assertEquals(15, moves)
        assertEquals(SnakeGame.Outcome.moved, game.step())
    }

    // MARK: Stopwatch

    @Test
    fun stopwatchBanksWhatItRanAndResets() {
        val watch = Stopwatch()
        assertFalse(watch.running)
        watch.toggle(now = 1_000)
        assertTrue(watch.running)
        assertEquals(2.5, watch.elapsed(at = 3_500), 1e-9)
        watch.toggle(now = 4_000)
        assertFalse(watch.running)
        assertEquals(3.0, watch.elapsed(at = 99_000), 1e-9)
        watch.toggle(now = 10_000)
        assertEquals(4.0, watch.elapsed(at = 11_000), 1e-9)
        watch.reset()
        assertEquals(0.0, watch.elapsed(at = 12_000), 1e-9)
        assertNull(watch.startedAt)
    }

    // MARK: LCD

    @Test
    fun theHighlightPushesTheWindowOnlyAtItsEdges() {
        assertEquals(2, LCDMetrics.window(previous = 0, selection = 9, visible = 8, count = 20))
        assertEquals(5, LCDMetrics.window(previous = 5, selection = 9, visible = 8, count = 20))
        assertEquals(3, LCDMetrics.window(previous = 5, selection = 3, visible = 8, count = 20))
        assertEquals(12, LCDMetrics.window(previous = 15, selection = 19, visible = 8, count = 20))
        assertEquals(0, LCDMetrics.window(previous = 4, selection = 2, visible = 8, count = 5))
    }

    @Test
    fun metricsScaleFromTheMasterScreen() {
        // The 1Pod_Pixel's LCD: 831 × 615 pixels at 2.625 pixels a point.
        val metrics = LCDMetrics(Size(831f, 615f), Density(2.625f))
        assertEquals(831f / 326f, metrics.unit, 1e-6f)
        assertEquals(64f, metrics.title, 0f)
        assertEquals(8, metrics.rows)
        assertEquals((615f - 64f) / 8f, metrics.row, 1e-4f)
        assertEquals(Size(831f, 551f), metrics.body)
        // A small screen still shows four rows, and the title bar is never under 24 points.
        val small = LCDMetrics(Size(200f, 60f), Density(1f))
        assertEquals(24f, small.title, 0f)
        assertEquals(4, small.rows)
    }

    @Test
    fun theLCDsTextIsTheSameSizeWhateverTheSystemTextSize() {
        // From Android 14 the system scales large text by less than its font scale. At 2×, text
        // drawn under the phone's own density came out smaller than the pixels it was given.
        for (scale in listOf(1f, 1.3f, 2f)) {
            val phone = Density(density = 2.625f, fontScale = scale)
            val player = playerDensity(phone)
            assertEquals(2.625f, player.density, 0f)
            for (pixels in listOf(20f, 48f, 96f)) {
                assertEquals("$pixels px at $scale×", pixels, with(player) { pixelsToSp(pixels, player).toPx() }, 0.01f)
            }
        }
    }

    // MARK: Haptics

    @Test
    fun transientsBecomeThePrimitiveClosestToTheirSharpness() {
        // A slow detent lands hard; its body is soft and low.
        assertEquals(Pattern.CLICK, Pattern.transientPrimitive(0.92f, 0.74f))
        assertEquals(Pattern.LOW_TICK, Pattern.transientPrimitive(0.34f, 0.18f))
        // A fast one is light and sharp, the tick Android keeps for repeated feedback.
        assertEquals(Pattern.TICK, Pattern.transientPrimitive(0.5f, 0.98f))
        // The end of a list is a dull heavy one.
        assertEquals(Pattern.THUD, Pattern.transientPrimitive(0.8f, 0.1f))
    }

    @Test
    fun theClickIsMadeAsTheIPhoneMakesIt() {
        val wav = Haptics.clickWAV()
        assertEquals(44 + 529 * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVEfmt ", String(wav, 8, 8))
        assertEquals("data", String(wav, 36, 4))
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 529 * 2, header.getInt(4))
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(44_100, header.getInt(24))
        assertEquals(88_200, header.getInt(28))
        assertEquals(16, header.getShort(34).toInt())
        val samples = (0 until 529).map { header.getShort(44 + it * 2).toInt() }
        // Worked out separately from the Swift: the same noise generator, partials and truncation.
        assertEquals(listOf(-4262, 16829, 15669, 20029, 6299, -5053), samples.take(6))
        assertEquals(-1967, samples[100])
        assertEquals(-11, samples.last())
        assertEquals(52269, samples.sum())
    }

    // MARK: Finishes

    /** A color through a 4×5 matrix, in bytes, clamped as the GPU stores it. */
    private fun apply(matrix: FloatArray, rgb: IntArray): IntArray = IntArray(3) { row ->
        var sum = matrix[row * 5 + 3] * 255f + matrix[row * 5 + 4]
        for (k in 0 until 3) sum += matrix[row * 5 + k] * rgb[k]
        sum.coerceIn(0f, 255f).let { Math.round(it) }
    }

    private fun assertBytes(expected: DoubleArray, actual: IntArray) {
        for (i in 0 until 3) assertEquals("channel $i", expected[i] * 255, actual[i].toDouble(), 1.5)
    }

    @Test
    fun gradesMatchWhatSwiftUIDraws() {
        // Read back from SwiftUI's ImageRenderer into an sRGB bitmap, for the color (153, 77, 204).
        val color = intArrayOf(153, 77, 204)
        assertBytes(doubleArrayOf(0.0, 0.5255, 0.4510), apply(FinishGrade.grade(hue = 250f), color))
        assertBytes(doubleArrayOf(0.2353, 0.4078, 0.8157), apply(FinishGrade.grade(hue = -48f), color))
        assertBytes(doubleArrayOf(0.5608, 0.3216, 0.7216), apply(FinishGrade.grade(saturation = 0.8f), color))
        assertBytes(doubleArrayOf(0.4000, 0.4000, 0.4039), apply(FinishGrade.grade(saturation = 0.01f), color))
        assertBytes(doubleArrayOf(0.6157, 0.2902, 0.8314), apply(FinishGrade.grade(saturation = 1.08f), color))
        assertBytes(doubleArrayOf(0.6392, 0.3412, 0.8392), apply(FinishGrade.grade(brightness = 0.04f), color))
        assertBytes(doubleArrayOf(0.6118, 0.2784, 0.8314), apply(FinishGrade.grade(contrast = 1.1f), color))
        assertBytes(doubleArrayOf(0.5961, 0.3098, 0.7882), apply(FinishGrade.grade(contrast = 0.96f), color))
        val dark = intArrayOf(25, 13, 51)
        assertBytes(doubleArrayOf(0.0588, 0.0039, 0.1686), apply(FinishGrade.grade(contrast = 1.1f), dark))
        assertBytes(doubleArrayOf(0.1412, 0.0902, 0.2392), apply(FinishGrade.grade(brightness = 0.04f), dark))
    }

    @Test
    fun violetIsThePhotographAsItIs() {
        assertNull(FinishGrade(ShellFinish.violet).matrix)
        for (finish in ShellFinish.entries.filter { it != ShellFinish.violet }) {
            assertTrue(finish.name, FinishGrade(finish).matrix != null)
        }
    }
}
