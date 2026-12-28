import OnePodCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The screen is the player. Nothing is drawn around it, and the system bars stay out of the way.
struct RootView: View {
    @Bindable var model: AppModel

    /// What the keyboard covers, measured from the bottom edge of the screen. Zero while it is down.
    @State private var keyboard: CGFloat = 0

    var body: some View {
        // The insets are read out here. A reader that ignores the safe area reports them as zero.
        GeometryReader { safe in
            let insets = safe.safeAreaInsets
            GeometryReader { geo in
                let settings = model.navigation.settings
                let layout = DeviceLayout.measure(
                    canvas: geo.size,
                    safeTop: insets.top,
                    safeBottom: insets.bottom,
                    material: settings.material
                )
                let seat = DeviceLayout.measure(
                    canvas: geo.size,
                    safeTop: insets.top,
                    safeBottom: max(insets.bottom, keyboard),
                    material: settings.material,
                    lowered: settings.lowered
                )
                // The player is laid out in one place and at one size, and moved from there whole.
                DeviceView(model: model, layout: layout, place: layout.place(at: seat))
            }
            .ignoresSafeArea()
        }
        .ignoresSafeArea(.keyboard)
        // Told before the keyboard moves, so the player sets off with it. A keyboard for one of the
        // sheets is not the player's to answer.
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillChangeFrameNotification)) { notice in
            guard let end = notice.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect,
                  let screen = notice.object as? UIScreen else { return }
            keyboard = model.wantsKeyboard ? max(0, screen.bounds.maxY - end.minY) : 0
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            keyboard = 0
        }
        .background(Color.black)
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .sheet(isPresented: $model.showCloudSetup) { CloudSetupSheet(model: model) }
        .sheet(isPresented: $model.showServerSetup) { ServerSetupSheet(model: model) }
        .sheet(isPresented: $model.showLyricsSetup) { LyricsSetupSheet(model: model) }
        .sheet(isPresented: $model.showBookSetup) { BookSetupSheet(model: model) }
        .sheet(item: Binding(get: { model.links.asked }, set: { if $0 == nil { model.links.cancel() }; model.links.asked = $0 })) { LinkSheet(model: model, request: $0) }
        .sheet(item: $model.sharing) { ShareSheet(file: $0) }
        .onOpenURL { model.opened($0) }
        // Naming a playlist with a click wheel would be unkind, so the keyboard does it.
        .alert("Rename Playlist", isPresented: Binding(get: { model.renamingPlaylist != nil }, set: { if !$0 { model.renamingPlaylist = nil } })) {
            TextField("Name", text: $model.renameText)
            Button("Rename") { model.finishRename() }
            Button("Cancel", role: .cancel) { model.renamingPlaylist = nil }
        }
        .fileImporter(isPresented: $model.showFileImporter, allowedContentTypes: model.importAsAudiobook ? audioTypes : audioTypes + listTypes, allowsMultipleSelection: true) { result in
            model.importPicked(result, asAudiobook: model.importAsAudiobook)
        }
        .fileImporter(isPresented: $model.showFolderImporter, allowedContentTypes: [.folder], allowsMultipleSelection: false) { result in
            model.importPicked(result, asAudiobook: model.importAsAudiobook)
        }
    }

    /// Playlists and lists of podcasts, which are added like songs.
    private var listTypes: [UTType] {
        [.m3uPlaylist] + ["m3u", "m3u8", "opml"].compactMap { UTType(filenameExtension: $0) }
    }

    private var audioTypes: [UTType] {
        var types: [UTType] = [.mp3, .mpeg4Audio, .wav, .aiff, .audio]
        for ext in ["m4b", "flac", "ogg", "opus", "aac"] {
            if let type = UTType(filenameExtension: ext) { types.append(type) }
        }
        return types
    }
}
