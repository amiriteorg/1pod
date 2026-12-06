import OnePodCore
import SwiftUI
import WatchKit

/// Where the parts of the player sit, from the size of the screen. The player is seen straight
/// from the front, and only what shows from there is drawn: the photographed front
/// (`Scripts/make-watch-face.py`), whole at its own proportions, slightly wider than tall, with the
/// round pad on it, and above its top edge the two steel parts that stand up from the top: the
/// button that says the song and the knob of the three-way switch. The rest of the screen stays
/// black.
struct ShuffleGeometry {
    /// The width of the front, which everything else is measured in.
    let unit: CGFloat
    /// The front's top left corner.
    let origin: CGPoint

    /// Measured on the photograph by `make-watch-face.py`: the front's width over its height,
    /// and the ring's middle and edges as shares of the front's width.
    static let faceAspect: CGFloat = 1.0899
    static let ringCenter = CGPoint(x: 0.4991, y: 0.4576)
    static let ringOuter: CGFloat = 0.3906
    static let ringInner: CGFloat = 0.2393
    /// How far the parts on the top edge stand above it, as a share of the width: 0.008 on the
    /// owner's reference drawing, drawn at 0.0095 so a watch still shows them.
    static let partsShare: CGFloat = 0.0095 // make-watch-face.py's PART_HEIGHT
    /// watchOS keeps the time at the top of the screen, over whatever an app draws there, so
    /// the player starts below it.
    static let clockShare: CGFloat = 0.155

    init(size: CGSize) {
        let top = size.height * Self.clockShare
        let room = CGSize(width: size.width, height: size.height - top - size.height * 0.03)
        let tall = 1 / Self.faceAspect + Self.partsShare
        let unit = min(room.width * 0.94, room.height / tall)
        self.unit = unit
        origin = CGPoint(x: (size.width - unit) / 2, y: top + (room.height - unit * tall) / 2 + unit * Self.partsShare)
    }

    var face: CGRect { CGRect(x: origin.x, y: origin.y, width: unit, height: unit / Self.faceAspect) }
    var padCenter: CGPoint { CGPoint(x: origin.x + Self.ringCenter.x * unit, y: origin.y + Self.ringCenter.y * unit) }
    var padRadius: CGFloat { Self.ringOuter * unit }
    var centerRadius: CGFloat { Self.ringInner * unit }
    static var centerShare: CGFloat { ringInner / ringOuter }

    /// The parts on the top edge, where the owner's reference drawing has them: the button a
    /// little right of the middle, and the switch's knob toward the right corner, which slides
    /// along its slot. Both are the same round steel part, 0.092 of the width across.
    static let partWidth: CGFloat = 0.092 // make-watch-face.py's PART_WIDTH
    var voiceButton: CGRect { part(at: 0.598) }
    func knob(_ position: ShuffleSwitch) -> CGRect {
        switch position {
        case .off: return part(at: 0.773)
        case .inOrder: return part(at: 0.823)
        case .shuffle: return part(at: 0.873)
        }
    }

    private func part(at share: CGFloat) -> CGRect {
        let height = unit * Self.partsShare
        let width = Self.partWidth
        return CGRect(x: origin.x + unit * (share - width / 2), y: origin.y - height, width: unit * width, height: height)
    }

    /// What a touch at `point` presses. The parts on top are small, so each takes the whole band
    /// above the front on its side of the space between them, and a little of the front's edge.
    enum Target: Equatable {
        case pad(ShuffleControl)
        case voice
        case flip
    }

    func target(at point: CGPoint) -> Target? {
        let reach = unit * 0.1
        if point.y < origin.y + unit * 0.035, point.y > origin.y - unit * 0.3, point.x > face.minX - reach, point.x < face.maxX + reach {
            return point.x < origin.x + unit * 0.69 ? .voice : .flip
        }
        guard face.insetBy(dx: -reach, dy: -reach).contains(point) else { return nil }
        let x = Double((point.x - padCenter.x) / padRadius)
        let y = Double((point.y - padCenter.y) / padRadius)
        return .pad(shuffleControl(x: x, y: y, centerRadius: Double(Self.centerShare)))
    }
}

/// The player, with the pad, the switch and the button working, and the crown on the volume.
struct ShuffleView: View {
    let player: ShufflePlayer
    @State private var crown = 0.75
    /// What the finger came down on, and whether it is still on it. A part goes down when it is
    /// touched and comes up when the finger lifts, which is when it acts, as a real button does.
    @State private var touched: ShuffleGeometry.Target?
    @State private var held = false
    /// Where the current touch began, so each new touch looks up its own part.
    @State private var touchStart: CGPoint?
    /// The button on top held long enough opens the list menu; its lift then does nothing more.
    @State private var holding: Task<Void, Never>?
    @State private var heldLong = false
    @Environment(\.isLuminanceReduced) private var lowered

    var body: some View {
        GeometryReader { box in
            let shape = ShuffleGeometry(size: box.size)
            ZStack {
                Color.black
                TopParts(shape: shape, position: player.position, voiceDown: held && touched == .voice)
                Face(shape: shape, finish: player.finish)
                PressShade(shape: shape, control: pressedControl, dark: player.finish == .smoke || player.finish == .bone)
                    .opacity(held && pressedControl != nil ? 1 : 0)
                    .animation(.easeOut(duration: held ? 0.05 : 0.14), value: held)
            }
            .opacity(lowered ? 0.45 : 1)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { drag in
                    if touchStart != drag.startLocation {
                        touchStart = drag.startLocation
                        touched = shape.target(at: drag.startLocation)
                        heldLong = false
                        holding?.cancel()
                        if touched == .voice {
                            holding = Task {
                                try? await Task.sleep(for: .milliseconds(700))
                                guard !Task.isCancelled, held, touched == .voice else { return }
                                heldLong = true
                                player.openListMenu()
                            }
                        }
                    }
                    // Sliding off a part lets it up without pressing it.
                    held = touched != nil && shape.target(at: drag.location) == touched
                }
                .onEnded { drag in
                    // The part stays named after the finger lifts, so its press can fade out.
                    let target = touchStart == drag.startLocation ? touched : shape.target(at: drag.startLocation)
                    touchStart = nil
                    held = false
                    holding?.cancel()
                    if heldLong {
                        heldLong = false
                        return
                    }
                    guard let target, shape.target(at: drag.location) == target else { return }
                    switch target {
                    case .pad(let control): player.press(control)
                    case .voice: player.sayWhatIsPlaying()
                    case .flip: player.flipSwitch()
                    }
                })
            #if DEBUG
            .onAppear { holdForPreview() }
            #endif
        }
        .ignoresSafeArea()
        .focusable()
        .digitalCrownRotation($crown, from: 0, through: 1, by: 1.0 / 16, sensitivity: .low, isContinuous: false, isHapticFeedbackEnabled: true)
        .onChange(of: crown) { _, value in player.setVolume(value) }
        .onChange(of: player.volume) { _, value in if abs(value - crown) > 0.001 { crown = value } }
        .onAppear { crown = player.volume }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("1Pod")
        .accessibilityValue(accessibilityState)
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: player.press(.volumeUp)
            case .decrement: player.press(.volumeDown)
            @unknown default: break
            }
        }
        .accessibilityAction(named: player.playing ? "Pause" : "Play") { player.press(.playPause) }
        .accessibilityAction(named: "Next") { player.press(.next) }
        .accessibilityAction(named: "Previous") { player.press(.previous) }
        .accessibilityAction(named: "Say what is playing") { player.sayWhatIsPlaying() }
        .accessibilityAction(named: "Choose a list") { player.openListMenu() }
        .accessibilityAction(named: "Switch: \(player.position.next.title)") { player.flipSwitch() }
    }

    /// The part of the pad the finger is on, kept after it lifts so the press can fade out.
    private var pressedControl: ShuffleControl? {
        if case .pad(let control) = touched { return control }
        return nil
    }

    #if DEBUG
    /// Debug builds only: `-OnePodHold playPause` (or volumeUp, volumeDown, previous, next, voice)
    /// at launch holds that part down, so the press can be looked at in a screenshot.
    private func holdForPreview() {
        let arguments = ProcessInfo.processInfo.arguments
        guard let flag = arguments.firstIndex(of: "-OnePodHold"), arguments.indices.contains(flag + 1) else { return }
        let name = arguments[flag + 1]
        if name == "voice" {
            touched = .voice
        } else if let control = ShuffleControl(rawValue: name) {
            touched = .pad(control)
        }
        held = touched != nil
    }
    #endif

    private var accessibilityState: String {
        var parts = [player.position.title]
        if let open = player.menu, player.choices.indices.contains(open) {
            parts.append("Choosing a list: \(player.choices[open])")
        } else if player.choices.indices.contains(player.choice), !player.songs.isEmpty {
            parts.append("List: \(player.choices[player.choice])")
        }
        if player.songs.isEmpty {
            parts.append("No songs on the watch")
        } else {
            parts.append("\(player.songs.count) songs")
            if let song = player.current { parts.append((player.playing ? "Playing " : "Paused on ") + spokenTitle(of: song)) }
        }
        parts.append("Volume \(Int((player.volume * 16).rounded())) of 16")
        return parts.joined(separator: ". ") + "."
    }
}

/// Pictures shown at exactly the screen's pixels. The face and the steel parts come from the same
/// prepared picture (`Scripts/make-watch-face.py`); each is resampled once, with the same
/// high-quality filter, to the size it is shown at, and drawn one picture pixel to one screen
/// pixel on whole pixels, so every part of the player is equally sharp and reads as one object.
@MainActor
enum Pixels {
    static let scale = WKInterfaceDevice.current().screenScale
    private static var made: [String: CGImage] = [:]

    static func snap(_ value: CGFloat) -> CGFloat { (value * scale).rounded() / scale }

    static func snap(_ rect: CGRect) -> CGRect {
        let x = snap(rect.minX), y = snap(rect.minY)
        return CGRect(x: x, y: y, width: snap(rect.maxX) - x, height: snap(rect.maxY) - y)
    }

    /// The named picture at `size` points, in whole screen pixels.
    static func picture(_ name: String, size: CGSize) -> CGImage? {
        let width = Int((size.width * scale).rounded()), height = Int((size.height * scale).rounded())
        guard width > 0, height > 0 else { return nil }
        let key = "\(name) \(width)x\(height)"
        if let ready = made[key] { return ready }
        guard var picture = UIImage(named: name)?.cgImage else { return nil }
        // Halved in steps while it is more than twice too big, then brought to size, which keeps
        // the grain and the edges where one big step would lose them.
        while picture.width >= width * 2, picture.height >= height * 2, let half = draw(picture, width: picture.width / 2, height: picture.height / 2) {
            picture = half
        }
        guard let sized = draw(picture, width: width, height: height) else { return nil }
        made[key] = sized
        return sized
    }

    private static func draw(_ picture: CGImage, width: Int, height: Int) -> CGImage? {
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        context.interpolationQuality = .high
        context.draw(picture, in: CGRect(x: 0, y: 0, width: width, height: height))
        return context.makeImage()
    }
}

/// One prepared picture, at its place, pixel for pixel.
private struct Pixel: View {
    let name: String
    let frame: CGRect

    var body: some View {
        let frame = Pixels.snap(frame)
        if let picture = Pixels.picture(name, size: frame.size) {
            Image(decorative: picture, scale: Pixels.scale)
                .interpolation(.none)
                .frame(width: frame.width, height: frame.height)
                .position(x: frame.midX, y: frame.midY)
        }
    }
}

/// The photographed front in the chosen finish. SwiftUI has no shaders on watchOS, so the iPhone's
/// `classicFinish` is worked out ahead of time by `Scripts/make-watch-face.py`, one picture per finish.
private struct Face: View {
    let shape: ShuffleGeometry
    let finish: ShellFinish

    var body: some View {
        Pixel(name: "ShuffleFace-\(finish.rawValue)", frame: shape.face)
            .allowsHitTesting(false)
    }
}

/// The button and the switch's knob standing above the top edge: the same satin steel part,
/// made in the same picture as the face. The button goes most of the way into the case while it
/// is pressed; the knob slides along its slot.
private struct TopParts: View {
    let shape: ShuffleGeometry
    let position: ShuffleSwitch
    let voiceDown: Bool

    var body: some View {
        ZStack {
            steel(shape.voiceButton, sunk: voiceDown)
            steel(shape.knob(position), sunk: false)
                .animation(.easeOut(duration: 0.18), value: position)
        }
        .allowsHitTesting(false)
    }

    /// A sunk part shows only its top, the rest gone below the top edge.
    private func steel(_ rect: CGRect, sunk: Bool) -> some View {
        let frame = Pixels.snap(rect)
        let drop = sunk ? Pixels.snap(frame.height * 0.65) : 0
        return Pixel(name: "ShufflePart", frame: CGRect(origin: .zero, size: frame.size))
            .offset(y: drop)
            .frame(width: frame.width, height: frame.height, alignment: .topLeading)
            .clipped()
            .position(x: frame.midX, y: frame.midY)
    }
}

/// How a press looks, with the light from the upper left as on the photograph. The ring is one
/// rocker: pressed on one side, that side tips away from the light and its groove deepens, while
/// the far side rises into it. The center is its own button: pressed, it sinks, and the ring's edge
/// shades its upper left.
private struct PressShade: View {
    let shape: ShuffleGeometry
    let control: ShuffleControl?
    let dark: Bool

    var body: some View {
        Canvas { context, _ in
            guard let control else { return }
            let c = shape.padCenter
            let r = shape.padRadius
            let inner = shape.centerRadius
            let u = shape.unit
            func circle(_ radius: CGFloat, at center: CGPoint? = nil) -> Path {
                let m = center ?? c
                return Path(ellipseIn: CGRect(x: m.x - radius, y: m.y - radius, width: radius * 2, height: radius * 2))
            }
            if control == .playPause {
                var sunk = context
                sunk.clip(to: circle(inner))
                sunk.fill(circle(inner), with: .color(.black.opacity(dark ? 0.18 : 0.07)))
                var shade = sunk
                shade.addFilter(.blur(radius: u * 0.012))
                shade.stroke(circle(inner + u * 0.02, at: CGPoint(x: c.x + u * 0.008, y: c.y + u * 0.011)), with: .color(.black.opacity(0.55)), lineWidth: u * 0.04)
                context.stroke(circle(inner), with: .color(.black.opacity(0.35)), lineWidth: u * 0.006)
                return
            }
            let angle: Double
            switch control {
            case .next: angle = 0
            case .volumeDown: angle = .pi / 2
            case .previous: angle = .pi
            default: angle = .pi * 1.5
            }
            let toward = CGPoint(x: c.x + CGFloat(cos(angle)) * r, y: c.y + CGFloat(sin(angle)) * r)
            let away = CGPoint(x: c.x - CGFloat(cos(angle)) * r, y: c.y - CGFloat(sin(angle)) * r)
            var ring = Path()
            ring.addPath(circle(r))
            ring.addPath(circle(inner))
            var tipped = context
            tipped.clip(to: ring, style: FillStyle(eoFill: true))
            tipped.fill(circle(r), with: .linearGradient(
                Gradient(stops: [
                    .init(color: .black.opacity(dark ? 0.55 : 0.24), location: 0),
                    .init(color: .black.opacity(0), location: 0.5),
                    .init(color: .white.opacity(dark ? 0.08 : 0.10), location: 1),
                ]),
                startPoint: toward, endPoint: away))
            // The grooves either side of the ring open up on the side that went down.
            for radius in [r, inner] {
                context.stroke(circle(radius), with: .linearGradient(
                    Gradient(colors: [.black.opacity(0.5), .black.opacity(0)]),
                    startPoint: toward, endPoint: c), lineWidth: u * 0.007)
            }
        }
        .allowsHitTesting(false)
    }
}
