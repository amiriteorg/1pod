import OnePodCore
import SwiftUI

struct LibraryView: View {
    @Bindable var model: AppModel

    var body: some View {
        let albums = groupAlbums(model.tracks)
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(model.navigation.collection == .owned ? "My collection" : "Demo collection")
                    .font(.system(size: 28, weight: .semibold, design: .rounded))
                    .foregroundStyle(Theme.ink)
                Text("\(model.tracks.count) tracks · \(albums.count) albums · LOCAL")
                    .font(.system(size: 14, design: .rounded))
                    .foregroundStyle(Theme.ink.opacity(0.7))
                if !model.notice.isEmpty {
                    Text(model.notice)
                        .font(.system(size: 14, design: .rounded))
                        .foregroundStyle(Theme.ink)
                }
                HStack {
                    Button("Add audio files") { model.showFileImporter = true }
                    Button("Add folder") { model.showFolderImporter = true }
                }
                .buttonStyle(.bordered)
                .controlSize(.large)
                Button(model.navigation.collection == .owned ? "Open demo collection" : "Open my collection") {
                    model.send(.toggleCollection)
                }
                .buttonStyle(.bordered)
                if albums.isEmpty {
                    Text("Add a folder to start your album shelf.")
                        .foregroundStyle(Theme.ink.opacity(0.75))
                } else {
                    ForEach(Array(albums.enumerated()), id: \.offset) { _, album in
                        Button {
                            model.send(.openAlbum(album.key))
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(album.title)
                                    .font(.system(size: 18, weight: .semibold, design: .rounded))
                                Text("\(album.artist) · \(album.tracks.count)")
                                    .font(.system(size: 14, design: .rounded))
                                    .foregroundStyle(Theme.ink.opacity(0.7))
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(12)
                            .background(Theme.lcdSurface)
                            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(Theme.lcdInk)
                    }
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Theme.paper)
    }
}
