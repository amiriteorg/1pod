package app.onepod.player

import app.onepod.core.BrickGame
import app.onepod.core.ExtraApp
import app.onepod.core.MusicQuiz
import app.onepod.core.NavCommand
import app.onepod.core.QuizSong
import app.onepod.core.TrackID
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The games under Extras, without a screen and without sound. Their rules are tested in the core. */
class GamesTests {
    private lateinit var main: TestMain
    private lateinit var root: File
    private val sound = Sound()

    private class Sound : QuizSound {
        val played = ArrayList<String>()
        var unplayable: (String) -> Boolean = { false }
        var playing = false

        override fun play(url: String, start: Double) {
            assertTrue(start > 0 && start < 1)
            played.add(url)
            failed = unplayable(url)
            playing = !failed
        }

        override fun pause() {
            playing = false
        }

        override fun stop() {
            playing = false
        }

        override val heard get() = playing
        override var failed = false
    }

    @Before
    fun setUp() {
        main = TestMain()
        root = Files.createTempDirectory("1pod-games").toFile()
    }

    @After
    fun tearDown() {
        main.close()
        root.deleteRecursively()
    }

    private fun extras() = main.run { Extras(root, main.scope, sound) { throw AssertionError("The camera was made for a game") } }

    private fun songs(count: Int) = (1..count).map { QuizSong(TrackID.of("song$it")!!, "Song $it", "Artist") }

    @Test
    fun snakesBestIsStillThereAfterTheAppWasClosed() {
        val extras = extras()
        main.run {
            extras.open(ExtraApp.snake)
            extras.handle(ExtraApp.snake, NavCommand.Select)
        }
        // Straight on it eats the first dot, and then runs into the wall.
        main.until(what = "the end of the game") { extras.snake.phase == SnakeGame.Phase.over }
        assertEquals(1, extras.snake.best)
        assertEquals(1, extras().snake.best)
    }

    @Test
    fun aGameWaitsWhileTheAppIsNotInFront() {
        val extras = extras()
        main.run {
            extras.open(ExtraApp.snake)
            extras.handle(ExtraApp.snake, NavCommand.Select)
            extras.pause()
        }
        val body = extras.snake.body
        Thread.sleep(600)
        assertEquals(SnakeGame.Phase.paused, extras.snake.phase)
        assertEquals(body, extras.snake.body)
        main.run {
            extras.open(ExtraApp.brick)
            extras.handle(ExtraApp.brick, NavCommand.Select)
            extras.advanceBrick(0.05)
            extras.pause()
        }
        assertEquals(BrickGame.Phase.paused, extras.brick.phase)
        val ball = extras.brick.ball
        main.run { extras.advanceBrick(0.05) }
        assertEquals(ball, extras.brick.ball)
    }

    @Test
    fun aBrickGameIsPlayedWithTheWheelAndItsBestIsKept() {
        val extras = extras()
        main.run {
            extras.open(ExtraApp.brick)
            assertEquals(ExtraFeedback.tick, extras.handle(ExtraApp.brick, NavCommand.Wheel(1)))
            assertTrue(extras.brick.paddleX > BrickGame.width / 2)
            assertEquals("the paddle slides there", BrickGame.width / 2, extras.paddle, 0.0)
            extras.advanceBrick(0.5)
            assertEquals(extras.brick.paddleX, extras.paddle, 0.01)
            extras.handle(ExtraApp.brick, NavCommand.Select)
            var frames = 0
            while (extras.brick.score == 0 && frames++ < 2000) {
                // Sent off again after each ball that is lost, until a brick is hit.
                if (extras.brick.phase != BrickGame.Phase.running) extras.handle(ExtraApp.brick, NavCommand.Select)
                extras.advanceBrick(1.0 / 60)
            }
            assertTrue(extras.brick.score > 0)
            extras.close(ExtraApp.brick)
        }
        assertEquals(extras.brick.best, extras().brick.best)
    }

    @Test
    fun theQuizPlaysSongsOfItsOwnAndKeepsTheBestScore() {
        val extras = extras()
        val quiz = extras.quiz
        val music = ArrayList<Boolean>()
        main.run {
            quiz.songs = { songs(6) }
            quiz.place = { "file:///${it.rawValue}" }
            quiz.onSound = { music.add(it) }
            extras.open(ExtraApp.quiz)
            extras.handle(ExtraApp.quiz, NavCommand.Select)
        }
        assertEquals(listOf(true), music)
        val question = quiz.quiz.question!!
        assertEquals(listOf("file:///${question.songs[question.answer].id.rawValue}"), sound.played)
        main.until(what = "the time to run") { quiz.quiz.left < MusicQuiz.time }
        main.run { quiz.tap(question.answer) }
        assertEquals(MusicQuiz.Phase.Told(right = true), quiz.quiz.phase)
        assertTrue(quiz.quiz.score > 90)
        main.run { extras.close(ExtraApp.quiz) }
        assertEquals(listOf(true, false), music)
        assertFalse(sound.playing)
        assertEquals(MusicQuiz.Phase.Ready, quiz.quiz.phase)
        assertEquals(quiz.quiz.best, extras().quiz.quiz.best)
        assertTrue(quiz.quiz.best > 90)
    }

    @Test
    fun aSongThatWillNotPlayIsPassedOver() {
        val quiz = extras().quiz
        sound.unplayable = { it.endsWith("song1") || it.endsWith("song2") }
        main.run {
            quiz.songs = { songs(6) }
            quiz.place = { "file:///${it.rawValue}" }
            quiz.press()
        }
        repeat(5) { round ->
            main.until(what = "a song that plays") { sound.playing }
            assertEquals(0, quiz.quiz.missed)
            main.run {
                quiz.tap(quiz.quiz.question!!.answer)
                sound.playing = false
                if (round == 4) sound.unplayable = { true }
                quiz.press()
            }
        }
        // With four left it still asked. With three there is nothing to choose from, and it says so.
        main.until(what = "the quiz to give up") { quiz.tooFew }
        assertEquals(MusicQuiz.Phase.Ready, quiz.quiz.phase)
    }

    @Test
    fun threeSongsAreTooFewToAskAbout() {
        val quiz = extras().quiz
        main.run {
            quiz.songs = { songs(3) }
            quiz.onSound = { throw AssertionError("The music was stopped for nothing") }
            quiz.press()
        }
        assertTrue(quiz.tooFew)
        assertTrue(sound.played.isEmpty())
    }
}
