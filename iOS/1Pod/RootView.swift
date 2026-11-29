import OnePodCore
import SwiftUI
import UniformTypeIdentifiers

struct RootView: View {
    @Bindable var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        GeometryReader { geo in
            let layout = DeviceLayout.measure(
                canvas: geo.size,
                safeTop: geo.safeAreaInsets.top,
                safeBottom: geo.safeAreaInsets.bottom,
                safeLeading: geo.safeAreaInsets.leading,
                safeTrailing: geo.safeAreaInsets.trailing
            )
            ZStack(alignment: .topLeading) {
                Theme.paper
                if model.navigation.surface == .library {
                    LibraryView(model: model)
                        .frame(width: layout.library.width, height: layout.library.height)
                        .offset(x: layout.library.minX, y: layout.library.minY)
                } else {
                    DeviceView(model: model, layout: layout)
                        .offset(x: layout.faceplate.minX, y: layout.faceplate.minY)
                    finishControl(layout: layout)
                }
                chrome(layout: layout)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .ignoresSafeArea()
        .background(Theme.paper)
        .fileImporter(isPresented: $model.showFileImporter, allowedContentTypes: audioTypes, allowsMultipleSelection: true) { result in
            model.importPicked(result)
        }
        .fileImporter(isPresented: $model.showFolderImporter, allowedContentTypes: [.folder], allowsMultipleSelection: false) { result in
            model.importPicked(result)
        }
    }

    private func chrome(layout: DeviceLayout) -> some View {
        ZStack(alignment: .topLeading) {
            HStack(spacing: 8) {
                EqualizerMark()
                    .fill(Theme.ink, style: FillStyle(eoFill: true))
                    .frame(width: CGFloat(Measured.markSide), height: CGFloat(Measured.markSide))
                    .accessibilityLabel("1Pod")
                Text("1Pod")
                    .font(.system(size: 28, weight: .bold, design: .rounded))
                    .foregroundStyle(Theme.ink)
                    .lineLimit(1)
                Spacer(minLength: 8)
            }
            .padding(.leading, 14)
            .frame(width: layout.nav.width, height: layout.nav.height, alignment: .leading)
            .offset(y: layout.nav.minY)

            tabButton("Player", surface: .player, frame: layout.playerTab)
            tabButton("Library", surface: .library, frame: layout.libraryTab)
            Rectangle()
                .fill(Theme.hairline)
                .frame(width: layout.nav.width - 24, height: 1)
                .offset(x: 12, y: layout.nav.maxY)
        }
    }

    private func tabButton(_ title: String, surface: Surface, frame: CGRect) -> some View {
        let selected = model.navigation.surface == surface
        return Button {
            model.send(surface == .library ? .showLibrary : .showPlayer)
        } label: {
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                Text(title)
                    .font(.system(size: 14, weight: selected ? .bold : .regular, design: .rounded))
                    .foregroundStyle(Theme.ink)
                Spacer(minLength: 0)
                Rectangle()
                    .fill(selected ? Theme.violet : Color.clear)
                    .frame(width: CGFloat(Measured.underlineWidth), height: CGFloat(Measured.underlineHeight))
            }
            .frame(width: frame.width, height: max(frame.height, CGFloat(Measured.minHit)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .frame(width: frame.width, height: frame.height)
        .offset(x: frame.minX, y: frame.minY)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func finishControl(layout: DeviceLayout) -> some View {
        let finish = model.navigation.settings.shell
        return ZStack(alignment: .topLeading) {
            Circle()
                .fill(Theme.shell(finish))
                .frame(width: 11, height: 11)
                .overlay(Circle().strokeBorder(Theme.ink.opacity(0.25), lineWidth: 1))
                .offset(x: 16, y: layout.finish.minY + (layout.finish.height - 11) / 2)
            Button(finish.title) { model.send(.openSettings) }
                .font(.system(size: 13, weight: .semibold, design: .rounded))
                .foregroundStyle(Theme.muted)
                .frame(width: layout.finish.width, height: layout.finish.height)
                .contentShape(Rectangle())
                .offset(x: layout.finish.minX, y: layout.finish.minY)
                .accessibilityLabel("\(finish.title). Change shell")
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: finish)
    }

    private var audioTypes: [UTType] {
        var types: [UTType] = [.mp3, .mpeg4Audio, .wav, .aiff, .audio]
        for ext in ["flac", "ogg", "opus", "aac"] {
            if let type = UTType(filenameExtension: ext) { types.append(type) }
        }
        return types
    }
}
