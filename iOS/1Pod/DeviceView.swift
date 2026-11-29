import OnePodCore
import SwiftUI

struct DeviceView: View {
    @Bindable var model: AppModel
    var layout: DeviceLayout
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let localLCD = layout.lcd.offsetBy(dx: -layout.faceplate.minX, dy: -layout.faceplate.minY)
        let localWheel = layout.wheel.offsetBy(dx: -layout.faceplate.minX, dy: -layout.faceplate.minY)
        ZStack(alignment: .topLeading) {
            shell
            lcd
                .frame(width: localLCD.width, height: localLCD.height, alignment: .topLeading)
                .offset(x: localLCD.minX, y: localLCD.minY)
            wheel
                .frame(width: localWheel.width, height: localWheel.height)
                .offset(x: localWheel.minX, y: localWheel.minY)
        }
        .frame(width: layout.faceplate.width, height: layout.faceplate.height, alignment: .topLeading)
        .clipShape(
            RoundedRectangle(
                cornerRadius: layout.landscape ? 21 : layout.faceplate.width * CGFloat(Measured.cornerRatio),
                style: .continuous
            )
        )
    }

    private var shell: some View {
        let finish = model.navigation.settings.shell
        let radius = layout.landscape ? 21 : layout.faceplate.width * CGFloat(Measured.cornerRatio)
        return ZStack {
            RoundedRectangle(cornerRadius: radius, style: .continuous).fill(Theme.board)
            CircuitBoard()
                .stroke(Theme.copper.opacity(0.45), lineWidth: 1)
                .padding(10)
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .fill(Theme.shellFill(finish))
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .strokeBorder(Theme.shell(finish), lineWidth: layout.landscape ? 5 : max(4, layout.faceplate.width * 0.018))
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: finish)
    }

    private var lcd: some View {
        let height = layout.lcd.height
        let status = height * CGFloat(Measured.statusH / Measured.lcdH)
        return VStack(spacing: 0) {
            statusStrip.frame(height: max(22, status))
            screen
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(.horizontal, 8)
                .padding(.vertical, 6)
                .background(Theme.lcdSurface)
        }
        .background(Theme.lcdSurface)
        .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 4, style: .continuous).strokeBorder(Theme.lcdRule, lineWidth: 1))
        .foregroundStyle(Theme.lcdInk)
    }

    private var statusStrip: some View {
        HStack(spacing: 6) {
            Text(model.isPlaying ? "▶" : "❚❚")
                .accessibilityLabel(model.isPlaying ? "Playing" : "Paused")
            Text(model.navigation.page.title)
                .lineLimit(1)
                .truncationMode(.tail)
                .frame(maxWidth: .infinity)
            if model.navigation.settings.clicks {
                Circle()
                    .fill(Theme.lcdSecondary)
                    .frame(width: 6, height: 6)
                    .accessibilityLabel("Click sound on")
            }
            Text("LOCAL")
                .font(.system(size: 9, weight: .bold, design: .monospaced))
        }
        .font(.system(size: 13, weight: .semibold, design: .rounded))
        .foregroundStyle(Theme.lcdInk)
        .padding(.horizontal, 8)
        .background(Theme.lcdTitle)
        .overlay(alignment: .bottom) { Rectangle().fill(Theme.lcdRule).frame(height: 1) }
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
        let accent = model.navigation.settings.lcd
        let coverSide = layout.lcd.width * CGFloat(Measured.coverSide / Measured.lcdW)
        return TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            if let track {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("\(positionLabel) of \(model.tracks.count)")
                        Spacer()
                        Text(track.format.label)
                    }
                    .font(.system(size: 11, weight: .semibold, design: .rounded))
                    .foregroundStyle(Theme.lcdSecondary)
                    HStack(alignment: .center, spacing: 8) {
                        SleeveArt(album: track.album, missing: !knownSleeve(track.album))
                            .frame(width: coverSide, height: coverSide)
                            .accessibilityLabel(knownSleeve(track.album) ? track.album : "Missing cover")
                        VStack(alignment: .leading, spacing: 3) {
                            Text(shownTitle(track.title))
                                .font(.system(size: 20, weight: .semibold, design: .rounded))
                                .lineLimit(1)
                                .truncationMode(.tail)
                                .accessibilityLabel(shownTitle(track.title))
                            Text(shownArtist(track.artist))
                                .font(.system(size: 15, design: .rounded))
                                .lineLimit(1)
                                .truncationMode(.tail)
                            Text(shownTitle(track.album))
                                .font(.system(size: 13, design: .rounded))
                                .foregroundStyle(Theme.lcdSecondary)
                                .lineLimit(1)
                                .truncationMode(.tail)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    Spacer(minLength: 0)
                    HStack {
                        Text(clock(model.elapsed))
                        Spacer()
                        Text(model.duration > 0 ? "−" + clock(max(0, model.duration - model.elapsed)) : "–:––")
                    }
                    .font(.system(size: 13, weight: .semibold, design: .monospaced))
                    progressBar(accent: accent)
                }
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Your collection is empty.")
                        .font(.system(size: 16, design: .rounded))
                    lcdButton("Add audio files") { model.send(.openImport) }
                }
            }
        }
    }

    private func progressBar(accent: LCDAccent) -> some View {
        let fraction = model.duration > 0 ? min(1, max(0, model.elapsed / model.duration)) : 0
        return GeometryReader { geo in
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: 2).fill(Theme.lcdRule)
                RoundedRectangle(cornerRadius: 1).fill(Theme.lcdTitle)
                    .padding(1)
                RoundedRectangle(cornerRadius: 1)
                    .fill(Theme.progress(accent))
                    .padding(1)
                    .frame(width: max(0, (geo.size.width - 2) * fraction))
            }
        }
        .frame(height: 9)
        .accessibilityLabel("Playback position")
        .accessibilityValue(clock(model.elapsed))
    }

    private func shelf(_ index: Int) -> some View {
        let albums = groupAlbums(model.tracks)
        return VStack(alignment: .leading, spacing: 8) {
            if albums.isEmpty {
                Text("Add a folder to start your album shelf.")
                    .font(.system(size: 16, design: .rounded))
                lcdButton("Add audio files") { model.send(.openImport) }
            } else {
                let safe = min(index, albums.count - 1)
                let album = albums[safe]
                sleeveRow(albums: albums, index: safe)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                HStack(alignment: .firstTextBaseline) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(shownTitle(album.title))
                            .font(.system(size: 16, weight: .semibold, design: .rounded))
                            .lineLimit(1)
                            .truncationMode(.tail)
                        Text(shownArtist(album.artist))
                            .font(.system(size: 13, design: .rounded))
                            .foregroundStyle(Theme.lcdSecondary)
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                    Spacer()
                    Text(String(format: "%02d / %02d", safe + 1, albums.count))
                        .font(.system(size: 12, design: .monospaced))
                        .foregroundStyle(Theme.lcdSecondary)
                }
                lcdButton("Open album") { model.send(.select) }
                    .accessibilityLabel(album.title)
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: index)
    }

    @ViewBuilder
    private func sleeveRow(albums: [Album], index: Int) -> some View {
        let side = min(layout.lcd.width * 0.42, layout.lcd.height * 0.55)
        if reduceMotion || albums.count < 2 {
            SleeveArt(album: albums[index].title, missing: !knownSleeve(albums[index].title))
                .frame(width: side, height: side)
                .frame(maxWidth: .infinity)
        } else {
            let before = albums[(index - 1 + albums.count) % albums.count]
            let after = albums[(index + 1) % albums.count]
            HStack(spacing: 8) {
                SleeveArt(album: before.title, missing: !knownSleeve(before.title))
                    .frame(width: side * 0.72, height: side * 0.72)
                    .opacity(0.85)
                SleeveArt(album: albums[index].title, missing: !knownSleeve(albums[index].title))
                    .frame(width: side, height: side)
                SleeveArt(album: after.title, missing: !knownSleeve(after.title))
                    .frame(width: side * 0.72, height: side * 0.72)
                    .opacity(0.85)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private var menu: some View {
        let rows = menuRows(
            page: model.navigation.page,
            tracks: model.tracks,
            collection: model.navigation.collection,
            settings: model.navigation.settings
        )
        let accent = model.navigation.settings.lcd
        return VStack(alignment: .leading, spacing: 0) {
            if rows.isEmpty {
                Text("Your collection is empty.")
                    .font(.system(size: 16, design: .rounded))
                lcdButton("Add audio files") { model.send(.openImport) }
            } else {
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                            Button {
                                model.send(.wheel(index - model.navigation.page.index))
                                model.send(.select)
                            } label: {
                                HStack {
                                    Text(shownTitle(row.title))
                                        .lineLimit(1)
                                        .truncationMode(.tail)
                                    Spacer(minLength: 8)
                                    Text(row.hint)
                                        .lineLimit(1)
                                        .foregroundStyle(index == model.navigation.page.index ? Theme.lcdSurface : Theme.lcdSecondary)
                                }
                                .font(.system(size: 16, design: .rounded))
                                .padding(.horizontal, 8)
                                .frame(minHeight: CGFloat(Measured.minHit))
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(index == model.navigation.page.index ? Theme.selection(accent) : Color.clear)
                                .foregroundStyle(index == model.navigation.page.index ? Theme.lcdSurface : Theme.lcdInk)
                            }
                            .buttonStyle(.plain)
                            Rectangle().fill(Theme.lcdRule).frame(height: 1)
                        }
                    }
                }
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
        ZStack {
            WheelView(
                onSteps: { model.wheelSteps($0) },
                onMenu: { model.send(.menu) },
                onPrevious: { model.send(.previous) },
                onNext: { model.send(.next) },
                onPlay: { model.send(.playPause) },
                onSelect: { model.send(.select) }
            )
            if let tint = Theme.wheelTint(model.navigation.settings.wheel) {
                Circle()
                    .strokeBorder(tint, lineWidth: layout.wheel.width * 0.16)
                    .padding(layout.wheel.width * 0.08)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
    }

    private func lcdButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(title, action: action)
            .buttonStyle(.plain)
            .font(.system(size: 16, weight: .semibold, design: .rounded))
            .underline()
            .foregroundStyle(Theme.selection(model.navigation.settings.lcd))
            .frame(minHeight: CGFloat(Measured.minHit), alignment: .leading)
    }

    private var positionLabel: String {
        let ids = model.tracks.map(\.id)
        guard let id = model.navigation.selectedTrackID, let index = ids.firstIndex(of: id) else { return "0" }
        return "\(index + 1)"
    }
}

struct SleeveArt: View {
    var album: String
    var missing: Bool

    var body: some View {
        Group {
            if missing {
                GrooveCover()
            } else {
                knownCover(album)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 2, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 2, style: .continuous).strokeBorder(Theme.lcdRule, lineWidth: 1))
    }

    @ViewBuilder
    private func knownCover(_ album: String) -> some View {
        switch album {
        case "Soft Relay":
            ZStack {
                LinearGradient(colors: [Color(red: 0.93, green: 0.78, blue: 0.55), Theme.violet.opacity(0.85)], startPoint: .top, endPoint: .bottom)
                Circle().stroke(Theme.paper.opacity(0.7), lineWidth: 8).padding(18)
                Circle().fill(Theme.paper.opacity(0.85)).frame(width: 18, height: 18)
            }
        case "Crosslight":
            ZStack {
                LinearGradient(colors: [Color(red: 0.96, green: 0.93, blue: 0.88), Color(red: 0.55, green: 0.32, blue: 0.38)], startPoint: .topLeading, endPoint: .bottomTrailing)
                VStack(spacing: 3) {
                    ForEach(0..<8, id: \.self) { _ in
                        Rectangle().fill(Color(red: 0.21, green: 0.12, blue: 0.16).opacity(0.85)).frame(height: 2)
                    }
                }
                .padding(10)
            }
        case "Tidal Forms":
            ZStack {
                LinearGradient(colors: [Color(red: 0.16, green: 0.28, blue: 0.34), Color(red: 0.55, green: 0.76, blue: 0.72)], startPoint: .top, endPoint: .bottom)
                WaveCover().stroke(Theme.paper.opacity(0.8), lineWidth: 2).padding(8)
            }
        default:
            GrooveCover()
        }
    }
}

func knownSleeve(_ album: String) -> Bool {
    album == "Soft Relay" || album == "Crosslight" || album == "Tidal Forms"
}

private struct GrooveCover: View {
    var body: some View {
        ZStack {
            Theme.lcdTitle
            ForEach(1..<6, id: \.self) { ring in
                Circle()
                    .stroke(Theme.lcdRule, lineWidth: 2)
                    .padding(CGFloat(ring) * 7)
            }
            Circle().fill(Theme.lcdInk.opacity(0.8)).frame(width: 10, height: 10)
        }
        .accessibilityLabel("Missing cover")
    }
}

private struct WaveCover: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let bands = 4
        for band in 0..<bands {
            let y = rect.minY + rect.height * (CGFloat(band) + 0.5) / CGFloat(bands)
            path.move(to: CGPoint(x: rect.minX, y: y))
            path.addQuadCurve(
                to: CGPoint(x: rect.midX, y: y - 8),
                control: CGPoint(x: rect.width * 0.25, y: y + 10)
            )
            path.addQuadCurve(
                to: CGPoint(x: rect.maxX, y: y),
                control: CGPoint(x: rect.width * 0.75, y: y - 16)
            )
        }
        return path
    }
}

private struct CircuitBoard: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let rows = 7
        for row in 0..<rows {
            let y = rect.minY + rect.height * CGFloat(row) / CGFloat(rows - 1)
            path.move(to: CGPoint(x: rect.minX, y: y))
            path.addLine(to: CGPoint(x: rect.maxX, y: y))
        }
        path.move(to: CGPoint(x: rect.midX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
        path.move(to: CGPoint(x: rect.width * 0.2, y: rect.height * 0.3))
        path.addLine(to: CGPoint(x: rect.width * 0.8, y: rect.height * 0.72))
        return path
    }
}
