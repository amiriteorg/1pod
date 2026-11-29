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
                    .lineLimit(1)
                Text(summary(albums: albums))
                    .font(.system(size: 14, design: .rounded))
                    .foregroundStyle(Theme.muted)
                if !model.notice.isEmpty {
                    Text(model.notice)
                        .font(.system(size: 14, design: .rounded))
                        .foregroundStyle(Theme.ink)
                }
                if albums.isEmpty {
                    Text("Add a folder to start your album shelf.")
                        .font(.system(size: 16, design: .rounded))
                        .foregroundStyle(Theme.muted)
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 12) {
                            ForEach(Array(albums.enumerated()), id: \.offset) { _, album in
                                Button {
                                    model.send(.openAlbum(album.key))
                                } label: {
                                    VStack(alignment: .leading, spacing: 6) {
                                        SleeveArt(album: album.title, missing: !knownSleeve(album.title))
                                            .frame(width: coverSide, height: coverSide)
                                        Text(shownTitle(album.title))
                                            .font(.system(size: 14, weight: .semibold, design: .rounded))
                                            .foregroundStyle(Theme.ink)
                                            .lineLimit(1)
                                            .truncationMode(.tail)
                                        Text(shownArtist(album.artist))
                                            .font(.system(size: 12, design: .rounded))
                                            .foregroundStyle(Theme.muted)
                                            .lineLimit(1)
                                            .truncationMode(.tail)
                                    }
                                    .frame(width: coverSide, alignment: .leading)
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel(album.title)
                            }
                        }
                    }
                    VStack(spacing: 0) {
                        ForEach(model.tracks) { track in
                            Button {
                                model.send(.play(track.id))
                            } label: {
                                HStack(spacing: 10) {
                                    Text(track.format.label)
                                        .font(.system(size: 11, design: .monospaced))
                                        .foregroundStyle(Theme.muted)
                                        .frame(width: 36, alignment: .leading)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(shownTitle(track.title))
                                            .font(.system(size: 16, weight: .semibold, design: .rounded))
                                            .foregroundStyle(Theme.ink)
                                            .lineLimit(1)
                                            .truncationMode(.tail)
                                        Text(shownArtist(track.artist))
                                            .font(.system(size: 13, design: .rounded))
                                            .foregroundStyle(Theme.muted)
                                            .lineLimit(1)
                                            .truncationMode(.tail)
                                    }
                                    Spacer(minLength: 8)
                                }
                                .padding(.horizontal, 4)
                                .frame(minHeight: CGFloat(Measured.libraryRow))
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)
                            Rectangle().fill(Theme.hairline).frame(height: 1)
                        }
                    }
                }
                HStack(spacing: 8) {
                    Button("Add audio files") { model.showFileImporter = true }
                        .buttonStyle(.borderedProminent)
                        .tint(Theme.ink)
                        .frame(minHeight: CGFloat(Measured.minHit))
                    Button("Add folder") { model.showFolderImporter = true }
                        .buttonStyle(.bordered)
                        .tint(Theme.ink)
                        .frame(minHeight: CGFloat(Measured.minHit))
                }
                Button(model.navigation.collection == .owned ? "Open demo collection" : "Open my collection") {
                    model.send(.toggleCollection)
                }
                .frame(minHeight: CGFloat(Measured.minHit))
                .foregroundStyle(Theme.ink)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 18)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Theme.paper)
    }

    private var coverSide: CGFloat {
        CGFloat(Measured.libraryCover)
    }

    private func summary(albums: [Album]) -> String {
        let tracks = model.tracks.count
        let trackWord = tracks == 1 ? "track" : "tracks"
        let albumWord = albums.count == 1 ? "album" : "albums"
        let source = model.navigation.collection == .owned ? "On this device" : "LOCAL"
        return "\(tracks) \(trackWord) · \(albums.count) \(albumWord) · \(source)"
    }
}
