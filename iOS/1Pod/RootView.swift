import OnePodCore
import SwiftUI
import UniformTypeIdentifiers

struct RootView: View {
    @Bindable var model: AppModel

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                surfaceButton("Player", surface: .player)
                surfaceButton("Library", surface: .library)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity)
            .background(Theme.paper)
            if model.navigation.surface == .library {
                LibraryView(model: model)
            } else {
                DeviceView(model: model)
                    .background(Theme.paper)
            }
        }
        .background(Theme.paper)
        .fileImporter(isPresented: $model.showFileImporter, allowedContentTypes: audioTypes, allowsMultipleSelection: true) { result in
            model.importPicked(result)
        }
        .fileImporter(isPresented: $model.showFolderImporter, allowedContentTypes: [.folder], allowsMultipleSelection: false) { result in
            model.importPicked(result)
        }
    }

    private func surfaceButton(_ title: String, surface: Surface) -> some View {
        Button(title) {
            model.send(surface == .library ? .showLibrary : .showPlayer)
        }
        .buttonStyle(.borderedProminent)
        .tint(model.navigation.surface == surface ? Theme.violet : Theme.ink.opacity(0.45))
        .frame(minHeight: 44)
    }

    private var audioTypes: [UTType] {
        var types: [UTType] = [.mp3, .mpeg4Audio, .wav, .aiff, .audio]
        for ext in ["flac", "ogg", "opus", "aac"] {
            if let type = UTType(filenameExtension: ext) { types.append(type) }
        }
        return types
    }
}
