import OnePodCore
import SwiftUI

struct DeviceView: View {
    @Bindable var model: AppModel

    var body: some View {
        GeometryReader { geo in
            let landscape = geo.size.width > geo.size.height
            let shell = Theme.shell(model.navigation.settings.shell)
            ZStack {
                shell
                if landscape {
                    HStack(spacing: 18) {
                        lcd.frame(maxWidth: .infinity, maxHeight: .infinity)
                        wheel.frame(width: min(geo.size.height * 0.72, 320))
                    }
                    .padding(18)
                } else {
                    VStack(spacing: 18) {
                        lcd.frame(maxHeight: geo.size.height * 0.46)
                        wheel.frame(maxWidth: 320, maxHeight: geo.size.height * 0.42)
                    }
                    .padding(18)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
            .padding(landscape ? 12 : 20)
        }
    }

    private var lcd: some View {
        VStack(spacing: 0) {
            HStack {
                Text(model.isPlaying ? "▶" : "❚❚")
                    .accessibilityLabel(model.isPlaying ? "Playing" : "Paused")
                Text(model.navigation.page.title)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity)
                Text("LOCAL")
            }
            .font(.system(size: 13, weight: .semibold, design: .rounded))
            .foregroundStyle(Theme.lcdInk)
            .padding(.horizontal, 10)
            .frame(height: 28)
            .background(Theme.lcdTitle)
            screen
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(10)
                .background(Theme.lcdSurface)
        }
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .foregroundStyle(Theme.lcdInk)
    }

    @ViewBuilder
    private var screen: some View {
        switch model.navigation.page {
        case .nowPlaying:
            nowPlaying
        case .shelf(let index):
            shelf(index)
        default:
            menu
        }
    }

    private var nowPlaying: some View {
        let track = model.tracks.first { $0.id == model.navigation.selectedTrackID } ?? model.tracks.first
        return TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            VStack(alignment: .leading, spacing: 8) {
                if let track {
                    Text("\(positionLabel) of \(model.tracks.count)")
                        .font(.system(size: 12, design: .rounded))
                        .foregroundStyle(Theme.lcdSecondary)
                    Text(track.title).font(.system(size: 22, weight: .semibold, design: .rounded)).lineLimit(2)
                    Text(track.artist).font(.system(size: 15, design: .rounded))
                    Text(track.album).font(.system(size: 13, design: .rounded)).foregroundStyle(Theme.lcdSecondary)
                    HStack {
                        Text(clock(model.elapsed))
                        Spacer()
                        Text(model.duration > 0 ? "−" + clock(max(0, model.duration - model.elapsed)) : "–:––")
                    }
                    .font(.system(size: 13, weight: .medium, design: .monospaced))
                    Text(track.format.label).font(.system(size: 11, design: .rounded)).foregroundStyle(Theme.lcdSecondary)
                } else {
                    Text("Your collection is empty.")
                    Button("Add audio files") { model.send(.openImport) }
                }
            }
        }
    }

    private func shelf(_ index: Int) -> some View {
        let albums = groupAlbums(model.tracks)
        return VStack(alignment: .leading, spacing: 8) {
            if albums.isEmpty {
                Text("Add a folder to start your album shelf.")
                Button("Add audio files") { model.send(.openImport) }
            } else {
                let album = albums[min(index, albums.count - 1)]
                Text(album.title).font(.system(size: 22, weight: .semibold, design: .rounded)).lineLimit(2)
                Text(album.artist).foregroundStyle(Theme.lcdSecondary)
                Text(String(format: "%02d / %02d", min(index, albums.count - 1) + 1, albums.count))
                    .font(.system(size: 13, design: .monospaced))
                Button("Open album") { model.send(.select) }
                    .accessibilityLabel(album.title)
            }
        }
    }

    private var menu: some View {
        let rows = menuRows(
            page: model.navigation.page,
            tracks: model.tracks,
            collection: model.navigation.collection,
            settings: model.navigation.settings
        )
        return VStack(alignment: .leading, spacing: 0) {
            if rows.isEmpty {
                Text("Your collection is empty.")
            } else {
                ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                    Button {
                        model.send(.wheel(index - model.navigation.page.index))
                        model.send(.select)
                    } label: {
                        HStack {
                            Text(row.title).lineLimit(1)
                            Spacer()
                            Text(row.hint).foregroundStyle(index == model.navigation.page.index ? Theme.lcdSurface : Theme.lcdSecondary)
                        }
                        .font(.system(size: 16, design: .rounded))
                        .padding(.horizontal, 8)
                        .frame(minHeight: 44)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(index == model.navigation.page.index ? Theme.lcdSelection : Color.clear)
                        .foregroundStyle(index == model.navigation.page.index ? Theme.lcdSurface : Theme.lcdInk)
                    }
                    .buttonStyle(.plain)
                }
                Spacer(minLength: 0)
                HStack {
                    Text(model.navigation.collection == .owned ? "My collection" : "Demo collection")
                    Spacer()
                    Text("\(min(model.navigation.page.index + 1, rows.count)) / \(rows.count)")
                }
                .font(.system(size: 12, design: .rounded))
                .foregroundStyle(Theme.lcdSecondary)
            }
        }
    }

    private var wheel: some View {
        WheelView(
            onSteps: { model.wheelSteps($0) },
            onMenu: { model.send(.menu) },
            onPrevious: { model.send(.previous) },
            onNext: { model.send(.next) },
            onPlay: { model.send(.playPause) },
            onSelect: { model.send(.select) }
        )
    }

    private var positionLabel: String {
        let ids = model.tracks.map(\.id)
        guard let id = model.navigation.selectedTrackID, let index = ids.firstIndex(of: id) else { return "0" }
        return "\(index + 1)"
    }
}
