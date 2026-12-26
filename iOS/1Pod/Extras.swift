import AVFoundation
import CoreImage
import OnePodCore
import SwiftUI
import UIKit

/// What an Extras app wants felt after it handles a wheel command.
enum ExtraFeedback: Equatable {
    case none
    case tick
    case press
    case bump
    case shutter
}

/// State for the programs under Extras. They take the wheel while their page is open.
/// Nothing here leaves the device: frames come from the camera and photos go to Application Support.
@MainActor
@Observable
final class Extras {
    let camera = CameraFeed()
    private(set) var photos: [URL] = []
    private(set) var photoIndex = 0
    private(set) var deleteArmed = false
    private(set) var snake: SnakeGame
    private(set) var brick: BrickGame
    /// Where Brick's paddle is drawn, on its way to where the wheel put it.
    private(set) var paddle = BrickGame.width / 2
    let quiz: QuizRunner
    private(set) var stopwatch = Stopwatch()
    private(set) var shutterCount = 0

    @ObservationIgnored private let directory: URL
    @ObservationIgnored private let scoresFile: URL
    @ObservationIgnored private var scores = GameScores()
    @ObservationIgnored private let frames = FrameClock()
    @ObservationIgnored private var gameTimer: Timer?
    @ObservationIgnored private var turnDebt = 0
    @ObservationIgnored var onGameEvent: ((ExtraFeedback) -> Void)?

    init(root: URL) {
        directory = root.appendingPathComponent("Photos", isDirectory: true)
        scoresFile = root.appendingPathComponent("scores.json")
        if let data = try? Data(contentsOf: scoresFile), let saved = try? JSONDecoder().decode(GameScores.self, from: data) { scores = saved }
        snake = SnakeGame(best: scores.snake)
        brick = BrickGame(best: scores.brick)
        quiz = QuizRunner(best: scores.quiz)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        reloadPhotos()
        frames.onFrame = { [weak self] seconds in
            MainActor.assumeIsolated { self?.advanceBrick(seconds) }
        }
        quiz.onEvent = { [weak self] feedback in self?.onGameEvent?(feedback) }
        quiz.onBest = { [weak self] best in self?.keep { $0.quiz = best } }
    }

    private func keep(_ change: (inout GameScores) -> Void) {
        let before = scores
        change(&scores)
        guard scores != before, let data = try? JSONEncoder().encode(scores) else { return }
        try? data.write(to: scoresFile, options: .atomic)
    }

    func open(_ app: ExtraApp) {
        switch app {
        case .camera:
            camera.start()
        case .photos:
            reloadPhotos()
            photoIndex = max(0, photos.count - 1)
            deleteArmed = false
        case .clock:
            break
        case .snake:
            if snake.phase == .over { snake = SnakeGame(best: snake.best) }
        case .brick:
            if brick.phase == .over { brick.press() }
            frames.start()
        case .quiz:
            break
        }
    }

    func close(_ app: ExtraApp) {
        switch app {
        case .camera:
            camera.stop()
        case .snake:
            pause()
            stopGame()
        case .brick:
            pause()
            frames.stop()
        case .quiz:
            quiz.close()
        case .photos, .clock:
            break
        }
    }

    /// The player is not on screen any more. A game that is running waits.
    func pause() {
        if snake.phase == .running {
            snake.phase = .paused
            stopGame()
        }
        brick.pause()
        keep { $0.brick = brick.best }
        quiz.pause()
    }

    /// Returns nil for commands the app leaves to the player, such as MENU and play or pause.
    func handle(_ app: ExtraApp, _ command: NavCommand) -> ExtraFeedback? {
        switch (app, command) {
        case (.camera, .select):
            guard let url = camera.capture(into: directory) else { return .bump }
            photos.append(url)
            shutterCount += 1
            return .shutter
        case (.camera, .wheel(let steps)):
            return camera.zoom(by: steps) ? .tick : ExtraFeedback.none
        case (.camera, .previous), (.camera, .next):
            camera.flip()
            return .press

        case (.photos, .wheel(let steps)):
            return browsePhotos(by: steps)
        case (.photos, .previous):
            return browsePhotos(by: -1)
        case (.photos, .next):
            return browsePhotos(by: 1)
        case (.photos, .select):
            guard photos.indices.contains(photoIndex) else { return ExtraFeedback.none }
            if deleteArmed {
                try? FileManager.default.removeItem(at: photos[photoIndex])
                reloadPhotos()
                photoIndex = min(photoIndex, max(0, photos.count - 1))
                deleteArmed = false
            } else {
                deleteArmed = true
            }
            return .press

        case (.clock, .select):
            stopwatch.toggle()
            return .press
        case (.clock, .next), (.clock, .previous):
            stopwatch.reset()
            return .press
        case (.snake, .select):
            switch snake.phase {
            case .ready, .paused:
                snake.phase = .running
                startGame()
            case .running:
                snake.phase = .paused
                stopGame()
            case .over:
                snake = SnakeGame(best: snake.best)
            }
            return .press
        case (.snake, .previous):
            snake.turn(-1)
            return .tick
        case (.snake, .next):
            snake.turn(1)
            return .tick
        case (.snake, .wheel(let steps)):
            // Two detents make a quarter turn, so a resting thumb does not steer.
            turnDebt += steps
            guard abs(turnDebt) >= 2 else { return ExtraFeedback.none }
            snake.turn(turnDebt > 0 ? 1 : -1)
            turnDebt = 0
            return .tick

        case (.brick, .select):
            brick.press()
            return .press
        case (.brick, .wheel(let steps)):
            return brick.move(steps) ? .tick : ExtraFeedback.none
        case (.brick, .previous):
            return brick.move(-1) ? .tick : ExtraFeedback.none
        case (.brick, .next):
            return brick.move(1) ? .tick : ExtraFeedback.none

        // The quiz plays songs of its own, so play and pause are for them.
        case (.quiz, .select), (.quiz, .playPause):
            quiz.press()
            return ExtraFeedback.none
        case (.quiz, .wheel(let steps)):
            return quiz.turn(steps)
        case (.quiz, .previous):
            return quiz.turn(-1)
        case (.quiz, .next):
            return quiz.turn(1)

        default:
            return nil
        }
    }

    private func browsePhotos(by delta: Int) -> ExtraFeedback {
        deleteArmed = false
        guard !photos.isEmpty else { return .none }
        let next = min(max(photoIndex + delta, 0), photos.count - 1)
        guard next != photoIndex else { return .bump }
        photoIndex = next
        return .tick
    }

    private func reloadPhotos() {
        let found = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        photos = found.filter { $0.pathExtension == "jpg" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    private func startGame() {
        stopGame()
        let timer = Timer(timeInterval: snake.interval, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.advanceGame() }
        }
        RunLoop.main.add(timer, forMode: .common)
        gameTimer = timer
    }

    private func stopGame() {
        gameTimer?.invalidate()
        gameTimer = nil
        turnDebt = 0
    }

    private func advanceGame() {
        let before = snake.interval
        switch snake.step() {
        case .ate:
            onGameEvent?(.press)
            if snake.interval != before { startGame() }
        case .died:
            stopGame()
            keep { $0.snake = snake.best }
            onGameEvent?(.bump)
        case .moved:
            break
        }
    }

    private func advanceBrick(_ seconds: TimeInterval) {
        // Most of the way in a twentieth of a second, so a step of the wheel is not seen as a jump.
        let away = brick.paddleX - paddle
        if away != 0 { paddle = abs(away) < 0.05 ? brick.paddleX : paddle + away * (1 - exp(-seconds * 45)) }
        guard brick.phase == .running else { return }
        switch brick.step(seconds) {
        case .moved, .bounced: break
        case .hit: onGameEvent?(.tick)
        case .cleared: onGameEvent?(.shutter)
        case .lost: onGameEvent?(.bump)
        case .over:
            onGameEvent?(.bump)
            keep { $0.brick = brick.best }
        }
    }
}

// MARK: Camera

/// A plain VGA feed from the wide camera. Frames arrive as images for the LCD, and a
/// shutter press writes the frame on screen as a JPEG. No microphone, so music keeps playing.
@Observable
final class CameraFeed: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    enum Status: Equatable {
        case idle
        case starting
        case running
        case denied
        case unavailable
    }

    private(set) var status: Status = .idle
    private(set) var frame: CGImage?
    private(set) var zoom: CGFloat = 1
    private(set) var front = false

    @ObservationIgnored private let session = AVCaptureSession()
    @ObservationIgnored private let queue = DispatchQueue(label: "app.1pod.player.camera")
    @ObservationIgnored private let renderer = CIContext(options: [.cacheIntermediates: false])
    @ObservationIgnored private var device: AVCaptureDevice?
    @ObservationIgnored private var wanted = false

    func start() {
        wanted = true
        zoom = 1
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            configure()
        case .notDetermined:
            status = .starting
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async {
                    guard let self, self.wanted else { return }
                    if granted { self.configure() } else { self.status = .denied }
                }
            }
        default:
            status = .denied
        }
    }

    func stop() {
        wanted = false
        status = .idle
        frame = nil
        queue.async { [session] in
            if session.isRunning { session.stopRunning() }
        }
    }

    func flip() {
        guard status == .running else { return }
        front.toggle()
        zoom = 1
        configure()
    }

    /// Returns false at either end of the zoom range.
    func zoom(by steps: Int) -> Bool {
        guard status == .running, let device else { return false }
        let ceiling = min(6, device.activeFormat.videoMaxZoomFactor)
        let next = min(max(zoom + CGFloat(steps) * 0.25, 1), ceiling)
        guard next != zoom else { return false }
        zoom = next
        queue.async {
            guard (try? device.lockForConfiguration()) != nil else { return }
            device.videoZoomFactor = next
            device.unlockForConfiguration()
        }
        return true
    }

    func capture(into directory: URL) -> URL? {
        guard status == .running, let frame else { return nil }
        guard let data = UIImage(cgImage: frame).jpegData(compressionQuality: 0.9) else { return nil }
        let stamp = Int(Date().timeIntervalSince1970 * 1000)
        let url = directory.appendingPathComponent("IMG-\(stamp).jpg")
        do {
            try data.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    private func configure() {
        let position: AVCaptureDevice.Position = front ? .front : .back
        guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: position)
            ?? AVCaptureDevice.default(for: .video)
        else {
            status = .unavailable
            return
        }
        status = .starting
        let mirrored = front
        queue.async { [weak self] in
            guard let self else { return }
            let session = self.session
            session.beginConfiguration()
            session.inputs.forEach { session.removeInput($0) }
            session.outputs.forEach { session.removeOutput($0) }
            if session.canSetSessionPreset(.vga640x480) { session.sessionPreset = .vga640x480 }
            guard let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input) else {
                session.commitConfiguration()
                DispatchQueue.main.async { self.status = .unavailable }
                return
            }
            session.addInput(input)
            let output = AVCaptureVideoDataOutput()
            output.alwaysDiscardsLateVideoFrames = true
            output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
            output.setSampleBufferDelegate(self, queue: self.queue)
            if session.canAddOutput(output) { session.addOutput(output) }
            if let connection = output.connection(with: .video) {
                if connection.isVideoRotationAngleSupported(90) { connection.videoRotationAngle = 90 }
                if connection.isVideoMirroringSupported {
                    connection.automaticallyAdjustsVideoMirroring = false
                    connection.isVideoMirrored = mirrored
                }
            }
            session.commitConfiguration()
            if !session.isRunning { session.startRunning() }
            // The camera keeps the zoom it was left at. The finder starts at 1×, so it does as well.
            if (try? device.lockForConfiguration()) != nil {
                device.videoZoomFactor = 1
                device.unlockForConfiguration()
            }
            DispatchQueue.main.async {
                guard self.wanted else { return }
                self.device = device
                self.status = .running
            }
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let pixels = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let image = CIImage(cvPixelBuffer: pixels)
        guard let rendered = renderer.createCGImage(image, from: image.extent) else { return }
        DispatchQueue.main.async { [weak self] in
            guard let self, self.wanted else { return }
            self.frame = rendered
        }
    }
}

// MARK: Clock

struct Stopwatch: Equatable {
    private(set) var banked: TimeInterval = 0
    private(set) var startedAt: Date?

    var running: Bool { startedAt != nil }

    func elapsed(at now: Date) -> TimeInterval {
        banked + (startedAt.map { now.timeIntervalSince($0) } ?? 0)
    }

    mutating func toggle() {
        if let startedAt {
            banked += Date().timeIntervalSince(startedAt)
            self.startedAt = nil
        } else {
            startedAt = Date()
        }
    }

    mutating func reset() {
        banked = 0
        startedAt = nil
    }
}

// MARK: Snake

/// A snake on a two-tone grid. Left and right turn it a quarter from where it is heading.
struct SnakeGame: Equatable {
    static let columns = 21
    static let rows = 13

    enum Phase: Equatable {
        case ready
        case running
        case paused
        case over
    }

    enum Outcome: Equatable {
        case moved
        case ate
        case died
    }

    struct Cell: Equatable, Hashable {
        var x: Int
        var y: Int
    }

    private(set) var body: [Cell]
    private(set) var heading = Cell(x: 1, y: 0)
    private(set) var food: Cell
    private(set) var score = 0
    private(set) var best = 0
    var phase: Phase = .ready
    private var turned = false
    /// A turn asked for after this move's turn. It is taken on the next move instead of being lost.
    private var queued = 0
    private var seed: UInt64

    init(seed: UInt64 = UInt64(Date().timeIntervalSince1970 * 1000), best: Int = 0) {
        let row = Self.rows / 2
        body = [Cell(x: 6, y: row), Cell(x: 5, y: row), Cell(x: 4, y: row)]
        food = Cell(x: 14, y: row)
        self.seed = seed | 1
        self.best = best
    }

    /// Seconds per move. It tightens every five points and stops at a pace a thumb on a wheel can keep.
    var interval: TimeInterval {
        max(0.11, 0.22 - Double(score / 5) * 0.01)
    }

    /// One quarter turn per move, so two quick presses cannot fold the snake onto itself.
    /// A second turn inside the same move waits for the next one, which is how a U-turn is made.
    mutating func turn(_ direction: Int) {
        guard phase == .running, direction != 0 else { return }
        guard !turned else {
            queued = direction
            return
        }
        heading = direction > 0 ? Cell(x: -heading.y, y: heading.x) : Cell(x: heading.y, y: -heading.x)
        turned = true
    }

    mutating func step() -> Outcome {
        guard phase == .running, let head = body.first else { return .moved }
        turned = false
        let next = Cell(x: head.x + heading.x, y: head.y + heading.y)
        let outside = next.x < 0 || next.y < 0 || next.x >= Self.columns || next.y >= Self.rows
        if outside || body.dropLast().contains(next) {
            phase = .over
            best = max(best, score)
            queued = 0
            return .died
        }
        body.insert(next, at: 0)
        var outcome = Outcome.moved
        if next == food {
            score += 1
            placeFood()
            outcome = .ate
        } else {
            body.removeLast()
        }
        if queued != 0 {
            let direction = queued
            queued = 0
            turn(direction)
        }
        return outcome
    }

    private mutating func placeFood() {
        let taken = Set(body)
        let open = (0..<Self.rows).flatMap { y in (0..<Self.columns).map { Cell(x: $0, y: y) } }.filter { !taken.contains($0) }
        guard !open.isEmpty else { return }
        seed = seed &* 6364136223846793005 &+ 1442695040888963407
        food = open[Int((seed >> 33) % UInt64(open.count))]
    }
}

// MARK: Screens

struct ExtraScreen: View {
    @Bindable var model: AppModel
    var app: ExtraApp
    var metrics: LCDMetrics

    var body: some View {
        switch app {
        case .camera: CameraScreen(extras: model.extras, metrics: metrics, accent: model.navigation.settings.lcd)
        case .photos: PhotosScreen(extras: model.extras, metrics: metrics)
        case .clock: ClockScreen(extras: model.extras, sleep: model.sleep, metrics: metrics, accent: model.navigation.settings.lcd)
        case .snake: SnakeScreen(game: model.extras.snake, metrics: metrics, accent: model.navigation.settings.lcd)
        case .brick: BrickScreen(game: model.extras.brick, paddle: model.extras.paddle, metrics: metrics, accent: model.navigation.settings.lcd)
        case .quiz: QuizScreen(runner: model.extras.quiz, metrics: metrics, accent: model.navigation.settings.lcd)
        }
    }
}

private struct CameraScreen: View {
    var extras: Extras
    var metrics: LCDMetrics
    var accent: LCDAccent
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var flash = 0.0

    var body: some View {
        let m = metrics
        ZStack {
            Color.black
            if let frame = extras.camera.frame {
                Image(decorative: frame, scale: 1)
                    .resizable()
                    .interpolation(.none)
                    .aspectRatio(contentMode: .fill)
                    .frame(width: m.body.width, height: m.body.height)
                    .clipped()
                    .layerEffect(
                        ShaderLibrary.sensorRaw(
                            .float2(m.body.width, m.body.height),
                            .float(240),
                            .float(Float(extras.shutterCount % 97))
                        ),
                        maxSampleOffset: .zero
                    )
                    .accessibilityLabel("Viewfinder")
                finder(m)
            } else {
                Text(message)
                    .font(.lcd(14 * m.unit, strong: false))
                    .foregroundStyle(Color.white.opacity(0.85))
                    .multilineTextAlignment(.center)
                    .padding(18 * m.unit)
            }
            Color.white.opacity(flash).allowsHitTesting(false)
        }
        .frame(width: m.body.width, height: m.body.height)
        .onChange(of: extras.shutterCount) { _, _ in
            guard !reduceMotion else { return }
            flash = 0.95
            withAnimation(.easeOut(duration: 0.32)) { flash = 0 }
        }
    }

    private var message: String {
        switch extras.camera.status {
        case .denied: return "Camera access is off.\nAllow it for 1Pod in Settings."
        case .unavailable: return "No camera on this device."
        case .idle, .starting, .running: return "Starting camera…"
        }
    }

    private func finder(_ m: LCDMetrics) -> some View {
        VStack {
            Spacer()
            HStack(alignment: .bottom) {
                Text(String(format: "%.1f×", Double(extras.camera.zoom)))
                Spacer()
                Text(extras.camera.front ? "FRONT" : "VGA")
                Spacer()
                Text("\(extras.photos.count)")
            }
            .font(.system(size: 11 * m.unit, weight: .bold, design: .monospaced))
            .foregroundStyle(Color.white)
            .shadow(color: .black.opacity(0.8), radius: 1, x: 0, y: 1)
            .padding(8 * m.unit)
        }
        .overlay {
            FinderMarks()
                .stroke(Color.white.opacity(0.85), lineWidth: 1.5)
                .frame(width: m.body.height * 0.42, height: m.body.height * 0.42)
        }
    }
}

private struct FinderMarks: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let arm = rect.width * 0.22
        for (x, y, dx, dy) in [
            (rect.minX, rect.minY, 1.0, 1.0), (rect.maxX, rect.minY, -1.0, 1.0),
            (rect.minX, rect.maxY, 1.0, -1.0), (rect.maxX, rect.maxY, -1.0, -1.0),
        ] {
            path.move(to: CGPoint(x: x + dx * arm, y: y))
            path.addLine(to: CGPoint(x: x, y: y))
            path.addLine(to: CGPoint(x: x, y: y + dy * arm))
        }
        return path
    }
}

private struct PhotosScreen: View {
    var extras: Extras
    var metrics: LCDMetrics

    var body: some View {
        let m = metrics
        ZStack {
            Color.black
            if extras.photos.indices.contains(extras.photoIndex),
               let image = UIImage(contentsOfFile: extras.photos[extras.photoIndex].path) {
                Image(uiImage: image)
                    .resizable()
                    .interpolation(.medium)
                    .aspectRatio(contentMode: .fit)
                    .frame(width: m.body.width, height: m.body.height)
                    .accessibilityLabel("Photo \(extras.photoIndex + 1) of \(extras.photos.count)")
                VStack {
                    Spacer()
                    HStack {
                        Text(extras.deleteArmed ? "Press again to delete" : "\(extras.photoIndex + 1) / \(extras.photos.count)")
                        Spacer()
                    }
                    .font(.system(size: 11 * m.unit, weight: .bold, design: .monospaced))
                    .foregroundStyle(Color.white)
                    .shadow(color: .black.opacity(0.8), radius: 1, x: 0, y: 1)
                    .padding(8 * m.unit)
                }
            } else {
                Text("No photos yet.\nOpen Camera and press the center.")
                    .font(.lcd(14 * m.unit, strong: false))
                    .foregroundStyle(Color.white.opacity(0.85))
                    .multilineTextAlignment(.center)
                    .padding(18 * m.unit)
            }
        }
        .frame(width: m.body.width, height: m.body.height)
    }
}

private struct ClockScreen: View {
    var extras: Extras
    var sleep: SleepTimer
    var metrics: LCDMetrics
    var accent: LCDAccent

    var body: some View {
        let m = metrics
        TimelineView(.periodic(from: .now, by: extras.stopwatch.running ? 0.1 : 0.5)) { timeline in
            let now = timeline.date
            let parts = Calendar.current.dateComponents([.hour, .minute, .second], from: now)
            let blink = (parts.second ?? 0) % 2 == 0
            VStack(spacing: 4 * m.unit) {
                Spacer(minLength: 0)
                HStack(alignment: .firstTextBaseline, spacing: 0) {
                    Text(String(format: "%02d", parts.hour ?? 0))
                    Text(":").opacity(blink ? 1 : 0.25)
                    Text(String(format: "%02d", parts.minute ?? 0))
                    Text(String(format: "%02d", parts.second ?? 0))
                        .font(.lcd(22 * m.unit).monospacedDigit())
                        .foregroundStyle(Theme.lcdSecondary)
                        .padding(.leading, 6 * m.unit)
                }
                .font(.lcd(64 * m.unit).monospacedDigit())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(now.formatted(date: .omitted, time: .standard))
                Text(now.formatted(.dateTime.weekday(.wide).day().month(.wide)))
                    .font(.lcd(14 * m.unit, strong: false))
                    .foregroundStyle(Theme.lcdSecondary)
                Spacer(minLength: 0)
                VStack(spacing: 0) {
                    line("Sleep timer", left(at: now), on: sleep.setting != .off)
                    line("Stopwatch", lap(extras.stopwatch.elapsed(at: now)), on: extras.stopwatch.running)
                }
            }
        }
        .frame(width: m.body.width, height: m.body.height)
    }

    private func line(_ name: String, _ value: String, on: Bool) -> some View {
        let m = metrics
        return HStack {
            Text(name)
            Spacer()
            Text(value)
                .font(.lcd(17 * m.unit).monospacedDigit())
                .foregroundStyle(on ? Theme.selection(accent) : Theme.lcdInk)
        }
        .font(.lcd(13 * m.unit))
        .padding(.horizontal, 12 * m.unit)
        .frame(height: m.row * 0.82)
        .background(Theme.lcdTitle.opacity(0.7))
        .overlay(alignment: .top) { Rectangle().fill(Theme.lcdRule).frame(height: 1) }
        .accessibilityElement(children: .combine)
    }

    /// The time left, or the setting while there is none to count.
    private func left(at now: Date) -> String {
        guard let seconds = sleep.left(at: now) else { return sleep.setting.title }
        return clock(seconds.rounded(.up))
    }

    private func lap(_ seconds: TimeInterval) -> String {
        let tenths = Int((seconds * 10).rounded(.down))
        return String(format: "%02d:%02d.%d", tenths / 600, (tenths / 10) % 60, tenths % 10)
    }
}

private struct SnakeScreen: View {
    var game: SnakeGame
    var metrics: LCDMetrics
    var accent: LCDAccent

    var body: some View {
        let m = metrics
        let header = 20 * m.unit
        let cell = min((m.body.width - 8) / CGFloat(SnakeGame.columns), (m.body.height - header - 6) / CGFloat(SnakeGame.rows)).rounded(.down)
        let field = CGSize(width: cell * CGFloat(SnakeGame.columns), height: cell * CGFloat(SnakeGame.rows))
        VStack(spacing: 0) {
            HStack {
                Text("Score \(game.score)")
                Spacer()
                Text("Best \(max(game.best, game.score))")
            }
            .font(.lcd(11.5 * m.unit).monospacedDigit())
            .foregroundStyle(Theme.lcdSecondary)
            .padding(.horizontal, 8 * m.unit)
            .frame(height: header)
            Canvas { context, _ in
                let ink = Theme.lcdInk
                for y in 0..<SnakeGame.rows {
                    for x in 0..<SnakeGame.columns {
                        let dot = CGRect(x: CGFloat(x) * cell + cell / 2 - 0.75, y: CGFloat(y) * cell + cell / 2 - 0.75, width: 1.5, height: 1.5)
                        context.fill(Path(dot), with: .color(Theme.lcdRule.opacity(0.7)))
                    }
                }
                for (index, part) in game.body.enumerated() {
                    let box = CGRect(x: CGFloat(part.x) * cell, y: CGFloat(part.y) * cell, width: cell, height: cell).insetBy(dx: 1, dy: 1)
                    context.fill(Path(roundedRect: box, cornerRadius: index == 0 ? cell * 0.3 : 1.5), with: .color(ink.opacity(index == 0 ? 1 : 0.86)))
                }
                let food = CGRect(x: CGFloat(game.food.x) * cell, y: CGFloat(game.food.y) * cell, width: cell, height: cell).insetBy(dx: 2, dy: 2)
                context.fill(Diamond().path(in: food), with: .color(Theme.selection(accent)))
            }
            .frame(width: field.width, height: field.height)
            .background(Theme.lcdTitle.opacity(0.35))
            .overlay(Rectangle().strokeBorder(Theme.lcdSecondary, lineWidth: 1).padding(-1))
            .overlay { prompt(m) }
            Spacer(minLength: 0)
        }
        .frame(width: m.body.width, height: m.body.height)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Snake. Score \(game.score). \(status)")
    }

    private var status: String {
        switch game.phase {
        case .ready: return "Press the center to start."
        case .running: return "Running."
        case .paused: return "Paused."
        case .over: return "Game over."
        }
    }

    @ViewBuilder
    private func prompt(_ m: LCDMetrics) -> some View {
        if game.phase != .running {
            GamePrompt(
                title: game.phase == .over ? "Game over" : game.phase == .paused ? "Paused" : "Snake",
                line: game.phase == .over ? "Center to play again" : "Center to start · ◀◀ ▶▶ to turn",
                metrics: m
            )
        }
    }
}
