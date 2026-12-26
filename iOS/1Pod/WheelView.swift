import OnePodCore
import SwiftUI

/// The touch surface over the photographed wheel. It draws only what is printed on the
/// wheel, the legends and an optional tint, and turns touches into steps and presses.
struct WheelView: View {
    var capRadius: CGFloat
    var tint: WheelTint
    /// Nil when the legends are already in the photograph.
    var legend: Color?
    @Binding var press: WheelPress
    var onSteps: (Int) -> Void
    var onMenu: () -> Void
    var onPrevious: () -> Void
    var onNext: () -> Void
    var onPlay: () -> Void
    var onSelect: () -> Void
    var onCenterDown: () -> Void
    /// The center held down without moving: what can be done with the song or album under the highlight.
    var onHold: () -> Void = {}

    @State private var session = WheelSession()
    @State private var tracking = false
    /// Goes back to false by itself when a touch ends or the system takes it away.
    @GestureState private var touching = false
    @State private var centerDown = false
    @State private var holdTimer: Task<Void, Never>?
    /// The hold fired, so the release that follows is not a press as well.
    @State private var held = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            ZStack {
                // The clear body's own print. It comes up as that body shows through the metal one, and
                // is gone at once when the metal one, which has its print in the photograph, comes.
                ZStack {
                    if legend != nil, let color = Theme.wheelTint(tint) {
                        Circle()
                            .strokeBorder(color, lineWidth: max(0, side / 2 - capRadius - 3))
                            .padding(1.5)
                            .accessibilityHidden(true)
                            .transition(Self.print)
                    }
                    if let legend {
                        legends(side: side).foregroundStyle(legend)
                            .transition(Self.print)
                    }
                }
                .geometryGroup()
                .animation(.linear(duration: 0.1), value: legend == nil)
                Circle()
                    .fill(Color.black.opacity(centerDown ? 0.34 : 0))
                    .frame(width: capRadius * 2 - 3, height: capRadius * 2 - 3)
                    .accessibilityHidden(true)
            }
            .frame(width: side, height: side)
            .contentShape(Circle())
            .background { keyboardShortcuts }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Click wheel")
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .up))) { perform(command(for: .up)) }
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .down))) { perform(command(for: .down)) }
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .left))) { perform(command(for: .left)) }
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .right))) { perform(command(for: .right)) }
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .escape))) { perform(command(for: .escape)) }
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .enter))) { perform(command(for: .enter)) }
            .accessibilityAction(named: Text(OnePodCore.accessibilityLabel(for: .space))) { perform(command(for: .space)) }
            .highPriorityGesture(drag(side: side).updating($touching) { _, touching, _ in touching = true })
            .onChange(of: touching) { _, touching in
                if !touching, tracking { letGo() }
            }
        }
    }

    private static let print = AnyTransition.asymmetric(insertion: .opacity.animation(.easeIn(duration: 0.14).delay(0.16)), removal: .identity)

    private func legends(side: CGFloat) -> some View {
        let reach = (side / 2 + capRadius) / 2
        let glyph = side * 0.058
        return ZStack {
            Text("MENU")
                .font(.lcd(side * 0.064))
                .tracking(side * 0.004)
                .offset(y: -reach)
            SkipGlyph(forward: false)
                .frame(width: glyph * 2.15, height: glyph)
                .offset(x: -reach)
            SkipGlyph(forward: true)
                .frame(width: glyph * 2.15, height: glyph)
                .offset(x: reach)
            PlayPauseGlyph()
                .frame(width: glyph * 2.05, height: glyph)
                .offset(y: reach)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private var keyboardShortcuts: some View {
        ZStack {
            ForEach(WheelKey.allCases, id: \.self) { key in
                Button {
                    perform(command(for: key))
                } label: {
                    Color.clear
                }
                .frame(width: 1, height: 1)
                .buttonStyle(.plain)
                .keyboardShortcut(keyEquivalent(key), modifiers: [])
                .accessibilityHidden(true)
            }
        }
        .frame(width: 1, height: 1)
        .accessibilityHidden(true)
    }

    private func keyEquivalent(_ key: WheelKey) -> KeyEquivalent {
        switch key {
        case .up: return .upArrow
        case .down: return .downArrow
        case .left: return .leftArrow
        case .right: return .rightArrow
        case .escape: return .escape
        case .enter: return .return
        case .space: return .space
        }
    }

    private func perform(_ command: WheelCommand) {
        switch command {
        case .steps(let steps):
            if steps != 0 { onSteps(steps) }
        case .control(.menu):
            onMenu()
        case .control(.previous):
            onPrevious()
        case .control(.next):
            onNext()
        case .control(.play):
            onPlay()
        case .control(.select):
            onSelect()
        }
    }

    private func drag(side: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                let point = polar(value.location, side: side)
                var next = session
                if !tracking {
                    tracking = true
                    apply(next.send(.down(point), diameter: Double(side)))
                }
                apply(next.send(.move(point), diameter: Double(side)))
                session = next
                press = WheelPress(offset: offset(value.location, side: side), depth: 1)
            }
            .onEnded { value in
                let point = polar(value.location, side: side)
                var next = session
                if !tracking {
                    apply(next.send(.down(point), diameter: Double(side)))
                }
                apply(next.send(.move(point), diameter: Double(side)))
                apply(next.send(.up(point), diameter: Double(side)))
                session = next
                tracking = false
                withAnimation(.easeOut(duration: 0.16)) {
                    press = WheelPress(offset: offset(value.location, side: side), depth: 0)
                }
            }
    }

    /// The system took the touch away, for a call or Control Center: no end of it is ever told. The
    /// wheel comes up, and nothing is pressed.
    private func letGo() {
        session = WheelSession()
        tracking = false
        centerDown = false
        held = false
        holdTimer?.cancel()
        withAnimation(.easeOut(duration: 0.16)) { press.depth = 0 }
    }

    private func apply(_ effect: WheelEffect) {
        if effect.centerDown, !centerDown {
            onCenterDown()
            held = false
            holdTimer?.cancel()
            holdTimer = Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(600))
                guard !Task.isCancelled, centerDown else { return }
                held = true
                onHold()
            }
        }
        if !effect.centerDown, centerDown { holdTimer?.cancel() }
        centerDown = effect.centerDown
        if effect.steps != 0 { onSteps(effect.steps) }
        if let action = effect.action {
            if action == .select, held {
                held = false
                return
            }
            perform(.control(action))
        }
    }

    private func offset(_ location: CGPoint, side: CGFloat) -> CGSize {
        CGSize(width: location.x - side / 2, height: location.y - side / 2)
    }

    private func polar(_ location: CGPoint, side: CGFloat) -> WheelPoint {
        guard side > 0 else { return WheelPoint(angle: 0, unitRadius: 0) }
        let dx = location.x - side / 2
        let dy = location.y - side / 2
        return WheelPoint(angle: Double(atan2(dy, dx)), unitRadius: Double(hypot(dx, dy) / side))
    }
}

/// Two triangles and a stop bar: previous or next.
private struct SkipGlyph: Shape {
    var forward: Bool

    func path(in rect: CGRect) -> Path {
        var path = Path()
        let bar = rect.width * 0.10
        let triangle = (rect.width - bar) / 2
        for index in 0..<2 {
            let x = rect.minX + CGFloat(index) * triangle
            path.move(to: CGPoint(x: x, y: rect.minY))
            path.addLine(to: CGPoint(x: x + triangle, y: rect.midY))
            path.addLine(to: CGPoint(x: x, y: rect.maxY))
            path.closeSubpath()
        }
        path.addRect(CGRect(x: rect.maxX - bar, y: rect.minY, width: bar, height: rect.height))
        return forward ? path : path.applying(CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: rect.minX + rect.maxX, ty: 0))
    }
}

private struct PlayPauseGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let bar = rect.width * 0.13
        path.move(to: CGPoint(x: rect.minX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.48, y: rect.midY))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
        path.closeSubpath()
        path.addRect(CGRect(x: rect.maxX - bar * 2.6, y: rect.minY, width: bar, height: rect.height))
        path.addRect(CGRect(x: rect.maxX - bar, y: rect.minY, width: bar, height: rect.height))
        return path
    }
}
