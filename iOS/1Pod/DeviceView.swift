import OnePodCore
import SwiftUI

/// The whole player, edge to edge: photographed housing, live LCD, wheel, and one light over all of it.
struct DeviceView: View {
    @Bindable var model: AppModel
    var layout: DeviceLayout
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var light = Light()
    @State private var press = WheelPress()
    @State private var power = 0.0
    @State private var booting = true
    @FocusState private var typing: Bool

    var body: some View {
        let settings = model.navigation.settings
        ZStack(alignment: .topLeading) {
            Color.black
            Tilted(light: light) {
                ZStack(alignment: .topLeading) {
                    Housing(layout: layout, finish: settings.shell, material: settings.material, light: light)
                        .contentShape(Rectangle())
                        .gesture(turn)
                    LCDGlass(size: layout.lcd.size, light: light, power: power * (model.dimmed ? 0.9 : 1)) {
                        ZStack {
                            LCDScreens(model: model, size: layout.lcd.size)
                            if booting {
                                BootScreen(size: layout.lcd.size)
                                    .transition(.opacity)
                            }
                        }
                    }
                    .offset(x: layout.lcd.minX, y: layout.lcd.minY)
                    WheelView(
                        capRadius: layout.capRadius,
                        tint: settings.wheel,
                        legend: settings.material == .metal ? nil : Theme.legend,
                        press: $press,
                        onSteps: { model.wheelSteps($0) },
                        onMenu: { model.send(.menu) },
                        onPrevious: { model.send(.previous) },
                        onNext: { model.send(.next) },
                        onPlay: { model.send(.playPause) },
                        onSelect: { model.send(.select) },
                        onCenterDown: { model.centerDown() }
                    )
                    .frame(width: layout.wheel.width, height: layout.wheel.height)
                    .offset(x: layout.wheel.minX, y: layout.wheel.minY)
                    LightPass(layout: layout, light: light, press: press, material: settings.material)
                    // Night dim takes the case and the screen down together.
                    Color.black
                        .opacity(model.dimmed ? 0.46 : 0)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                .frame(width: layout.canvas.width, height: layout.canvas.height, alignment: .topLeading)
            }
            // The LCD is drawn through a shader, which a text field cannot be. This one stays
            // out of sight and only lends the search line a keyboard.
            TextField("Search", text: $model.typedQuery)
                .focused($typing)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .onSubmit { model.submitSearch() }
                .frame(width: 1, height: 1)
                .opacity(0.01)
                .accessibilityHidden(true)
        }
        .frame(width: layout.canvas.width, height: layout.canvas.height, alignment: .topLeading)
        .clipped()
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.25), value: settings.shell)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.5), value: model.dimmed)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.35), value: layout)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.25), value: settings.material)
        .onAppear {
            light.start(still: reduceMotion)
            boot()
        }
        .onDisappear { light.stop() }
        .onChange(of: model.wantsKeyboard) { _, wanted in typing = wanted }
        .onChange(of: typing) { _, focused in
            if !focused { model.wantsKeyboard = false }
        }
        .onChange(of: reduceMotion) { _, still in light.start(still: still) }
    }

    /// Dragging the housing turns the player to look at it. Letting go lets it settle back.
    private var turn: some Gesture {
        DragGesture(minimumDistance: 8)
            .onChanged { value in
                light.nudge = CGSize(width: value.translation.width / 110, height: value.translation.height / 150)
            }
            .onEnded { _ in light.nudge = .zero }
    }

    /// Backlight comes up behind the mark, then the mark gives way to the menu.
    private func boot() {
        guard booting else { return }
        guard !reduceMotion else {
            power = 1
            booting = false
            return
        }
        Task {
            try? await Task.sleep(for: .milliseconds(280))
            withAnimation(.easeOut(duration: 0.7)) { power = 1 }
            try? await Task.sleep(for: .milliseconds(1250))
            withAnimation(.easeInOut(duration: 0.35)) { booting = false }
        }
    }
}

/// What the LCD shows while the backlight comes up: the name, set in Source Sans 3,
/// the open successor to the typeface these players used.
private struct BootScreen: View {
    var size: CGSize

    var body: some View {
        Text("1Pod")
            .font(.custom("SourceSans3-Bold", size: size.height * 0.30))
            .tracking(-size.height * 0.006)
            .foregroundStyle(Theme.lcdInk)
            .frame(width: size.width, height: size.height)
            .background(Theme.lcdSurface)
            .accessibilityLabel("1Pod")
    }
}
