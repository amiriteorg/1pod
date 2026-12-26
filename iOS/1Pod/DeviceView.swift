import OnePodCore
import SwiftUI

/// The whole player, edge to edge: photographed housing, live LCD, wheel, and one light over all of it.
struct DeviceView: View {
    @Bindable var model: AppModel
    var layout: DeviceLayout
    /// Where the whole player is put, from where it is laid out.
    var place: DeviceLayout.Place
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var phase

    private static let bodyChange = 0.3

    @State private var light = Light()
    @State private var press = WheelPress()
    @State private var power = 0.0
    @State private var booting = true
    @State private var away = false
    @FocusState private var typing: Bool

    var body: some View {
        let settings = model.navigation.settings
        ZStack(alignment: .topLeading) {
            Color.black
            Tilted(light: light) {
                ZStack(alignment: .topLeading) {
                    // The two bodies are whole pictures, one over the other. The metal one fades in and
                    // out on top, and the clear one is there underneath until it has.
                    ZStack(alignment: .topLeading) {
                        if settings.material == .metal {
                            Housing(layout: layout, finish: settings.shell, material: .metal, light: light)
                                .transition(.opacity)
                                .zIndex(1)
                        } else {
                            Housing(layout: layout, finish: settings.shell, material: settings.material, light: light)
                                .transition(.asymmetric(insertion: .identity, removal: .opacity.animation(.linear(duration: 0.02).delay(Self.bodyChange))))
                        }
                    }
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.25), value: settings.shell)
                    .animation(reduceMotion ? nil : .easeInOut(duration: Self.bodyChange), value: settings.material)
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
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.5), value: model.dimmed)
                    .geometryGroup()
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
                        onCenterDown: { model.centerDown() },
                        onHold: { model.send(.hold) }
                    )
                    .frame(width: layout.wheel.width, height: layout.wheel.height)
                    .geometryGroup()
                    .offset(x: layout.wheel.minX, y: layout.wheel.minY)
                    ZStack {
                        LightPass(layout: layout, light: light, press: press, material: settings.material)
                            .id(settings.material)
                            .transition(.opacity)
                    }
                    .animation(reduceMotion ? nil : .easeInOut(duration: Self.bodyChange), value: settings.material)
                    // Night dim takes the case and the screen down together.
                    Color.black
                        .opacity(model.dimmed ? 0.46 : 0)
                        .animation(reduceMotion ? nil : .easeInOut(duration: 0.5), value: model.dimmed)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                .frame(width: layout.canvas.width, height: layout.canvas.height, alignment: .topLeading)
            }
            // The player changes place and size as one rigid body: for Position in Settings, and to make
            // room for the keyboard. Its parts, its shading and its light are drawn where they always
            // are, and all of it is moved. The spring is the keyboard's own.
            .geometryGroup()
            .scaleEffect(place.scale, anchor: .topLeading)
            .offset(place.offset)
            .animation(reduceMotion ? nil : .interpolatingSpring(mass: 3, stiffness: 1000, damping: 500), value: place)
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
        .onAppear {
            light.start(still: reduceMotion)
            boot()
        }
        .onDisappear { light.stop() }
        // Music keeps the app running with the phone in a pocket, where there is no light to move
        // and nobody steering the snake.
        .onChange(of: phase) { _, phase in
            if phase == .background {
                away = true
                light.stop()
            } else if phase == .active, away {
                away = false
                light.start(still: reduceMotion)
            }
            if phase != .active { model.extras.pause() }
        }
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
