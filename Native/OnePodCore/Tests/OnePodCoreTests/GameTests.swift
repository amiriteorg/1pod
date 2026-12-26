import XCTest
@testable import OnePodCore

final class GameTests: XCTestCase {
    // MARK: Brick

    /// Plays with a paddle that follows the ball, for some seconds of play.
    private func play(_ game: inout BrickGame, seconds: Double, follow: Bool = true, check: (BrickGame, BrickGame.Outcome) -> Void = { _, _ in }) {
        var time = 0.0
        while time < seconds, game.phase != .over {
            if game.phase == .ready { game.press() }
            if follow {
                let away = game.ball.x - game.paddleX
                if abs(away) > 4 { _ = game.move(away > 0 ? 1 : -1) }
            }
            let told = game.step(1.0 / 60)
            check(game, told)
            time += 1.0 / 60
        }
    }

    func testTheBallStaysInTheFieldAndTakesTheWallDown() {
        for seed in 1...8 as ClosedRange<UInt64> {
            var game = BrickGame(seed: seed)
            var standing = game.wall.count
            play(&game, seconds: 60) { game, told in
                XCTAssertTrue((0...BrickGame.width).contains(game.ball.x) && game.ball.y >= 0 && game.ball.y < BrickGame.height + 5, "\(game.ball)")
                let now = game.wall.filter { $0 }.count
                if told != .cleared { XCTAssertLessThanOrEqual(standing - now, 2, "no more than a step can reach") }
                standing = now
            }
            XCTAssertGreaterThan(game.score, 200, "seed \(seed)")
            XCTAssertEqual(game.best, game.score)
        }
    }

    func testAClearedWallComesBackFaster() {
        var game = BrickGame(seed: 5)
        var cleared = false
        play(&game, seconds: 900) { _, told in cleared = cleared || told == .cleared }
        XCTAssertTrue(cleared)
        XCTAssertGreaterThan(game.level, 1)
        XCTAssertGreaterThan(game.pace, BrickGame(seed: 5).pace)
    }

    func testThreeBallsAndTheGameIsOver() {
        var game = BrickGame(seed: 3, best: 40_000)
        while game.move(1) {}
        XCTAssertEqual(game.paddleX, BrickGame.width - BrickGame.paddle.width / 2)
        XCTAssertFalse(game.move(3), "at the side already")
        var lost = 0
        for _ in 0..<60 * 600 where game.phase != .over {
            if game.phase == .ready { game.press() }
            // The paddle keeps out of the way.
            _ = game.move(game.ball.x > BrickGame.width / 2 ? -1 : 1)
            let told = game.step(1.0 / 60)
            if told == .lost || told == .over { lost += 1 }
        }
        XCTAssertEqual(game.phase, .over)
        XCTAssertEqual(lost, 3)
        XCTAssertEqual(game.balls, 0)
        XCTAssertEqual(game.best, 40_000, "the best score stays")
        XCTAssertFalse(game.move(1))
        game.press()
        XCTAssertEqual(game.phase, .ready)
        XCTAssertEqual(game.balls, 3)
        XCTAssertEqual(game.score, 0)
        XCTAssertEqual(game.best, 40_000)
    }

    func testTheBallWaitsOnThePaddleAndAPauseHoldsIt() {
        var game = BrickGame(seed: 9)
        XCTAssertEqual(game.step(1), .moved)
        XCTAssertTrue(game.move(-2))
        XCTAssertEqual(game.ball.x, game.paddleX)
        game.press()
        _ = game.step(0.02)
        game.pause()
        let held = game
        XCTAssertEqual(game.step(1), .moved)
        XCTAssertEqual(game, held)
        XCTAssertFalse(game.move(1), "nothing moves while it is stopped")
        game.press()
        _ = game.step(0.02)
        XCTAssertNotEqual(game.ball.y, held.ball.y)
    }

    func testALateFrameDoesNotThrowTheBall() {
        var game = BrickGame(seed: 2)
        game.press()
        let before = game.ball.y
        _ = game.step(30)
        XCTAssertLessThan(before - game.ball.y, 5)
    }

    // MARK: Music Quiz

    private func songs(_ count: Int, artists: Int = 3) -> [QuizSong] {
        (0..<count).map { QuizSong(id: TrackID(rawValue: "q\($0)")!, title: "Song \($0)", artist: "Artist \($0 % artists)") }
    }

    func testAQuestionHasFourTitlesAndOneOfThemPlays() throws {
        var quiz = MusicQuiz(seed: 1)
        let list = songs(30)
        for _ in 0..<50 {
            XCTAssertTrue(quiz.ask(from: list))
            let question = try XCTUnwrap(quiz.question)
            XCTAssertEqual(question.songs.count, 4)
            XCTAssertEqual(Set(question.songs.map(\.id)).count, 4)
            XCTAssertTrue(question.songs.indices.contains(question.answer))
            XCTAssertTrue((0.15...0.6).contains(question.start))
            // Two of the others are by the same artist, as there are enough of them.
            let artist = question.songs[question.answer].artist
            XCTAssertGreaterThanOrEqual(question.songs.filter { $0.artist == artist }.count, 3)
        }
    }

    func testSongsAreNotAskedAgainSoon() throws {
        var quiz = MusicQuiz(seed: 7)
        let list = songs(20)
        var heard: [TrackID] = []
        for _ in 0..<40 {
            XCTAssertTrue(quiz.ask(from: list))
            let question = try XCTUnwrap(quiz.question)
            let id = question.songs[question.answer].id
            XCTAssertFalse(heard.suffix(9).contains(id))
            heard.append(id)
        }
    }

    func testTooFewSongsAndSongsOfOneName() {
        var quiz = MusicQuiz(seed: 1)
        XCTAssertFalse(quiz.ask(from: songs(3)))
        XCTAssertEqual(quiz.phase, .ready)
        // Two recordings of one song could both be right, so only one of them is in the quiz.
        let twice = songs(4) + [QuizSong(id: TrackID(rawValue: "again")!, title: "song 0", artist: "Other"), QuizSong(id: TrackID(rawValue: "none")!, title: " ", artist: "Other")]
        XCTAssertEqual(MusicQuiz.askable(twice).map(\.id.rawValue), ["q0", "q1", "q2", "q3"])
    }

    func testQuickAnswersScoreMoreAndThreeMissesEndTheGame() throws {
        var quiz = MusicQuiz(seed: 4)
        let list = songs(12)
        func aim(right: Bool) {
            guard let question = quiz.question else { return }
            let to = right ? question.answer : question.songs.indices.first { $0 != question.answer && !question.gone.contains($0) }!
            while quiz.highlight != to { XCTAssertTrue(quiz.turn(to > quiz.highlight ? 1 : -1)) }
        }
        XCTAssertTrue(quiz.ask(from: list))
        aim(right: true)
        XCTAssertTrue(quiz.pick())
        XCTAssertEqual(quiz.score, 100)
        XCTAssertEqual(quiz.phase, .told(right: true))
        XCTAssertFalse(quiz.pick(), "answered once")
        XCTAssertTrue(quiz.goOn())

        XCTAssertTrue(quiz.ask(from: list))
        _ = quiz.tick(MusicQuiz.time / 2 - 0.01)
        aim(right: true)
        XCTAssertTrue(quiz.pick())
        XCTAssertEqual(quiz.score, 155)
        for miss in 1...3 {
            XCTAssertTrue(quiz.goOn())
            XCTAssertTrue(quiz.ask(from: list))
            aim(right: false)
            XCTAssertFalse(quiz.pick())
            XCTAssertEqual(quiz.missed, miss)
        }
        XCTAssertFalse(quiz.goOn())
        XCTAssertEqual(quiz.phase, .over)
        XCTAssertEqual(quiz.best, 155)
        XCTAssertTrue(quiz.ask(from: list))
        XCTAssertEqual(quiz.score, 0)
        XCTAssertEqual(quiz.missed, 0)
        XCTAssertEqual(quiz.best, 155)
    }

    func testWrongTitlesGoAsTheTimeRunsAndThenItIsUp() throws {
        for seed in 1...30 as ClosedRange<UInt64> {
            var quiz = MusicQuiz(seed: seed)
            XCTAssertTrue(quiz.ask(from: songs(12)))
            var time = 0.0
            var told = 0
            while quiz.phase == .asking {
                if quiz.tick(0.1) { told += 1 }
                time += 0.1
                let question = try XCTUnwrap(quiz.question)
                XCTAssertFalse(question.gone.contains(question.answer))
                XCTAssertFalse(question.gone.contains(quiz.highlight), "the highlight is never on a title that went")
            }
            XCTAssertEqual(time, MusicQuiz.time, accuracy: 0.15)
            XCTAssertEqual(told, 3, "two titles, and the end")
            XCTAssertEqual(quiz.question?.gone.count, 2)
            XCTAssertEqual(quiz.phase, .told(right: false))
            XCTAssertNil(quiz.question?.picked)
        }
    }

    func testBestScoresAreReadBack() throws {
        let scores = GameScores(snake: 4, brick: 900, quiz: 310)
        XCTAssertEqual(try JSONDecoder().decode(GameScores.self, from: JSONEncoder().encode(scores)), scores)
        XCTAssertEqual(try JSONDecoder().decode(GameScores.self, from: Data(#"{"snake":7}"#.utf8)), GameScores(snake: 7))
    }
}
