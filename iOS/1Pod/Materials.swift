import CoreMotion
import OnePodCore
import SwiftUI

/// Where the light sits relative to the face. Device motion moves it, through `TiltFilter`,
/// so however the phone is held counts as level and only movement off that pose shows.
/// Without a motion sensor it drifts slowly, so the plastic and glass are not frozen.
@MainActor
@Observable
final class Light {
    private(set) var tilt: CGSize = .zero
    /// A push from a finger dragging the housing, added to wherever the light already is.
    @ObservationIgnored var nudge: CGSize = .zero

    @ObservationIgnored private let motion = CMMotionManager()
    @ObservationIgnored private var filter = TiltFilter()
    /// The tilt before a finger's push is added.
    @ObservationIgnored private var base: CGSize = .zero
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var clock: TimeInterval = 0

    func start(still: Bool) {
        stop()
        guard !still else {
            base = .zero
            tilt = .zero
            return
        }
        if motion.isDeviceMotionAvailable {
            filter = TiltFilter()
            motion.deviceMotionUpdateInterval = 1.0 / 60
            motion.startDeviceMotionUpdates(to: .main) { [weak self] data, _ in
                guard let gravity = data?.gravity else { return }
                MainActor.assumeIsolated {
                    guard let self else { return }
                    // The filter already smooths, so its result is used as it comes.
                    let settled = self.filter.feed(gravityX: gravity.x, gravityY: gravity.y)
                    self.base = CGSize(width: settled.x, height: settled.y)
                    self.publish()
                }
            }
            return
        }
        let timer = Timer(timeInterval: 1.0 / 30, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.drift() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    func stop() {
        timer?.invalidate()
        timer = nil
        if motion.isDeviceMotionActive { motion.stopDeviceMotionUpdates() }
    }

    private func drift() {
        clock += 1.0 / 30
        // Small and slow. Without a sensor the player should rest nearly square to the eye.
        ease(toward: CGSize(width: sin(clock * 0.31) * 0.14, height: cos(clock * 0.23) * 0.10))
    }

    private func ease(toward target: CGSize) {
        base = CGSize(width: base.width + (target.width - base.width) * 0.16, height: base.height + (target.height - base.height) * 0.16)
        publish()
    }

    /// Publishes a new tilt only when it has moved enough to see, so a phone lying still redraws nothing.
    private func publish() {
        let next = CGSize(
            width: min(1, max(-1, base.width + nudge.width)),
            height: min(1, max(-1, base.height + nudge.height))
        )
        if abs(next.width - tilt.width) > 0.002 || abs(next.height - tilt.height) > 0.002 {
            tilt = next
        }
    }
}

/// Tips the whole player with the light, in perspective, as one rigid body. Every part is
/// inside this, so nothing can slide against anything else. The angle is kept small: the
/// phone is already turning in the hand, and this only has to hint at it.
struct Tilted<Content: View>: View {
    var light: Light
    @ViewBuilder var content: Content

    var body: some View {
        content
            .rotation3DEffect(.degrees(Double(light.tilt.width) * 3), axis: (x: 0, y: 1, z: 0), perspective: 0.3)
            .rotation3DEffect(.degrees(Double(-light.tilt.height) * 2.4), axis: (x: 1, y: 0, z: 0), perspective: 0.3)
    }
}

/// The photograph, placed for a layout. `Housing` cuts its layers out of this.
struct ShellArt: View {
    var layout: DeviceLayout

    var body: some View {
        Image(layout.material == .metal ? "Classic" : "Faceplate")
            .resizable()
            .interpolation(.high)
            .frame(width: layout.art.width, height: layout.art.height)
            .offset(x: layout.art.minX, y: layout.art.minY)
            .frame(width: layout.canvas.width, height: layout.canvas.height, alignment: .topLeading)
            .accessibilityHidden(true)
    }
}

/// Each transparent finish is the violet photograph regraded, the way `Source/style.css` does it.
private struct FinishGrade: ViewModifier {
    var finish: ShellFinish

    func body(content: Content) -> some View {
        switch finish {
        case .violet:
            content
        case .smoke:
            content.saturation(0.01).contrast(1.04)
        case .glacier:
            content.hueRotation(.degrees(250)).saturation(0.8)
        case .cobalt:
            content.hueRotation(.degrees(-48)).saturation(1.05)
        case .ember:
            content.hueRotation(.degrees(96)).saturation(1.08)
        case .rose:
            // Lighter than the others, or it reads as magenta. The contrast keeps the wheel black.
            content.hueRotation(.degrees(42)).saturation(1.08).brightness(0.04).contrast(1.1)
        case .bone:
            content.saturation(0.12).brightness(0.05).contrast(0.96)
        }
    }
}

/// The housing. Both are photographs, and nothing in them moves against anything else.
/// Depth comes from shading that stays put: the frame's shadow on the board, and the wheel's
/// shadow, which leans a point or two away from the light.
struct Housing: View {
    var layout: DeviceLayout
    var finish: ShellFinish
    var material: ShellMaterial
    var light: Light

    var body: some View {
        let grade = FinishGrade(finish: finish)
        ZStack(alignment: .topLeading) {
            Color.black
            if material == .metal {
                Metal(layout: layout, finish: finish, light: light)
                    .mask(alignment: .topLeading) {
                        // Just inside the photographed edge, so none of the backdrop comes along.
                        RoundedRectangle(cornerRadius: max(0, layout.cornerRadius - 1.5), style: .continuous)
                            .frame(width: layout.shell.width - 3, height: layout.shell.height - 3)
                            .blur(radius: 0.6)
                            .offset(x: layout.shell.minX + 1.5, y: layout.shell.minY + 1.5)
                    }
            } else {
                Plastic(layout: layout, light: light).modifier(grade)
                boardShade
                wheel.modifier(grade)
            }
        }
        .frame(width: layout.canvas.width, height: layout.canvas.height, alignment: .topLeading)
        .accessibilityHidden(true)
    }

    /// The frame around the opening throws its shadow onto the board behind it.
    private var boardShade: some View {
        let opening = layout.boardWindow
        let shape = RoundedRectangle(cornerRadius: 14 * layout.scale, style: .continuous)
        return shape
            .stroke(Color.black.opacity(0.7), lineWidth: 7)
            .blur(radius: 4)
            .frame(width: opening.width, height: opening.height)
            .offset(x: opening.minX, y: opening.minY)
            .mask(alignment: .topLeading) {
                shape.frame(width: opening.width, height: opening.height).offset(x: opening.minX, y: opening.minY)
            }
    }

    /// The wheel drawn again over its own shadow, in exactly the place the photograph has it.
    private var wheel: some View {
        let disc = layout.wheel
        return ZStack(alignment: .topLeading) {
            WheelShadow(layout: layout, light: light)
            ShellArt(layout: layout)
                .mask(alignment: .topLeading) {
                    Circle().frame(width: disc.width, height: disc.height).offset(x: disc.minX, y: disc.minY)
                }
        }
    }
}

/// The base photograph with its dye answering the light.
private struct Plastic: View {
    var layout: DeviceLayout
    var light: Light

    var body: some View {
        ShellArt(layout: layout)
            .colorEffect(ShaderLibrary.shellPlastic(
                .float4(layout.shell.minX, layout.shell.minY, layout.shell.width, layout.shell.height),
                .float2(light.tilt.width, light.tilt.height)
            ))
    }
}

/// The wheel stands off the board, so it shades the side away from the light.
private struct WheelShadow: View {
    var layout: DeviceLayout
    var light: Light

    var body: some View {
        let disc = layout.wheel
        Circle()
            .fill(Color.black.opacity(0.6))
            .frame(width: disc.width, height: disc.height)
            .blur(radius: 6)
            .offset(x: disc.minX + 2 - light.tilt.width * 1.5, y: disc.minY + 4.5 - light.tilt.height * 1.5)
    }
}

/// The metal player: the silver photograph, dyed and lit for the chosen finish.
private struct Metal: View {
    var layout: DeviceLayout
    var finish: ShellFinish
    var light: Light

    var body: some View {
        let scale = layout.scale
        let window = CGRect(
            x: layout.art.minX + CGFloat(Classic.windowX) * scale,
            y: layout.art.minY + CGFloat(Classic.windowY) * scale,
            width: CGFloat(Classic.windowW) * scale,
            height: CGFloat(Classic.windowH) * scale
        )
        ShellArt(layout: layout)
            .colorEffect(ShaderLibrary.classicFinish(
                .float4(layout.shell.minX, layout.shell.minY, layout.shell.width, layout.shell.height),
                .float4(window.minX, window.minY, window.width, window.height),
                .float(CGFloat(Classic.windowCorner) * scale),
                .float3(layout.wheel.midX, layout.wheel.midY, layout.wheel.width / 2),
                .float(layout.capRadius),
                .color(Theme.anodize(finish)),
                .float(finish == .smoke ? 1 : 0),
                .float2(light.tilt.width, light.tilt.height)
            ))
    }
}

/// One light over the whole face: housing bevels and gloss, glare on the LCD glass,
/// the matte sheen of the wheel, and the hot spot on the center cap.
struct LightPass: View, Animatable {
    var layout: DeviceLayout
    var light: Light
    var press: WheelPress
    var material: ShellMaterial

    /// The dip under a finger eases out when it lifts.
    var animatableData: Double {
        get { press.depth }
        set { press.depth = newValue }
    }

    var body: some View {
        let metal = material == .metal
        Rectangle()
            .fill(ShaderLibrary.deviceLight(
                .float4(layout.shell.minX, layout.shell.minY, layout.shell.width, layout.shell.height),
                .float(layout.cornerRadius),
                .float4(layout.lcd.minX, layout.lcd.minY, layout.lcd.width, layout.lcd.height),
                .float3(layout.wheel.midX, layout.wheel.midY, layout.wheel.width / 2),
                .float(layout.capRadius),
                .float2(light.tilt.width, light.tilt.height),
                .float3(press.offset.width, press.offset.height, press.depth),
                .float(metal ? 0.12 : 1),
                .float(metal ? 0 : 1)
            ))
            .frame(width: layout.canvas.width, height: layout.canvas.height)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

/// The LCD glass: content goes through the panel shader, then picks up the backlight state.
struct LCDGlass<Content: View>: View, Animatable {
    var size: CGSize
    var light: Light
    var power: Double
    @ViewBuilder var content: Content
    @Environment(\.displayScale) private var displayScale

    /// The backlight ramps up at boot.
    var animatableData: Double {
        get { power }
        set { power = newValue }
    }

    var body: some View {
        // Four device pixels to one LCD pixel on a 3x phone, three on 2x: about 280 across.
        let pitch = (displayScale >= 3 ? 4 : 3) / max(displayScale, 1)
        content
            .frame(width: size.width, height: size.height)
            .background(Theme.lcdSurface)
            .layerEffect(
                ShaderLibrary.lcdPanel(
                    .float2(size.width, size.height),
                    .float(pitch),
                    .float2(light.tilt.width, light.tilt.height),
                    .float(power)
                ),
                maxSampleOffset: .zero
            )
            .clipShape(RoundedRectangle(cornerRadius: 2.5, style: .continuous))
    }
}

/// Where the wheel is being pushed, for the light pass. `offset` is from the wheel center.
struct WheelPress: Equatable {
    var offset: CGSize = .zero
    var depth: Double = 0
}
