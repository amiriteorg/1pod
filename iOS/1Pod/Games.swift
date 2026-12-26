import AVFoundation
import OnePodCore
import SwiftUI

/// Tells how much time went by, once for each frame the screen draws.
final class FrameClock: NSObject {
    var onFrame: ((TimeInterval) -> Void)?
    private var link: CADisplayLink?
    private var last: TimeInterval?

    func start() {
        guard link == nil else { return }
        let link = CADisplayLink(target: self, selector: #selector(frame))
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    func stop() {
        link?.invalidate()
        link = nil
        last = nil
    }

    @objc private func frame(_ link: CADisplayLink) {
        let now = link.timestamp
        if let last { onFrame?(now - last) }
        last = now
    }
}

/// Asks the questions of Music Quiz: it finds the songs, plays a few seconds of each, and keeps the time.
/// The rules are `MusicQuiz`, in the core.
@MainActor
@Observable
final class QuizRunner {
    private(set) var quiz: MusicQuiz
    /// Set when there are too few songs on the phone to ask about.
    private(set) var tooFew = false
    private(set) var paused = false

    /// The songs to ask about, and where each is.
    @ObservationIgnored var songs: () -> [QuizSong] = { [] }
    @ObservationIgnored var place: (TrackID) -> URL? = { _ in nil }
    /// The quiz starts to play songs of its own, or is done with it.
    @ObservationIgnored var onSound: ((Bool) -> Void)?
    @ObservationIgnored var onEvent: ((ExtraFeedback) -> Void)?
    @ObservationIgnored var onBest: ((Int) -> Void)?

    @ObservationIgnored private let player = AVPlayer()
    @ObservationIgnored private var pool: [QuizSong] = []
    @ObservationIgnored private var beat: Timer?
    @ObservationIgnored private var last: TimeInterval = 0
    @ObservationIgnored private var starting: Task<Void, Never>?
    /// Whether the song asked about has been heard. The time to answer runs from then.
    @ObservationIgnored private var heard = false
    /// Seconds waited for a song to be heard, or for the next question.
    @ObservationIgnored private var waited: TimeInterval = 0

    init(best: Int) { quiz = MusicQuiz(best: best) }

    /// The center.
    func press() {
        if paused { return goOn() }
        switch quiz.phase {
        case .ready, .over:
            pool = MusicQuiz.askable(songs())
            tooFew = pool.count < MusicQuiz.choices
            guard !tooFew else { return }
            onSound?(true)
            startBeat()
            next()
        case .asking:
            let right = quiz.pick()
            waited = 0
            if right { onBest?(quiz.best) }
            onEvent?(right ? .press : .bump)
        case .told:
            afterTelling()
        }
    }

    func turn(_ steps: Int) -> ExtraFeedback {
        guard !paused, quiz.phase == .asking else { return .none }
        return quiz.turn(steps) ? .tick : .bump
    }

    /// A touch on a title: the highlight goes there, and that is the answer.
    func tap(_ index: Int) {
        guard !paused, quiz.phase == .asking, quiz.question?.gone.contains(index) == false else { return }
        while quiz.highlight != index, quiz.turn(index > quiz.highlight ? 1 : -1) {}
        press()
    }

    func pause() {
        guard quiz.phase != .ready, quiz.phase != .over, !paused else { return }
        paused = true
        starting?.cancel()
        player.pause()
        stopBeat()
    }

    /// The page is left. The best score stays; the game does not.
    func close() {
        let playing = quiz.phase != .ready
        silence()
        stopBeat()
        paused = false
        tooFew = false
        quiz = MusicQuiz(best: quiz.best)
        if playing { onSound?(false) }
    }

    private func goOn() {
        paused = false
        onSound?(true)
        startBeat()
        if quiz.phase == .asking { playQuestion() }
    }

    private func next() {
        guard quiz.ask(from: pool) else {
            // Songs that would not play were left out until too few were left.
            close()
            tooFew = true
            return
        }
        playQuestion()
    }

    private func playQuestion() {
        starting?.cancel()
        heard = false
        waited = 0
        guard let question = quiz.question, let url = place(question.songs[question.answer].id) else { return leaveOut() }
        let item = AVPlayerItem(url: url)
        player.replaceCurrentItem(with: item)
        starting = Task { [weak self, player] in
            let length = (try? await item.asset.load(.duration))?.seconds ?? 0
            guard !Task.isCancelled else { return }
            if length.isFinite, length > 0 {
                await player.seek(to: CMTime(seconds: length * question.start, preferredTimescale: 600))
            }
            guard !Task.isCancelled, self != nil else { return }
            SystemAudio.activatePlayback()
            player.play()
        }
    }

    /// The song asked about cannot be played. Another is asked about, and nothing is counted.
    private func leaveOut() {
        if let question = quiz.question { pool.removeAll { $0.id == question.songs[question.answer].id } }
        next()
    }

    private func afterTelling() {
        if quiz.goOn() {
            next()
        } else {
            silence()
            stopBeat()
        }
    }

    private func silence() {
        starting?.cancel()
        player.pause()
        player.replaceCurrentItem(with: nil)
    }

    private func startBeat() {
        stopBeat()
        last = ProcessInfo.processInfo.systemUptime
        let timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        RunLoop.main.add(timer, forMode: .common)
        beat = timer
    }

    private func stopBeat() {
        beat?.invalidate()
        beat = nil
    }

    private func tick() {
        let now = ProcessInfo.processInfo.systemUptime
        let went = now - last
        last = now
        waited += went
        switch quiz.phase {
        case .asking:
            if !heard {
                heard = player.timeControlStatus == .playing
                if !heard, waited > 4 || player.currentItem?.status == .failed { leaveOut() }
            } else if quiz.tick(went) {
                if quiz.phase == .asking {
                    onEvent?(.tick)
                } else {
                    waited = 0
                    onEvent?(.bump)
                }
            }
        case .told:
            if waited > 2 { afterTelling() }
        case .ready, .over:
            break
        }
    }
}

// MARK: Screens

/// A few words over a game that waits.
struct GamePrompt: View {
    var title: String
    var line: String
    var metrics: LCDMetrics

    var body: some View {
        let m = metrics
        VStack(spacing: 3 * m.unit) {
            Text(title)
                .font(.lcd(17 * m.unit))
            Text(line)
                .font(.lcd(11.5 * m.unit, strong: false))
                .foregroundStyle(Theme.lcdSecondary)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, 12 * m.unit)
        .padding(.vertical, 8 * m.unit)
        .background(Theme.lcdSurface)
        .overlay(Rectangle().strokeBorder(Theme.lcdInk, lineWidth: 1.5))
    }
}

struct BrickScreen: View {
    var game: BrickGame
    /// Where the paddle is drawn. It slides to where the wheel has put it.
    var paddle: Double
    var metrics: LCDMetrics
    var accent: LCDAccent

    var body: some View {
        let m = metrics
        let header = 20 * m.unit
        let scale = min((m.body.width - 8) / BrickGame.width, (m.body.height - header - 6) / BrickGame.height)
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Text("Score \(game.score)")
                    .frame(maxWidth: .infinity, alignment: .leading)
                HStack(spacing: 4 * m.unit) {
                    ForEach(0..<max(0, game.balls), id: \.self) { _ in
                        Circle().fill(Theme.lcdSecondary).frame(width: 5.5 * m.unit, height: 5.5 * m.unit)
                    }
                }
                Text("Best \(game.best)")
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .font(.lcd(11.5 * m.unit).monospacedDigit())
            .foregroundStyle(Theme.lcdSecondary)
            .padding(.horizontal, 8 * m.unit)
            .frame(height: header)
            Canvas { context, _ in
                for index in game.wall.indices where game.wall[index] {
                    let row = index / BrickGame.columns
                    let box = CGRect(
                        x: Double(index % BrickGame.columns) * BrickGame.brick.width * scale,
                        y: (BrickGame.wallTop + Double(row) * BrickGame.brick.height) * scale,
                        width: BrickGame.brick.width * scale,
                        height: BrickGame.brick.height * scale
                    ).insetBy(dx: 0.75, dy: 0.75)
                    // The rows that score more are darker.
                    context.fill(Path(box), with: .color(Theme.selection(accent).opacity(1 - Double(row) * 0.15)))
                }
                let bar = CGRect(x: (paddle - BrickGame.paddle.width / 2) * scale, y: BrickGame.paddle.y * scale, width: BrickGame.paddle.width * scale, height: BrickGame.paddle.height * scale)
                context.fill(Path(roundedRect: bar, cornerRadius: bar.height / 2), with: .color(Theme.lcdInk))
                // The ball waits on the paddle, so it slides with it.
                let x = game.phase == .ready ? paddle : game.ball.x
                let ball = CGRect(x: (x - BrickGame.radius) * scale, y: (game.ball.y - BrickGame.radius) * scale, width: BrickGame.radius * 2 * scale, height: BrickGame.radius * 2 * scale)
                context.fill(Path(ellipseIn: ball), with: .color(Theme.lcdInk))
            }
            .frame(width: BrickGame.width * scale, height: BrickGame.height * scale)
            .background(Theme.lcdTitle.opacity(0.35))
            .clipped()
            .overlay(Rectangle().strokeBorder(Theme.lcdSecondary, lineWidth: 1).padding(-1))
            .overlay {
                Group {
                    switch game.phase {
                    case .running: EmptyView()
                    case .paused: GamePrompt(title: "Paused", line: "Center to go on", metrics: m)
                    case .over: GamePrompt(title: "Game over", line: "Center to play again", metrics: m)
                    case .ready:
                        GamePrompt(title: game.level > 1 ? "Wall \(game.level)" : "Brick", line: "Center to send the ball off", metrics: m)
                    }
                }
                // Between the wall and the paddle, so neither is covered.
                .offset(y: BrickGame.height * scale * 0.09)
            }
            Spacer(minLength: 0)
        }
        .frame(width: m.body.width, height: m.body.height)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Brick. Score \(game.score). \(game.balls) balls left. \(status)")
    }

    private var status: String {
        switch game.phase {
        case .ready: return "Press the center to send the ball off."
        case .running: return "Running."
        case .paused: return "Paused."
        case .over: return "Game over."
        }
    }
}

struct QuizScreen: View {
    var runner: QuizRunner
    var metrics: LCDMetrics
    var accent: LCDAccent

    var body: some View {
        let m = metrics
        let quiz = runner.quiz
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Text("Score \(quiz.score)")
                    .frame(maxWidth: .infinity, alignment: .leading)
                HStack(spacing: 4 * m.unit) {
                    ForEach(0..<MusicQuiz.misses, id: \.self) { miss in
                        Text("✕").opacity(miss < quiz.missed ? 1 : 0.22)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(quiz.missed) of \(MusicQuiz.misses) misses")
                Text("Best \(quiz.best)")
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .font(.lcd(11.5 * m.unit).monospacedDigit())
            .foregroundStyle(Theme.lcdSecondary)
            .padding(.horizontal, 10 * m.unit)
            .frame(height: 20 * m.unit)
            if let question = quiz.question, quiz.phase != .ready, quiz.phase != .over {
                Rectangle()
                    .fill(Theme.lcdTitle)
                    .overlay(alignment: .leading) {
                        Rectangle()
                            .fill(Theme.selection(accent))
                            .frame(width: (m.body.width - 20 * m.unit) * quiz.left / MusicQuiz.time)
                    }
                    .overlay(Rectangle().strokeBorder(Theme.lcdRule, lineWidth: 1))
                    .frame(width: m.body.width - 20 * m.unit, height: 9 * m.unit)
                    .accessibilityHidden(true)
                Text(line(quiz))
                    .font(.lcd(14 * m.unit))
                    .frame(maxHeight: .infinity)
                VStack(spacing: 0) {
                    ForEach(Array(question.songs.enumerated()), id: \.offset) { index, song in
                        Button { runner.tap(index) } label: {
                            LCDRowView(row: LCDRow(title: song.title, hint: hint(index, question)), selected: selected(index, quiz, question), accent: accent, metrics: m)
                                .opacity(question.gone.contains(index) ? 0.18 : 1)
                        }
                        .buttonStyle(LCDButton())
                        .accessibilityHidden(question.gone.contains(index))
                        .frame(height: m.row)
                    }
                }
                .padding(.bottom, 6 * m.unit)
            } else {
                Spacer()
                GamePrompt(title: quiz.phase == .over ? "\(quiz.score) points" : "Music Quiz", line: invitation(quiz), metrics: m)
                Spacer()
            }
        }
        .overlay {
            if runner.paused { GamePrompt(title: "Paused", line: "Center to go on", metrics: m) }
        }
        .frame(width: m.body.width, height: m.body.height)
    }

    private func line(_ quiz: MusicQuiz) -> String {
        guard case .told(let right) = quiz.phase else { return "Which song is this?" }
        if right { return "That's it!" }
        return quiz.question?.picked == nil ? "Time's up" : "No, it was this one"
    }

    private func invitation(_ quiz: MusicQuiz) -> String {
        if runner.tooFew { return "It takes four songs on this iPhone.\nAdd some under Import." }
        guard quiz.phase == .over else { return "Name the song from a few seconds of it.\nCenter to start" }
        return quiz.score > 0 && quiz.score == quiz.best ? "Your best so far.\nCenter to play again" : "Center to play again"
    }

    private func hint(_ index: Int, _ question: MusicQuiz.Question) -> String {
        guard case .told = runner.quiz.phase else { return "" }
        if index == question.answer { return "✓" }
        return index == question.picked ? "✕" : ""
    }

    /// While it is asked the wheel's title is lit, and once it is told, the right one.
    private func selected(_ index: Int, _ quiz: MusicQuiz, _ question: MusicQuiz.Question) -> Bool {
        if case .told = quiz.phase { return index == question.answer }
        return index == quiz.highlight
    }
}
