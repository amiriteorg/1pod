import Foundation

/// A generator that gives the same numbers for the same seed, so a game can be played again in a test.
struct SeededGenerator: RandomNumberGenerator, Equatable, Sendable {
    private var state: UInt64

    init(seed: UInt64) { state = seed }

    // SplitMix64.
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

/// Brick: the wheel moves the paddle, and the ball takes the wall down. Three balls, and a new, faster
/// wall each time one is cleared. Lengths are in units of a field 100 wide.
public struct BrickGame: Equatable, Sendable {
    public static let width = 100.0
    public static let height = 62.0
    public static let columns = 10
    public static let rows = 5
    public static let brick = (width: 10.0, height: 3.6)
    /// How far down the first row of bricks starts.
    public static let wallTop = 7.0
    public static let paddle = (width: 17.0, height: 2.2, y: 56.0)
    public static let radius = 1.3
    /// How far one step of the wheel moves the paddle: across the field in a little over half a turn.
    static let stride = 6.0

    public enum Phase: Equatable, Sendable {
        /// The ball sits on the paddle. The center sends it off.
        case ready
        case running
        case paused
        case over
    }

    /// The most telling thing that happened in a step, for what is felt.
    public enum Outcome: Int, Comparable, Sendable {
        case moved, bounced, hit, cleared, lost, over

        public static func < (a: Outcome, b: Outcome) -> Bool { a.rawValue < b.rawValue }
    }

    public private(set) var phase: Phase = .ready
    /// The middle of the paddle.
    public private(set) var paddleX = width / 2
    public private(set) var ball = (x: width / 2, y: paddle.y - radius)
    private var speed = (x: 0.0, y: 0.0)
    /// Whether each brick stands, row by row from the top.
    public private(set) var wall = [Bool](repeating: true, count: columns * rows)
    public private(set) var score = 0
    public private(set) var best: Int
    public private(set) var level = 1
    /// Balls left, the one in play with them.
    public private(set) var balls = 3
    private var generator: SeededGenerator

    public init(seed: UInt64 = .random(in: 0 ... .max), best: Int = 0) {
        generator = SeededGenerator(seed: seed)
        self.best = best
    }

    public static func == (a: BrickGame, b: BrickGame) -> Bool {
        a.phase == b.phase && a.paddleX == b.paddleX && a.ball == b.ball && a.speed == b.speed && a.wall == b.wall
            && a.score == b.score && a.best == b.best && a.level == b.level && a.balls == b.balls
    }

    /// Units a second. Each wall is a little faster than the one before, up to a pace a thumb can follow.
    var pace: Double { min(78, 44 + Double(level - 1) * 5) }

    /// The center: sends the ball off, stops the game, goes on, or starts another.
    public mutating func press() {
        switch phase {
        case .ready:
            // Off to one side or the other, never straight up.
            let angle = Double.random(in: 0.3...0.6, using: &generator) * (Bool.random(using: &generator) ? 1 : -1)
            speed = (sin(angle) * pace, -cos(angle) * pace)
            phase = .running
        case .running: phase = .paused
        case .paused: phase = .running
        case .over: self = BrickGame(seed: generator.next(), best: best)
        }
    }

    public mutating func pause() {
        if phase == .running { phase = .paused }
    }

    /// The wheel. False when the paddle is at the side already, or the game is not on.
    public mutating func move(_ steps: Int) -> Bool {
        guard phase == .running || phase == .ready else { return false }
        let half = Self.paddle.width / 2
        let next = min(max(paddleX + Double(steps) * Self.stride, half), Self.width - half)
        guard next != paddleX else { return false }
        paddleX = next
        if phase == .ready { ball.x = next }
        return true
    }

    /// Moves the ball on by some seconds.
    public mutating func step(_ seconds: TimeInterval) -> Outcome {
        guard phase == .running, seconds > 0 else { return .moved }
        var told = Outcome.moved
        // A late frame is played as a short one: the ball must not jump past the paddle unseen.
        var left = min(seconds, 0.05) * pace
        // In pieces shorter than a brick is thick, so nothing is passed through.
        while left > 0, phase == .running {
            let piece = min(left, 0.6)
            left -= piece
            told = max(told, advance(piece / pace))
        }
        return told
    }

    private mutating func advance(_ seconds: TimeInterval) -> Outcome {
        let from = ball
        ball.x += speed.x * seconds
        ball.y += speed.y * seconds
        var told = Outcome.moved
        let r = Self.radius
        if ball.x < r || ball.x > Self.width - r {
            speed.x = ball.x < r ? abs(speed.x) : -abs(speed.x)
            ball.x = min(max(ball.x, r), Self.width - r)
            told = .bounced
        }
        if ball.y < r {
            speed.y = abs(speed.y)
            ball.y = r
            told = .bounced
        }
        if let index = brickIndex(x: ball.x, y: ball.y) {
            wall[index] = false
            score += (Self.rows - index / Self.columns) * 10
            best = max(best, score)
            // Which side it came to: from above or below unless it was level with the brick already.
            let top = Self.wallTop + Double(index / Self.columns) * Self.brick.height
            if from.y - r < top + Self.brick.height, from.y + r > top { speed.x = -speed.x } else { speed.y = -speed.y }
            ball = from
            if !wall.contains(true) {
                nextWall()
                return .cleared
            }
            return .hit
        }
        let reach = Self.paddle.width / 2 + r
        if speed.y > 0, from.y + r <= Self.paddle.y + 0.7, ball.y + r >= Self.paddle.y, abs(ball.x - paddleX) <= reach {
            // Where it lands on the paddle says where it goes: straight up from the middle, wide from an end.
            let angle = (ball.x - paddleX) / reach * 1.05
            speed = (sin(angle) * pace, -cos(angle) * pace)
            ball.y = Self.paddle.y - r
            return max(told, .bounced)
        }
        if ball.y - r > Self.height {
            balls -= 1
            guard balls > 0 else {
                phase = .over
                return .over
            }
            serve()
            return .lost
        }
        return told
    }

    /// The standing brick the ball touches, if any: the one nearest its middle.
    private func brickIndex(x: Double, y: Double) -> Int? {
        let r = Self.radius
        guard y - r <= Self.wallTop + Double(Self.rows) * Self.brick.height else { return nil }
        var nearest: (index: Int, distance: Double)?
        for index in wall.indices where wall[index] {
            let left = Double(index % Self.columns) * Self.brick.width
            let top = Self.wallTop + Double(index / Self.columns) * Self.brick.height
            let dx = x - min(max(x, left), left + Self.brick.width)
            let dy = y - min(max(y, top), top + Self.brick.height)
            let distance = dx * dx + dy * dy
            if distance <= r * r, distance < nearest?.distance ?? .infinity { nearest = (index, distance) }
        }
        return nearest?.index
    }

    private mutating func serve() {
        phase = .ready
        ball = (paddleX, Self.paddle.y - Self.radius)
        speed = (0, 0)
    }

    private mutating func nextWall() {
        level += 1
        wall = [Bool](repeating: true, count: Self.columns * Self.rows)
        serve()
    }
}

/// A song the quiz can ask about.
public struct QuizSong: Equatable, Sendable {
    public var id: TrackID
    public var title: String
    public var artist: String

    public init(id: TrackID, title: String, artist: String) {
        self.id = id
        self.title = title
        self.artist = artist
    }

    public init(_ track: Track) {
        self.init(id: track.id, title: track.title, artist: track.artist)
    }
}

/// Music Quiz: a few seconds of a song from the listener's own library play, and the wheel picks its
/// title out of four. Quick answers score more. Wrong titles go one by one as the time runs, and the
/// third miss ends the game.
public struct MusicQuiz: Equatable, Sendable {
    public static let choices = 4
    /// Seconds to answer in.
    public static let time: TimeInterval = 12
    public static let misses = 3

    public enum Phase: Equatable, Sendable {
        case ready
        case asking
        /// Answered, or out of time. The right title is shown until the next question.
        case told(right: Bool)
        case over
    }

    public struct Question: Equatable, Sendable {
        public var songs: [QuizSong]
        /// Which of them plays.
        public var answer: Int
        /// Titles taken away as the time runs.
        public var gone: Set<Int> = []
        /// What the listener chose, if they did.
        public var picked: Int?
        /// How far into the song it starts, as a share of its length: past the opening.
        public var start: Double
    }

    public private(set) var phase: Phase = .ready
    public private(set) var question: Question?
    public private(set) var highlight = 0
    public private(set) var left = time
    public private(set) var score = 0
    public private(set) var best: Int
    public private(set) var missed = 0
    public private(set) var asked = 0
    private var generator: SeededGenerator
    /// Songs asked about lately, which are not asked again while there are others.
    private var recent: [TrackID] = []

    public init(seed: UInt64 = .random(in: 0 ... .max), best: Int = 0) {
        generator = SeededGenerator(seed: seed)
        self.best = best
    }

    /// Songs with different titles, one of each. The quiz needs four.
    public static func askable(_ songs: [QuizSong]) -> [QuizSong] {
        var titles: Set<String> = []
        return songs.filter { song in
            let title = sortName(song.title)
            return !title.isEmpty && titles.insert(title).inserted
        }
    }

    /// Asks about another song out of what `askable` gave. After the last miss, or before the first
    /// question, a new game starts. False when there are too few songs.
    public mutating func ask(from songs: [QuizSong]) -> Bool {
        guard songs.count >= Self.choices else { return false }
        if phase == .over || phase == .ready {
            score = 0
            missed = 0
            asked = 0
        }
        let held = Set(recent)
        let fresh = songs.filter { !held.contains($0.id) }
        guard let song = (fresh.isEmpty ? songs : fresh).randomElement(using: &generator) else { return false }
        recent.append(song.id)
        if recent.count > min(60, songs.count / 2) { recent.removeFirst() }
        // The others are by the same artist where there are such, which is harder.
        let near = songs.filter { $0.id != song.id && $0.artist == song.artist }.shuffled(using: &generator).prefix(2)
        let taken = Set(near.map(\.id)).union([song.id])
        var others = Array(near)
        var rest = songs.filter { !taken.contains($0.id) }
        while others.count < Self.choices - 1, !rest.isEmpty {
            others.append(rest.remove(at: Int.random(in: rest.indices, using: &generator)))
        }
        let list = (others + [song]).shuffled(using: &generator)
        question = Question(songs: list, answer: list.firstIndex(of: song) ?? 0, start: Double.random(in: 0.15...0.6, using: &generator))
        highlight = 0
        left = Self.time
        asked += 1
        phase = .asking
        return true
    }

    /// The wheel. Titles that are gone are passed over. False when there is none further that way.
    public mutating func turn(_ steps: Int) -> Bool {
        guard phase == .asking, let question, steps != 0 else { return false }
        var place = highlight
        for _ in 0..<abs(steps) {
            var next = place + steps.signum()
            while question.gone.contains(next) { next += steps.signum() }
            guard question.songs.indices.contains(next) else { break }
            place = next
        }
        guard place != highlight else { return false }
        highlight = place
        return true
    }

    /// The center: the title under the highlight is the answer. True when it is right.
    @discardableResult
    public mutating func pick() -> Bool {
        guard phase == .asking, var question else { return false }
        question.picked = highlight
        self.question = question
        let right = highlight == question.answer
        if right {
            // A hundred at once, and ten at the last moment.
            score += 10 + Int((90 * left / Self.time).rounded())
            best = max(best, score)
        }
        tell(right: right)
        return right
    }

    /// Time passes. True when something on the screen changed that is felt: a title went, or the time is up.
    public mutating func tick(_ seconds: TimeInterval) -> Bool {
        guard phase == .asking, var question else { return false }
        left = max(0, left - seconds)
        if left == 0 {
            tell(right: false)
            return true
        }
        // One wrong title goes at half time and another at a quarter.
        let due = left < Self.time / 4 ? 2 : left < Self.time / 2 ? 1 : 0
        guard question.gone.count < due else { return false }
        let wrong = question.songs.indices.filter { $0 != question.answer && !question.gone.contains($0) }
        guard let out = wrong.randomElement(using: &generator) else { return false }
        question.gone.insert(out)
        self.question = question
        if highlight == out {
            highlight = question.songs.indices.filter { !question.gone.contains($0) }.min { abs($0 - out) < abs($1 - out) } ?? question.answer
        }
        return true
    }

    private mutating func tell(right: Bool) {
        if !right { missed += 1 }
        phase = .told(right: right)
    }

    /// After an answer was shown: true when the game goes on with another question.
    public mutating func goOn() -> Bool {
        guard case .told = phase else { return false }
        guard missed < Self.misses else {
            phase = .over
            return false
        }
        return true
    }
}

/// The best score in each game.
public struct GameScores: Codable, Equatable, Sendable {
    public var snake: Int
    public var brick: Int
    public var quiz: Int

    public init(snake: Int = 0, brick: Int = 0, quiz: Int = 0) {
        self.snake = snake
        self.brick = brick
        self.quiz = quiz
    }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        snake = try box.decodeIfPresent(Int.self, forKey: .snake) ?? 0
        brick = try box.decodeIfPresent(Int.self, forKey: .brick) ?? 0
        quiz = try box.decodeIfPresent(Int.self, forKey: .quiz) ?? 0
    }
}
