package app.onepod.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/GameTests.swift.

class GameTests {
    // MARK: Brick

    /** Plays with a paddle that follows the ball, for some seconds of play. */
    private fun play(game: BrickGame, seconds: Double, check: (BrickGame.Outcome) -> Unit) {
        var time = 0.0
        while (time < seconds && game.phase != BrickGame.Phase.over) {
            if (game.phase == BrickGame.Phase.ready) game.press()
            val away = game.ball.x - game.paddleX
            if (abs(away) > 4) game.move(if (away > 0) 1 else -1)
            check(game.step(1.0 / 60))
            time += 1.0 / 60
        }
    }

    @Test fun testTheBallStaysInTheFieldAndTakesTheWallDown() {
        for (seed in 1L..8L) {
            val game = BrickGame(seed = seed)
            var standing = game.wall.size
            play(game, seconds = 60.0) { told ->
                assertTrue(game.ball.x in 0.0..BrickGame.width && game.ball.y >= 0 && game.ball.y < BrickGame.height + 5, "${game.ball}")
                val now = game.wall.count { it }
                if (told != BrickGame.Outcome.cleared) assertTrue(standing - now <= 2, "no more than a step can reach")
                standing = now
            }
            assertTrue(game.score > 200, "seed $seed")
            assertEquals(game.score, game.best)
        }
    }

    @Test fun testAClearedWallComesBackFaster() {
        val game = BrickGame(seed = 5)
        var cleared = false
        play(game, seconds = 900.0) { told -> cleared = cleared || told == BrickGame.Outcome.cleared }
        assertTrue(cleared)
        assertTrue(game.level > 1)
        assertTrue(game.pace > BrickGame(seed = 5).pace)
    }

    @Test fun testThreeBallsAndTheGameIsOver() {
        val game = BrickGame(seed = 3, best = 40_000)
        while (game.move(1)) {}
        assertEquals(BrickGame.width - BrickGame.paddle.width / 2, game.paddleX)
        assertFalse(game.move(3), "at the side already")
        var lost = 0
        for (frame in 0 until 60 * 600) {
            if (game.phase == BrickGame.Phase.over) break
            if (game.phase == BrickGame.Phase.ready) game.press()
            // The paddle keeps out of the way.
            game.move(if (game.ball.x > BrickGame.width / 2) -1 else 1)
            val told = game.step(1.0 / 60)
            if (told == BrickGame.Outcome.lost || told == BrickGame.Outcome.over) lost += 1
        }
        assertEquals(BrickGame.Phase.over, game.phase)
        assertEquals(3, lost)
        assertEquals(0, game.balls)
        assertEquals(40_000, game.best, "the best score stays")
        assertFalse(game.move(1))
        game.press()
        assertEquals(BrickGame.Phase.ready, game.phase)
        assertEquals(3, game.balls)
        assertEquals(0, game.score)
        assertEquals(40_000, game.best)
    }

    @Test fun testTheBallWaitsOnThePaddleAndAPauseHoldsIt() {
        val game = BrickGame(seed = 9)
        assertEquals(BrickGame.Outcome.moved, game.step(1.0))
        assertTrue(game.move(-2))
        assertEquals(game.paddleX, game.ball.x)
        game.press()
        game.step(0.02)
        game.pause()
        val held = game.copy()
        assertEquals(BrickGame.Outcome.moved, game.step(1.0))
        assertEquals(held, game)
        assertFalse(game.move(1), "nothing moves while it is stopped")
        game.press()
        game.step(0.02)
        assertNotEquals(held.ball.y, game.ball.y)
    }

    @Test fun testALateFrameDoesNotThrowTheBall() {
        val game = BrickGame(seed = 2)
        game.press()
        val before = game.ball.y
        game.step(30.0)
        assertTrue(before - game.ball.y < 5)
    }

    // MARK: Music Quiz

    private fun songs(count: Int, artists: Int = 3): List<QuizSong> =
        (0 until count).map { QuizSong(id = id("q$it"), title = "Song $it", artist = "Artist ${it % artists}") }

    @Test fun testAQuestionHasFourTitlesAndOneOfThemPlays() {
        val quiz = MusicQuiz(seed = 1)
        val list = songs(30)
        repeat(50) {
            assertTrue(quiz.ask(from = list))
            val question = assertNotNull(quiz.question)
            assertEquals(4, question.songs.size)
            assertEquals(4, question.songs.map { it.id }.toSet().size)
            assertTrue(question.answer in question.songs.indices)
            assertTrue(question.start in 0.15..0.6)
            // Two of the others are by the same artist, as there are enough of them.
            val artist = question.songs[question.answer].artist
            assertTrue(question.songs.count { it.artist == artist } >= 3)
        }
    }

    @Test fun testSongsAreNotAskedAgainSoon() {
        val quiz = MusicQuiz(seed = 7)
        val list = songs(20)
        val heard = mutableListOf<TrackID>()
        repeat(40) {
            assertTrue(quiz.ask(from = list))
            val question = assertNotNull(quiz.question)
            val id = question.songs[question.answer].id
            assertFalse(id in heard.takeLast(9))
            heard += id
        }
    }

    @Test fun testTooFewSongsAndSongsOfOneName() {
        val quiz = MusicQuiz(seed = 1)
        assertFalse(quiz.ask(from = songs(3)))
        assertEquals(MusicQuiz.Phase.Ready, quiz.phase)
        // Two recordings of one song could both be right, so only one of them is in the quiz.
        val twice = songs(4) + listOf(QuizSong(id = id("again"), title = "song 0", artist = "Other"), QuizSong(id = id("none"), title = " ", artist = "Other"))
        assertEquals(listOf("q0", "q1", "q2", "q3"), MusicQuiz.askable(twice).map { it.id.rawValue })
    }

    @Test fun testQuickAnswersScoreMoreAndThreeMissesEndTheGame() {
        val quiz = MusicQuiz(seed = 4)
        val list = songs(12)
        fun aim(right: Boolean) {
            val question = quiz.question ?: return
            val to = if (right) question.answer else question.songs.indices.first { it != question.answer && it !in question.gone }
            while (quiz.highlight != to) assertTrue(quiz.turn(if (to > quiz.highlight) 1 else -1))
        }
        assertTrue(quiz.ask(from = list))
        aim(right = true)
        assertTrue(quiz.pick())
        assertEquals(100, quiz.score)
        assertEquals(MusicQuiz.Phase.Told(right = true), quiz.phase)
        assertFalse(quiz.pick(), "answered once")
        assertTrue(quiz.goOn())

        assertTrue(quiz.ask(from = list))
        quiz.tick(MusicQuiz.time / 2 - 0.01)
        aim(right = true)
        assertTrue(quiz.pick())
        assertEquals(155, quiz.score)
        for (miss in 1..3) {
            assertTrue(quiz.goOn())
            assertTrue(quiz.ask(from = list))
            aim(right = false)
            assertFalse(quiz.pick())
            assertEquals(miss, quiz.missed)
        }
        assertFalse(quiz.goOn())
        assertEquals(MusicQuiz.Phase.Over, quiz.phase)
        assertEquals(155, quiz.best)
        assertTrue(quiz.ask(from = list))
        assertEquals(0, quiz.score)
        assertEquals(0, quiz.missed)
        assertEquals(155, quiz.best)
    }

    @Test fun testWrongTitlesGoAsTheTimeRunsAndThenItIsUp() {
        for (seed in 1L..30L) {
            val quiz = MusicQuiz(seed = seed)
            assertTrue(quiz.ask(from = songs(12)))
            var time = 0.0
            var told = 0
            while (quiz.phase == MusicQuiz.Phase.Asking) {
                if (quiz.tick(0.1)) told += 1
                time += 0.1
                val question = assertNotNull(quiz.question)
                assertFalse(question.answer in question.gone)
                assertFalse(quiz.highlight in question.gone, "the highlight is never on a title that went")
            }
            assertEquals(MusicQuiz.time, time, 0.15)
            assertEquals(3, told, "two titles, and the end")
            assertEquals(2, quiz.question?.gone?.size)
            assertEquals(MusicQuiz.Phase.Told(right = false), quiz.phase)
            assertNull(assertNotNull(quiz.question).picked)
        }
    }

    @Test fun testBestScoresAreReadBack() {
        val scores = GameScores(snake = 4, brick = 900, quiz = 310)
        assertEquals(scores, storedJson.decodeFromString<GameScores>(storedJson.encodeToString(scores)))
        assertEquals(GameScores(snake = 7), storedJson.decodeFromString<GameScores>("""{"snake":7}"""))
    }

    // MARK: Not in GameTests.swift

    /** The numbers and the questions are the ones the Swift core printed for the same seeds. */
    @Test fun testTheSameSeedGivesTheNumbersSwiftGives() {
        val generator = SeededGenerator(seed = 7)
        assertEquals(listOf(0x63cbe1e459320dd7uL, 0x44c3cd7f43c661cuL, 0xe6984080bab12a02uL), List(3) { generator.next().toULong() })
        assertEquals(listOf(0.47487908790842337, 0.4357325685034405, 0.374829456684823), List(3) { generator.nextDouble(0.3, 0.6) })
        assertEquals(listOf(false, false, true, true, true, true, true, true), List(8) { generator.nextBoolean() })
        assertEquals(listOf(8L, 5L, 8L, 3L, 6L, 7L, 6L, 1L), List(8) { generator.next(upperBound = 10L) })
        assertEquals(listOf('c', 'd', 'h', 'h'), List(4) { "abcdefgh".toList().randomElement(generator) })
        assertEquals(listOf(0, 3, 7, 5, 2, 1, 6, 4), (0 until 8).toMutableList().also { it.shuffle(generator) })

        val quiz = MusicQuiz(seed = 1)
        val list = songs(30)
        val asked = List(3) {
            assertTrue(quiz.ask(from = list))
            val question = assertNotNull(quiz.question)
            Triple(question.songs.map { it.id.rawValue }, question.answer, question.start)
        }
        assertEquals(
            listOf(
                Triple(listOf("q28", "q23", "q22", "q16"), 3, 0.38853554887571495),
                Triple(listOf("q21", "q3", "q12", "q4"), 2, 0.4711968612794688),
                Triple(listOf("q1", "q28", "q19", "q22"), 0, 0.4686806627175001),
            ),
            asked,
        )
    }
}
