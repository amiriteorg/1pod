import OnePodCore
import SwiftUI
import UIKit

/// Sizes for everything drawn on the LCD, scaled from the 326-wide master screen.
struct LCDMetrics: Equatable {
    var size: CGSize
    var unit: CGFloat
    var title: CGFloat
    var rows: Int
    var row: CGFloat

    init(size: CGSize) {
        self.size = size
        unit = size.width / CGFloat(Measured.lcdW)
        title = max(24, (CGFloat(Measured.statusH) * unit * 0.86).rounded())
        let free = max(0, size.height - title)
        rows = max(4, Int((free / (CGFloat(Measured.menuRow) * unit)).rounded()))
        row = free / CGFloat(rows)
    }

    var body: CGSize { CGSize(width: size.width, height: max(0, size.height - title)) }

    /// First visible row. The highlight moves inside the window and only pushes it at the edges.
    static func window(previous: Int, selection: Int, visible: Int, count: Int) -> Int {
        var top = previous
        if selection < top { top = selection }
        if selection > top + visible - 1 { top = selection - visible + 1 }
        return max(0, min(top, max(0, count - visible)))
    }
}

extension Page {
    /// Which screen this is, ignoring the highlighted row. A change here slides the LCD.
    var screen: String {
        switch self {
        case .home: return "home"
        case .shelf: return "shelf"
        case .album(let key, _): return "album/\(key.artist)/\(key.title)"
        case .songs: return "songs"
        case .artists: return "artists"
        case .artist(let name, _): return "artist/\(name)"
        case .folders: return "folders"
        case .folder(let name, _): return "folder/\(name)"
        case .settings: return "settings"
        case .importMusic: return "import"
        case .extras: return "extras"
        case .extra(let app): return "extra/\(app.rawValue)"
        case .podcasts: return "podcasts"
        case .podcastSearch: return "podcasts/search"
        case .podcastShow(let show, _): return "podcasts/\(show.feed)"
        case .search: return "search"
        case .playlists: return "playlists"
        case .playlist(let kind, _): return "playlist/\(kind.rawValue)"
        case .artistInfo(let name): return "artist-info/\(name)"
        case .about: return "about"
        case .cloud(let path, _): return "cloud/\(path)"
        case .server(let place, _): return "server/\(place.key)"
        case .icons: return "icons"
        case .nowPlaying: return "now"
        }
    }
}

struct LCDScreens: View {
    @Bindable var model: AppModel
    var size: CGSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var leaving: Page?
    @State private var slide: CGFloat = 1
    @State private var forward = true
    @State private var windows: [String: Int] = [:]
    @State private var banner = ""
    @State private var bannerTask: Task<Void, Never>?

    var body: some View {
        let metrics = LCDMetrics(size: size)
        let page = model.navigation.page
        VStack(spacing: 0) {
            titleBar(metrics, page: page)
            ZStack(alignment: .topLeading) {
                if let leaving {
                    screen(leaving, metrics)
                        .offset(x: (forward ? -1 : 1) * slide * size.width)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                screen(page, metrics)
                    .offset(x: (forward ? 1 : -1) * (1 - slide) * size.width)
            }
            .frame(width: metrics.body.width, height: metrics.body.height, alignment: .topLeading)
            .clipped()
        }
        .frame(width: size.width, height: size.height, alignment: .top)
        .foregroundStyle(Theme.lcdInk)
        .overlay(alignment: .bottom) { bannerView(metrics) }
        .onChange(of: page) { old, new in
            remember(new, metrics)
            guard old.screen != new.screen else { return }
            forward = model.forward
            guard !reduceMotion else {
                leaving = nil
                slide = 1
                return
            }
            leaving = old
            slide = 0
            withAnimation(.timingCurve(0.3, 0, 0.2, 1, duration: 0.3)) {
                slide = 1
            } completion: {
                if slide == 1 { leaving = nil }
            }
        }
        .onChange(of: model.notice) { _, text in show(text) }
        .onAppear { show(model.notice) }
    }

    // MARK: Title bar

    private func titleBar(_ m: LCDMetrics, page: Page) -> some View {
        // A short step, so a title on its way in or out never crosses the play mark or the battery.
        let travel = size.width * 0.12
        return ZStack {
            LinearGradient(
                stops: [
                    .init(color: Color.white.opacity(0.95), location: 0),
                    .init(color: Theme.lcdTitle, location: 0.55),
                    .init(color: Theme.lcdTitle.opacity(0.82), location: 1),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .background(Theme.lcdRule)
            ZStack {
                if let leaving {
                    // The old title is gone before the new one shows. Crossing, the two read as
                    // one smeared word in the middle of the bar.
                    title(leaving.title, m)
                        .offset(x: (forward ? -1 : 1) * slide * travel)
                        .opacity(Double(1 - slide))
                        .transaction { if $0.animation != nil { $0.animation = .easeOut(duration: 0.13) } }
                        .accessibilityHidden(true)
                }
                title(model.rating ? "Rating" : page.title, m)
                    .offset(x: (forward ? 1 : -1) * (1 - slide) * travel)
                    .opacity(Double(slide))
                    .transaction { if $0.animation != nil { $0.animation = .easeOut(duration: 0.15).delay(0.14) } }
            }
            .padding(.horizontal, 74 * m.unit)
            HStack(spacing: 5 * m.unit) {
                PlayStateGlyph(playing: model.isPlaying)
                    .fill(Theme.selection(model.navigation.settings.lcd))
                    .frame(width: 13 * m.unit, height: 13 * m.unit)
                    .accessibilityLabel(model.isPlaying ? "Playing" : "Paused")
                Spacer(minLength: 0)
                if model.navigation.settings.clicks {
                    Circle()
                        .fill(Theme.lcdSecondary)
                        .frame(width: 5 * m.unit, height: 5 * m.unit)
                        .accessibilityLabel("Click sound on")
                }
                // Where the sound comes from: the phone, the listener's own music server, or a radio station.
                Text(model.source)
                    .font(.system(size: 8.5 * m.unit, weight: .bold, design: .monospaced))
                    .foregroundStyle(Theme.lcdSecondary)
                BatteryGlyph(level: model.battery)
                    .frame(width: 24 * m.unit, height: 11 * m.unit)
                    .accessibilityLabel("Battery \(Int((model.battery * 100).rounded())) percent")
            }
            .padding(.horizontal, 8 * m.unit)
        }
        .frame(width: size.width, height: m.title)
        .clipped()
        .overlay(alignment: .bottom) { Rectangle().fill(Theme.lcdRule).frame(height: 1) }
    }

    private func title(_ text: String, _ m: LCDMetrics) -> some View {
        Text(shownTitle(text))
            .font(.lcd(15 * m.unit))
            .lineLimit(1)
            .truncationMode(.tail)
            .foregroundStyle(Theme.lcdInk)
    }

    // MARK: Screens

    @ViewBuilder
    private func screen(_ page: Page, _ m: LCDMetrics) -> some View {
        Group {
            switch page {
            case .nowPlaying(let seek):
                nowPlaying(m, seek: seek)
            case .shelf(let index):
                ShelfScreen(model: model, metrics: m, index: index)
            case .extra(let app):
                ExtraScreen(model: model, app: app, metrics: m)
            case .podcastSearch(let index):
                SearchScreen(
                    metrics: m,
                    accent: model.navigation.settings.lcd,
                    placeholder: "Search podcasts",
                    query: model.podcasts.query,
                    keyIndex: model.podcasts.keyIndex,
                    index: index,
                    results: model.podcasts.results.map { LCDRow(title: $0.title, hint: $0.author, thumb: .image(model.podcasts.cover(for: $0.feed))) },
                    note: model.podcasts.searching ? "Searching…"
                        : model.podcasts.searchNote.isEmpty ? "Turn the wheel to pick letters.\nPress the center to type one." : model.podcasts.searchNote,
                    onQueryTap: { model.wantsKeyboard = true },
                    onPick: { pick(result: $0) }
                )
            case .search(let index):
                SearchScreen(
                    metrics: m,
                    accent: model.navigation.settings.lcd,
                    placeholder: "Search songs",
                    query: model.songQuery,
                    keyIndex: model.songKey,
                    index: index,
                    results: model.songResults.map { LCDRow(title: $0.title, hint: shownArtist($0.artist)) },
                    note: model.songQuery.trimmingCharacters(in: .whitespaces).isEmpty
                        ? "Title, artist, album or folder.\nTurn the wheel to pick letters." : "Nothing matches.",
                    onQueryTap: { model.wantsKeyboard = true },
                    onPick: { pick(result: $0) }
                )
            case .artistInfo(let name):
                ArtistInfoScreen(model: model, name: name, metrics: m)
            case .about:
                AboutScreen(metrics: m)
            default:
                menu(page, m)
            }
        }
        .frame(width: m.body.width, height: m.body.height, alignment: .topLeading)
        .background(Theme.lcdSurface)
    }

    private func menu(_ page: Page, _ m: LCDMetrics) -> some View {
        let rows = model.rows(for: page)
        let top = LCDMetrics.window(
            previous: windows[page.screen] ?? 0,
            selection: page.index,
            visible: m.rows,
            count: rows.count
        )
        let live = page.screen == model.navigation.page.screen
        return Group {
            if rows.isEmpty {
                emptyCollection(m, line: "Your collection is empty.")
            } else {
                HStack(spacing: 0) {
                    VStack(spacing: 0) {
                        ForEach(Array(rows.enumerated()).dropFirst(top).prefix(m.rows), id: \.offset) { index, row in
                            Button {
                                guard live else { return }
                                model.send(.wheel(index - model.navigation.page.index))
                                model.send(.select)
                            } label: {
                                LCDRowView(row: row, selected: index == page.index, accent: model.navigation.settings.lcd, metrics: m)
                            }
                            .buttonStyle(.plain)
                        }
                        Spacer(minLength: 0)
                    }
                    if rows.count > m.rows {
                        ScrollGauge(top: top, visible: m.rows, count: rows.count, accent: model.navigation.settings.lcd)
                            .frame(width: 9 * m.unit)
                            .padding(.vertical, 3 * m.unit)
                            .padding(.trailing, 2 * m.unit)
                    }
                }
            }
        }
    }

    private func emptyCollection(_ m: LCDMetrics, line: String) -> some View {
        VStack(alignment: .leading, spacing: 6 * m.unit) {
            Text(line)
                .font(.lcd(15 * m.unit, strong: false))
            Button("Add audio files") { model.send(.openImport) }
                .buttonStyle(.plain)
                .font(.lcd(15 * m.unit))
                .underline()
                .foregroundStyle(Theme.selection(model.navigation.settings.lcd))
                .frame(minHeight: CGFloat(Measured.minHit), alignment: .leading)
        }
        .padding(12 * m.unit)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // MARK: Now Playing

    private func nowPlaying(_ m: LCDMetrics, seek: Bool) -> some View {
        let track = model.shownTrack
        // The master cover is 105 on a 242-tall screen. A taller glass gives it the same share.
        let side = max(CGFloat(Measured.coverSide) * m.unit, m.size.height * CGFloat(Measured.coverSide / Measured.lcdH) * 1.06)
        return Group {
            if let track {
                VStack(alignment: .leading, spacing: 0) {
                    HStack {
                        Text("\(position(of: track)) of \(model.playingList.count)")
                        Spacer()
                        if model.stars(for: track) > 0, !model.rating {
                            StarRow(stars: model.stars(for: track), accent: model.navigation.settings.lcd)
                                .frame(width: 62 * m.unit, height: 11 * m.unit)
                            Spacer()
                        }
                        Text(track.id.isRadio ? "LIVE" : track.format.label)
                    }
                    .font(.lcd(11.5 * m.unit))
                    .foregroundStyle(Theme.lcdSecondary)
                    Spacer(minLength: 4 * m.unit)
                    HStack(alignment: .center, spacing: 12 * m.unit) {
                        let cover = model.cover(for: track)
                        SleeveArt(album: track.album, missing: !knownSleeve(track.album), image: cover)
                            .frame(width: side, height: side)
                            .shadow(color: Theme.lcdInk.opacity(0.28), radius: 2.5 * m.unit, x: 0, y: 1.5 * m.unit)
                            .accessibilityLabel(cover != nil || knownSleeve(track.album) ? track.album : "Missing cover")
                        VStack(alignment: .leading, spacing: 5 * m.unit) {
                            SlidingText(text: shownTitle(track.title), font: .lcd(18 * m.unit), active: true, unit: m.unit, place: "now/title")
                            SlidingText(text: track.id.isRadio && !model.radioTitle.isEmpty ? model.radioTitle : shownArtist(track.artist), font: .lcd(14.5 * m.unit, strong: false), active: true, unit: m.unit, place: "now/artist")
                            SlidingText(text: shownTitle(track.album), font: .lcd(13 * m.unit, strong: false), active: true, unit: m.unit, place: "now/album")
                                .foregroundStyle(Theme.lcdSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    Spacer(minLength: 4 * m.unit)
                    if model.rating {
                        StarRow(stars: model.stars(for: track), accent: model.navigation.settings.lcd)
                            .frame(width: 150 * m.unit, height: 26 * m.unit)
                            .frame(maxWidth: .infinity)
                            .frame(height: 13 * m.unit + 5 * m.unit + 17 * m.unit)
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel("Rating")
                            .accessibilityValue("\(model.stars(for: track)) of 5 stars")
                    } else {
                        PlayheadBar(
                            fraction: model.duration > 0 ? min(1, max(0, model.elapsed / model.duration)) : 0,
                            seeking: seek,
                            accent: model.navigation.settings.lcd
                        )
                        .frame(height: 13 * m.unit)
                        // A live stream has no length to be part way through.
                        .opacity(track.id.isRadio ? 0 : 1)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: seek)
                        .accessibilityLabel("Playback position")
                        .accessibilityValue(clock(model.elapsed))
                        HStack {
                            Text(clock(model.elapsed))
                            Spacer()
                            Text(track.id.isRadio ? "On air" : model.duration > 0 ? "−" + clock(max(0, model.duration - model.elapsed)) : "–:––")
                        }
                        .font(.lcd(13.5 * m.unit).monospacedDigit())
                        .padding(.top, 5 * m.unit)
                        .frame(height: 17 * m.unit + 5 * m.unit, alignment: .bottom)
                    }
                }
                .padding(.horizontal, 13 * m.unit)
                .padding(.top, 9 * m.unit)
                .padding(.bottom, 10 * m.unit)
            } else {
                emptyCollection(m, line: "Your collection is empty.")
            }
        }
    }

    private func position(of track: Track) -> Int {
        (model.playingList.firstIndex { $0.id == track.id } ?? 0) + 1
    }

    /// A tap on a search result: move the highlight there, then press the center.
    private func pick(result slot: Int) {
        model.pickSearchResult(slot)
    }

    // MARK: Notices

    /// Notices come and go. A selection being copied in stays up, with how far it has got.
    private func bannerView(_ m: LCDMetrics) -> some View {
        let progress = model.importing
        let text = progress.map { $0.done > 0 ? "Adding \($0.done) of \($0.total)" : "Adding…" } ?? banner
        return Group {
            if !text.isEmpty {
                Text(text)
                    .font(.lcd(12 * m.unit, strong: false).monospacedDigit())
                    .foregroundStyle(Theme.lcdSurface)
                    .multilineTextAlignment(.leading)
                    .lineLimit(3)
                    .padding(.horizontal, 10 * m.unit)
                    .padding(.vertical, 7 * m.unit)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Theme.lcdInk.opacity(0.92))
                    .overlay(alignment: .bottomLeading) {
                        if let progress {
                            GeometryReader { geo in
                                Rectangle()
                                    .fill(Theme.lcdSurface)
                                    .frame(width: geo.size.width * CGFloat(min(1, max(0.02, progress.fraction))), height: 2.5 * m.unit)
                                    .frame(maxHeight: .infinity, alignment: .bottom)
                            }
                            .accessibilityHidden(true)
                        }
                    }
                    .transition(reduceMotion ? .opacity : .move(edge: .bottom))
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: text.isEmpty)
    }

    private func show(_ text: String) {
        bannerTask?.cancel()
        banner = text
        guard !text.isEmpty else { return }
        bannerTask = Task {
            try? await Task.sleep(for: .seconds(5))
            if !Task.isCancelled { banner = "" }
        }
    }

    private func remember(_ page: Page, _ m: LCDMetrics) {
        let rows = model.rows(for: page)
        guard !rows.isEmpty else { return }
        windows[page.screen] = LCDMetrics.window(
            previous: windows[page.screen] ?? 0,
            selection: page.index,
            visible: m.rows,
            count: rows.count
        )
    }
}

// MARK: Menu parts

/// One line of a list on the LCD. `hint` of "›" draws the chevron for a row that opens something.
struct LCDRow: Equatable {
    /// A small cover at the start of the row. `.image(nil)` keeps the space while it loads.
    enum Thumb: Equatable {
        case none
        case image(UIImage?)
    }

    var title: String
    var hint: String = ""
    /// A download in flight, 0 to 1, drawn along the bottom of the row.
    var progress: Double?
    var thumb: Thumb = .none
}

struct LCDRowView: View {
    var row: LCDRow
    var selected: Bool
    var accent: LCDAccent
    var metrics: LCDMetrics

    var body: some View {
        HStack(spacing: 8 * metrics.unit) {
            if case .image(let picture) = row.thumb {
                Group {
                    if let picture {
                        Image(uiImage: picture).resizable().interpolation(.medium).aspectRatio(contentMode: .fill)
                    } else {
                        Theme.lcdTitle
                    }
                }
                .frame(width: metrics.row - 6, height: metrics.row - 6)
                .clipShape(Rectangle())
                .overlay(Rectangle().strokeBorder(Theme.lcdInk.opacity(0.35), lineWidth: 0.75))
                .accessibilityHidden(true)
            }
            SlidingText(text: shownTitle(row.title), font: .lcd(metrics.row * 0.58), active: selected, unit: metrics.unit)
            Spacer(minLength: 6)
            if row.hint == "›" {
                Chevron()
                    .stroke(style: StrokeStyle(lineWidth: 2.4 * metrics.unit, lineCap: .round, lineJoin: .round))
                    .frame(width: 6 * metrics.unit, height: 11 * metrics.unit)
            } else {
                // A short hint, such as the format or a count, is never cut to make room for a
                // long title: the title is what gives way. A long one, such as an artist, shares the row.
                Text(row.hint)
                    .font(.lcd(metrics.row * 0.46, strong: false))
                    .lineLimit(1)
                    .fixedSize(horizontal: row.hint.count <= 8, vertical: false)
                    .layoutPriority(row.hint.count <= 8 ? 1 : -1)
                    .opacity(selected ? 0.92 : 0.62)
            }
        }
        .padding(.leading, 10 * metrics.unit)
        .padding(.trailing, 9 * metrics.unit)
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(height: metrics.row)
        .foregroundStyle(selected ? Color.white : Theme.lcdInk)
        .background {
            if selected {
                Theme.selection(accent)
                    .overlay(LinearGradient(
                        stops: [
                            .init(color: .white.opacity(0.34), location: 0),
                            .init(color: .white.opacity(0.08), location: 0.5),
                            .init(color: .black.opacity(0.14), location: 1),
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    ))
            }
        }
        .overlay(alignment: .bottomLeading) {
            if let progress = row.progress {
                GeometryReader { geo in
                    Rectangle()
                        .fill(selected ? Color.white : Theme.progress(accent))
                        .frame(width: geo.size.width * CGFloat(min(1, max(0.02, progress))), height: 3 * metrics.unit)
                        .frame(maxHeight: .infinity, alignment: .bottom)
                }
            }
        }
        .contentShape(Rectangle())
    }
}

/// When each sliding line set off. A page that is sliding away is drawn afresh, and the line
/// on it would jump back to its start. With this it carries on from where it was.
@MainActor
private final class SlideClock {
    static let shared = SlideClock()

    struct Line {
        var since: Date
        var whole: CGFloat
        var box: CGFloat
        var seen: Date
    }

    private var lines: [String: Line] = [:]

    /// The line as it was a moment ago, if it was on screen and moving that recently.
    func running(_ key: String) -> Line? {
        guard let line = lines[key], Date.now.timeIntervalSince(line.seen) < 0.3 else { return nil }
        return line
    }

    func note(_ key: String, since: Date, whole: CGFloat, box: CGFloat) {
        if lines.count > 24 { lines = lines.filter { Date.now.timeIntervalSince($0.value.seen) < 0.3 } }
        lines[key] = Line(since: since, whole: whole, box: box, seen: .now)
    }
}

/// One line of text. Where it is too long for its space it ends in an ellipsis, and when it is
/// the line the listener is on it waits a second and then slides past so the rest can be read.
struct SlidingText: View {
    var text: String
    var font: Font
    /// True for the highlighted row, and for the lines on Now Playing.
    var active: Bool
    var unit: CGFloat
    /// Which line this is, so a row and a Now Playing title with the same words keep their own time.
    var place: String
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Run: Equatable {
        var text: String
        var since: Date
    }

    private struct Watch: Equatable {
        var text: String
        var wanted: Bool
    }

    @State private var whole: CGFloat
    @State private var box: CGFloat
    @State private var run: Run?

    /// Seconds the line rests each time it comes round, so its start can be read again.
    private let rest = 1.4

    init(text: String, font: Font, active: Bool, unit: CGFloat, place: String = "row") {
        self.text = text
        self.font = font
        self.active = active
        self.unit = unit
        self.place = place
        let before = active ? SlideClock.shared.running(place + "\u{1F}" + text) : nil
        _whole = State(initialValue: before?.whole ?? 0)
        _box = State(initialValue: before?.box ?? 0)
        _run = State(initialValue: before.map { Run(text: text, since: $0.since) })
    }

    var body: some View {
        let line = Marquee(text: Double(whole), box: Double(box), gap: Double(38 * unit), speed: Double(30 * unit), hold: rest)
        let wanted = active && !reduceMotion && line.overflows
        let started = run?.text == text ? run?.since : nil
        // The clipped line keeps its place in the row, so nothing beside it moves when the slide starts.
        Text(text)
            .font(font)
            .lineLimit(1)
            .truncationMode(.tail)
            .opacity(wanted && started != nil ? 0 : 1)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { box = $0 }
            .background(alignment: .leading) {
                // The whole line, unseen, to learn how long it is.
                Text(text)
                    .font(font)
                    .lineLimit(1)
                    .fixedSize()
                    .hidden()
                    .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { whole = $0 }
            }
            .overlay(alignment: .leading) {
                if wanted, let started {
                    TimelineView(.animation) { timeline in
                        // The first lap starts moving at once: the wait was spent on the ellipsis.
                        let moved = CGFloat(line.offset(at: timeline.date.timeIntervalSince(started) + rest))
                        let _ = SlideClock.shared.note(place + "\u{1F}" + text, since: started, whole: whole, box: box)
                        HStack(spacing: CGFloat(line.gap)) {
                            Text(text).font(font).lineLimit(1).fixedSize()
                            Text(text).font(font).lineLimit(1).fixedSize()
                        }
                        .offset(x: -moved)
                        .frame(width: box, alignment: .leading)
                        .clipped()
                        .mask(edges(moved))
                    }
                }
            }
            // The line reads the same to VoiceOver whether it is at rest or sliding.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(text)
            .task(id: Watch(text: text, wanted: wanted)) {
                guard wanted else {
                    run = nil
                    return
                }
                // Already moving: carried on from the line this one took over from.
                if run?.text == text { return }
                run = nil
                try? await Task.sleep(for: .seconds(1))
                if !Task.isCancelled { run = Run(text: text, since: .now) }
            }
    }

    /// Letters leave and arrive through a short fade. The leading one is off while the line is at rest.
    private func edges(_ moved: CGFloat) -> some View {
        let soft = 9 * unit
        let lead = Double(min(1, max(0, moved / (6 * unit))))
        return HStack(spacing: 0) {
            LinearGradient(colors: [.black.opacity(1 - lead), .black], startPoint: .leading, endPoint: .trailing)
                .frame(width: soft)
            Color.black
            LinearGradient(colors: [.black, .black.opacity(0)], startPoint: .leading, endPoint: .trailing)
                .frame(width: soft)
        }
    }
}

private struct ScrollGauge: View {
    var top: Int
    var visible: Int
    var count: Int
    var accent: LCDAccent

    var body: some View {
        GeometryReader { geo in
            let height = geo.size.height
            let thumb = max(14, height * CGFloat(visible) / CGFloat(max(count, 1)))
            let span = CGFloat(max(1, count - visible))
            ZStack(alignment: .top) {
                RoundedRectangle(cornerRadius: 2).fill(Theme.lcdTitle)
                RoundedRectangle(cornerRadius: 2).strokeBorder(Theme.lcdRule, lineWidth: 1)
                RoundedRectangle(cornerRadius: 1.5)
                    .fill(Theme.selection(accent))
                    .overlay(LinearGradient(colors: [.white.opacity(0.4), .clear], startPoint: .leading, endPoint: .trailing))
                    .clipShape(RoundedRectangle(cornerRadius: 1.5))
                    .padding(1.5)
                    .frame(height: thumb)
                    .offset(y: (height - thumb) * CGFloat(top) / span)
            }
        }
        .accessibilityHidden(true)
    }
}

/// Progress as a filled track. In seek mode the fill drains and a diamond marks the play head.
private struct PlayheadBar: View {
    var fraction: Double
    var seeking: Bool
    var accent: LCDAccent

    var body: some View {
        GeometryReader { geo in
            let h = geo.size.height
            let trackH = h * 0.78
            let inner = geo.size.width - 2
            let x = 1 + inner * CGFloat(fraction)
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: 2)
                    .fill(LinearGradient(colors: [Theme.lcdRule.opacity(0.9), Theme.lcdTitle, Color.white.opacity(0.9)], startPoint: .top, endPoint: .bottom))
                    .frame(height: trackH)
                RoundedRectangle(cornerRadius: 2)
                    .strokeBorder(Theme.lcdSecondary.opacity(0.75), lineWidth: 1)
                    .frame(height: trackH)
                RoundedRectangle(cornerRadius: 1)
                    .fill(Theme.progress(accent))
                    .overlay(LinearGradient(
                        stops: [
                            .init(color: .white.opacity(0.55), location: 0),
                            .init(color: .white.opacity(0.05), location: 0.48),
                            .init(color: Theme.selection(accent).opacity(0.55), location: 1),
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    ))
                    .clipShape(RoundedRectangle(cornerRadius: 1))
                    .frame(width: max(0, inner * CGFloat(fraction)), height: trackH - 3)
                    .offset(x: 1.5)
                    .opacity(seeking ? 0.28 : 1)
                Diamond()
                    .fill(Theme.selection(accent))
                    .overlay(Diamond().stroke(Color.white.opacity(0.9), lineWidth: 1))
                    .frame(width: h * 1.05, height: h * 1.05)
                    .offset(x: x - h * 0.525)
                    .opacity(seeking ? 1 : 0)
                    .scaleEffect(seeking ? 1 : 0.4, anchor: .center)
            }
            .frame(height: h)
        }
    }
}

// MARK: Album shelf

/// Covers on a shelf: the chosen one faces out, its neighbors turn away.
private struct ShelfScreen: View {
    @Bindable var model: AppModel
    var metrics: LCDMetrics
    var index: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let albums = groupAlbums(model.tracks)
        let m = metrics
        return Group {
            if albums.isEmpty {
                VStack(alignment: .leading, spacing: 6 * m.unit) {
                    Text("Add a folder to start your album shelf.")
                        .font(.lcd(15 * m.unit, strong: false))
                    Button("Add audio files") { model.send(.openImport) }
                        .buttonStyle(.plain)
                        .font(.lcd(15 * m.unit))
                        .underline()
                        .foregroundStyle(Theme.selection(model.navigation.settings.lcd))
                        .frame(minHeight: CGFloat(Measured.minHit), alignment: .leading)
                }
                .padding(12 * m.unit)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            } else {
                let chosen = min(max(index, 0), albums.count - 1)
                let side = min(m.body.height * 0.56, m.body.width * 0.40)
                VStack(spacing: 0) {
                    ZStack {
                        // Covers within three places of the chosen one. The rest are off the shelf's
                        // edge, and building them meant reading every cover in the library.
                        let near = Array(albums.enumerated()).filter { abs(relative($0.offset, chosen, albums.count)) <= 3 }
                        ForEach(near, id: \.element.key) { slot, album in
                            let offset = reduceMotion ? (slot == chosen ? 0 : 99) : relative(slot, chosen, albums.count)
                            cover(album, offset: offset, side: side)
                        }
                    }
                    .frame(width: m.body.width, height: side * 1.24, alignment: .top)
                    .padding(.top, 8 * m.unit)
                    .animation(reduceMotion ? nil : .timingCurve(0.2, 0.7, 0.2, 1, duration: 0.3), value: chosen)
                    Spacer(minLength: 0)
                    HStack(alignment: .lastTextBaseline) {
                        VStack(alignment: .leading, spacing: 2 * m.unit) {
                            SlidingText(text: shownTitle(albums[chosen].title), font: .lcd(16 * m.unit), active: true, unit: m.unit, place: "shelf")
                            Text(shownArtist(albums[chosen].artist))
                                .font(.lcd(12.5 * m.unit, strong: false))
                                .foregroundStyle(Theme.lcdSecondary)
                                .lineLimit(1)
                                .truncationMode(.tail)
                        }
                        Spacer()
                        Text(String(format: "%02d / %02d", chosen + 1, albums.count))
                            .font(.system(size: 11.5 * m.unit, weight: .semibold, design: .monospaced))
                            .foregroundStyle(Theme.lcdSecondary)
                    }
                    .padding(.horizontal, 12 * m.unit)
                    .padding(.bottom, 9 * m.unit)
                }
                .contentShape(Rectangle())
                .onTapGesture { model.send(.select) }
                .accessibilityElement(children: .combine)
                .accessibilityLabel(albums[chosen].title)
                .accessibilityAddTraits(.isButton)
            }
        }
    }

    private func relative(_ slot: Int, _ chosen: Int, _ count: Int) -> Int {
        guard count > 2 else { return slot - chosen }
        var delta = (slot - chosen) % count
        if delta > count / 2 { delta -= count }
        if delta < -(count - 1) / 2 { delta += count }
        return delta
    }

    private func cover(_ album: Album, offset: Int, side: CGFloat) -> some View {
        let picture = model.cover(for: album.tracks.first)
        let away = abs(offset)
        let direction: CGFloat = offset < 0 ? -1 : 1
        let x = offset == 0 ? 0 : direction * (side * 0.66 + CGFloat(away - 1) * side * 0.30)
        return VStack(spacing: 1) {
            SleeveArt(album: album.title, missing: !knownSleeve(album.title), image: picture)
                .frame(width: side, height: side)
            SleeveArt(album: album.title, missing: !knownSleeve(album.title), image: picture)
                .frame(width: side, height: side)
                .scaleEffect(x: 1, y: -1)
                .mask(LinearGradient(colors: [.black.opacity(0.34), .clear], startPoint: .top, endPoint: .center))
                .frame(height: side * 0.22, alignment: .top)
                .clipped()
                .accessibilityHidden(true)
        }
        .rotation3DEffect(.degrees(offset == 0 ? 0 : Double(-direction) * 62), axis: (x: 0, y: 1, z: 0), perspective: 0.62)
        .scaleEffect(offset == 0 ? 1 : 0.80, anchor: .top)
        .offset(x: x)
        .zIndex(Double(10 - away))
        .opacity(away > 2 ? 0 : 1)
        .shadow(color: Theme.lcdInk.opacity(offset == 0 ? 0.30 : 0.16), radius: 3, x: 0, y: 2)
    }
}

// MARK: Covers

struct SleeveArt: View {
    var album: String
    var missing: Bool
    /// A cover read from the file or found online. It wins over the built-in sleeves.
    var image: UIImage?

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fill)
            } else if let name = sleeveAsset(album), !missing {
                Image(name)
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fill)
            } else {
                GrooveCover()
            }
        }
        .clipShape(Rectangle())
        .overlay(Rectangle().strokeBorder(Theme.lcdInk.opacity(0.35), lineWidth: 1))
    }
}

func sleeveAsset(_ album: String) -> String? {
    switch album {
    case "Soft Relay": return "Sleeve-Soft-Relay"
    case "Crosslight": return "Sleeve-Crosslight"
    case "Tidal Forms": return "Sleeve-Tidal-Forms"
    default: return nil
    }
}

func knownSleeve(_ album: String) -> Bool {
    sleeveAsset(album) != nil
}

/// The fallback sleeve for a file with no cover: concentric grooves.
private struct GrooveCover: View {
    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            ZStack {
                Theme.lcdTitle
                ForEach(1..<6, id: \.self) { ring in
                    Circle()
                        .stroke(Theme.lcdRule, lineWidth: max(1, side * 0.02))
                        .padding(CGFloat(ring) * side * 0.075)
                }
                Circle().fill(Theme.lcdInk.opacity(0.8)).frame(width: side * 0.1, height: side * 0.1)
            }
        }
        .accessibilityLabel("Missing cover")
    }
}

// MARK: Glyphs

/// Five stars in a row. Filled ones take the accent, the rest are outlines.
struct StarRow: View {
    var stars: Int
    var accent: LCDAccent

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.height, geo.size.width / 5)
            HStack(spacing: (geo.size.width - side * 5) / 4) {
                ForEach(1...5, id: \.self) { index in
                    ZStack {
                        if index <= stars {
                            Star().fill(Theme.selection(accent))
                        }
                        Star().stroke(index <= stars ? Theme.selection(accent) : Theme.lcdSecondary.opacity(0.7), lineWidth: max(1, side * 0.07))
                    }
                    .frame(width: side, height: side)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }
}

struct Star: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let center = CGPoint(x: rect.midX, y: rect.midY + rect.height * 0.04)
        let outer = min(rect.width, rect.height) / 2
        let inner = outer * 0.42
        for point in 0..<10 {
            let angle = -Double.pi / 2 + Double(point) * .pi / 5
            let radius = point % 2 == 0 ? outer : inner
            let spot = CGPoint(x: center.x + CGFloat(cos(angle)) * radius, y: center.y + CGFloat(sin(angle)) * radius)
            if point == 0 { path.move(to: spot) } else { path.addLine(to: spot) }
        }
        path.closeSubpath()
        return path
    }
}

/// A play triangle or two pause bars, drawn in the same box.
struct PlayStateGlyph: Shape {
    var playing: Bool

    func path(in rect: CGRect) -> Path {
        var path = Path()
        if playing {
            path.move(to: CGPoint(x: rect.minX + rect.width * 0.12, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.12, y: rect.maxY))
            path.closeSubpath()
        } else {
            let bar = rect.width * 0.30
            path.addRect(CGRect(x: rect.minX + rect.width * 0.12, y: rect.minY, width: bar, height: rect.height))
            path.addRect(CGRect(x: rect.maxX - bar - rect.width * 0.06, y: rect.minY, width: bar, height: rect.height))
        }
        return path
    }
}

struct Chevron: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
        return path
    }
}

struct Diamond: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.midX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
        path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.midY))
        path.closeSubpath()
        return path
    }
}

/// The phone's own charge, read from the system.
private struct BatteryGlyph: View {
    var level: Double

    var body: some View {
        GeometryReader { geo in
            let nub = geo.size.width * 0.08
            let body = CGSize(width: geo.size.width - nub - 1, height: geo.size.height)
            let fill = max(0.06, min(1, level))
            HStack(spacing: 1) {
                ZStack(alignment: .leading) {
                    RoundedRectangle(cornerRadius: 1.5).fill(Color.white.opacity(0.85))
                    RoundedRectangle(cornerRadius: 1)
                        .fill(LinearGradient(
                            colors: level < 0.2
                                ? [Color(red: 0.93, green: 0.45, blue: 0.36), Color(red: 0.72, green: 0.20, blue: 0.16)]
                                : [Color(red: 0.62, green: 0.86, blue: 0.42), Color(red: 0.30, green: 0.62, blue: 0.22)],
                            startPoint: .top,
                            endPoint: .bottom
                        ))
                        .padding(1.5)
                        .frame(width: max(4, body.width * fill))
                    RoundedRectangle(cornerRadius: 1.5).strokeBorder(Theme.lcdSecondary, lineWidth: 1)
                }
                .frame(width: body.width, height: body.height)
                RoundedRectangle(cornerRadius: 0.5)
                    .fill(Theme.lcdSecondary)
                    .frame(width: nub, height: geo.size.height * 0.42)
            }
        }
    }
}
