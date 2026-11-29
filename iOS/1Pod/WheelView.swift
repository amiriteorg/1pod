import OnePodCore
import SwiftUI

struct WheelView: View {
    var onSteps: (Int) -> Void
    var onMenu: () -> Void
    var onPrevious: () -> Void
    var onNext: () -> Void
    var onPlay: () -> Void
    var onSelect: () -> Void

    @State private var session = WheelSession()
    @State private var tracking = false
    @State private var centerDown = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            let targets = wheelTargets(diameter: Double(side))
            ZStack {
                Circle().fill(Color.black)
                tickMarks(side: side)
                legend("MENU", y: -side * 0.34)
                legend("◀◀", x: -side * 0.34)
                legend("▶▶", x: side * 0.34)
                legend("▶❚❚", y: side * 0.34)
                Circle()
                    .fill(centerDown ? Theme.gold.opacity(0.7) : Theme.gold)
                    .frame(width: side * 0.28, height: side * 0.28)
                    .overlay(Circle().stroke(Color.white.opacity(0.35), lineWidth: 2))
                    .accessibilityHidden(true)
            }
            .frame(width: side, height: side)
            .contentShape(Circle())
            .overlay {
                ZStack {
                    ForEach(WheelKey.allCases, id: \.self) { key in
                        keyControl(key, targets: targets, side: side)
                    }
                }
                .frame(width: side, height: side)
                .allowsHitTesting(false)
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Click wheel")
            .highPriorityGesture(drag(side: side))
        }
    }

    private func tickMarks(side: CGFloat) -> some View {
        ForEach(0..<WheelGesture.stops, id: \.self) { index in
            Rectangle()
                .fill(Theme.legend.opacity(0.85))
                .frame(width: index % 6 == 0 ? 2 : 1, height: index % 6 == 0 ? 10 : 6)
                .offset(y: -side * 0.42)
                .rotationEffect(.radians((Double(index) / Double(WheelGesture.stops)) * 2 * .pi))
                .accessibilityHidden(true)
        }
    }

    private func legend(_ text: String, x: CGFloat = 0, y: CGFloat = 0) -> some View {
        Text(text)
            .font(.system(size: 11, weight: .semibold, design: .rounded))
            .foregroundStyle(Theme.legend)
            .offset(x: x, y: y)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private func keyControl(_ key: WheelKey, targets: [WheelTarget], side: CGFloat) -> some View {
        let rect = placement(for: key, targets: targets, side: side)
        return Button {
            perform(command(for: key))
        } label: {
            Color.clear
        }
        .frame(width: rect.width, height: rect.height)
        .position(x: rect.midX, y: rect.midY)
        .buttonStyle(.plain)
        .keyboardShortcut(keyEquivalent(key), modifiers: [])
        .accessibilityLabel(accessibilityLabel(for: key))
        .accessibilityAddTraits(.isButton)
    }

    private func placement(for key: WheelKey, targets: [WheelTarget], side: CGFloat) -> CGRect {
        switch command(for: key) {
        case .control(let control):
            guard let target = targets.first(where: { $0.control == control }) else {
                return CGRect(x: side / 2 - 22, y: side / 2 - 22, width: 44, height: 44)
            }
            return CGRect(x: target.x, y: target.y, width: target.width, height: target.height)
        case .steps(let steps) where steps < 0:
            return CGRect(x: side - 44, y: 0, width: 44, height: 44)
        default:
            return CGRect(x: 0, y: max(0, side - 44), width: 44, height: 44)
        }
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
            }
    }

    private func apply(_ effect: WheelEffect) {
        centerDown = effect.centerDown
        if effect.steps != 0 { onSteps(effect.steps) }
        if let action = effect.action { perform(.control(action)) }
    }

    private func polar(_ location: CGPoint, side: CGFloat) -> WheelPoint {
        guard side > 0 else { return WheelPoint(angle: 0, unitRadius: 0) }
        let dx = location.x - side / 2
        let dy = location.y - side / 2
        return WheelPoint(angle: Double(atan2(dy, dx)), unitRadius: Double(hypot(dx, dy) / side))
    }
}
