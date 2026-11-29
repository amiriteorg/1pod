import OnePodCore
import SwiftUI

struct WheelView: View {
    var onSteps: (Int) -> Void
    var onMenu: () -> Void
    var onPrevious: () -> Void
    var onNext: () -> Void
    var onPlay: () -> Void
    var onSelect: () -> Void

    @State private var gesture: WheelGesture?
    @State private var centerDown = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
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
            }
            .frame(width: side, height: side)
            .contentShape(Circle())
            .gesture(drag(side: side))
            .overlay { targets(side: side) }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Click wheel")
        }
    }

    private func tickMarks(side: CGFloat) -> some View {
        ForEach(0..<WheelGesture.stops, id: \.self) { index in
            Rectangle()
                .fill(Theme.legend.opacity(0.85))
                .frame(width: index % 6 == 0 ? 2 : 1, height: index % 6 == 0 ? 10 : 6)
                .offset(y: -side * 0.42)
                .rotationEffect(.radians((Double(index) / Double(WheelGesture.stops)) * 2 * .pi))
        }
    }

    private func legend(_ text: String, x: CGFloat = 0, y: CGFloat = 0) -> some View {
        Text(text)
            .font(.system(size: 11, weight: .semibold, design: .rounded))
            .foregroundStyle(Theme.legend)
            .offset(x: x, y: y)
            .allowsHitTesting(false)
    }

    private func targets(side: CGFloat) -> some View {
        ZStack {
            hit("Menu", action: onMenu).offset(y: -side * 0.34)
            hit("Previous", action: onPrevious).offset(x: -side * 0.34)
            hit("Next", action: onNext).offset(x: side * 0.34)
            hit("Play", action: onPlay).offset(y: side * 0.34)
            Button(action: onSelect) { Color.clear }
                .frame(width: max(44, side * 0.28), height: max(44, side * 0.28))
                .contentShape(Circle())
                .accessibilityLabel("Select")
                .simultaneousGesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { _ in centerDown = true }
                        .onEnded { _ in centerDown = false }
                )
        }
    }

    private func hit(_ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Color.clear }
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
            .accessibilityLabel(label)
    }

    private func drag(side: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                let center = side / 2
                let dx = value.location.x - center
                let dy = value.location.y - center
                let angle = atan2(dy, dx)
                if hypot(dx, dy) < side * 0.18, gesture == nil { return }
                if gesture == nil {
                    gesture = WheelGesture(angle: angle)
                    return
                }
                var current = gesture ?? WheelGesture(angle: angle)
                let steps = current.rotate(to: angle)
                gesture = current
                if steps != 0 { onSteps(steps) }
            }
            .onEnded { _ in gesture = nil }
    }
}
