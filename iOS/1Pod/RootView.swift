import OnePodCore
import SwiftUI
import UniformTypeIdentifiers

/// The screen is the player. Nothing is drawn around it, and the system bars stay out of the way.
struct RootView: View {
    @Bindable var model: AppModel

    var body: some View {
        // The insets are read out here. A reader that ignores the safe area reports them as zero.
        GeometryReader { safe in
            let insets = safe.safeAreaInsets
            GeometryReader { geo in
                DeviceView(
                    model: model,
                    layout: DeviceLayout.measure(
                        canvas: geo.size,
                        safeTop: insets.top,
                        safeBottom: insets.bottom,
                        material: model.navigation.settings.material,
                        lowered: model.navigation.settings.lowered
                    )
                )
            }
            .ignoresSafeArea()
        }
        .background(Color.black)
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .sheet(isPresented: $model.showCloudSetup) { CloudSetupSheet(model: model) }
        .sheet(isPresented: $model.showServerSetup) { ServerSetupSheet(model: model) }
        .fileImporter(isPresented: $model.showFileImporter, allowedContentTypes: audioTypes, allowsMultipleSelection: true) { result in
            model.importPicked(result)
        }
        .fileImporter(isPresented: $model.showFolderImporter, allowedContentTypes: [.folder], allowsMultipleSelection: false) { result in
            model.importPicked(result)
        }
    }

    private var audioTypes: [UTType] {
        var types: [UTType] = [.mp3, .mpeg4Audio, .wav, .aiff, .audio]
        for ext in ["flac", "ogg", "opus", "aac"] {
            if let type = UTType(filenameExtension: ext) { types.append(type) }
        }
        return types
    }
}
