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

/// When the page that is sliding in will have arrived. What is still loading waits for that, so
/// nothing on a page changes while it moves.
@MainActor
enum PageClock {
    static let slide = 0.3
    private static var arrives = Date.distantPast

    static func pageChanged() { arrives = Date.now.addingTimeInterval(slide + 0.04) }

    static func settled() async {
        while arrives > .now { try? await Task.sleep(for: .seconds(max(0.005, arrives.timeIntervalSinceNow))) }
    }
}

/// A page moving in from one side while another moves out to the other. The direction is read as
/// it moves, so the page that leaves goes the way the new one came, whichever way it came itself.
///
/// The page is one geometry group. Without that, anything added to it while it moves, such as a
/// picture that has just loaded or a line that has just been measured, is put where it will be
/// when the page has arrived, and stands there while the page comes to it.
///
/// No animation comes in from outside either. A touch, or the wheel springing back, has one of its
/// own, and a highlight moved by that touch would fade from row to row. What a page animates, it
/// says itself, further in.
private struct PageSlide: Transition {
    let model: AppModel
    var width: CGFloat

    func body(content: Content, phase: TransitionPhase) -> some View {
        let side: CGFloat = model.forward ? 1 : -1
        content
            .transaction { $0.animation = nil }
            .geometryGroup()
            .offset(x: phase == .willAppear ? side * width : phase == .didDisappear ? -side * width : 0)
            .allowsHitTesting(phase.isIdentity)
            .accessibilityHidden(phase == .didDisappear)
    }
}

extension Page {
    /// Which screen this is, ignoring the highlighted row. A change here slides the LCD.
    var screen: String {
        switch self {
        case .home: return "home"
        case .music: return "music"
        case .shelf: return "shelf"
        case .album(let key, _): return "album/\(key.artist)/\(key.title)"
        case .songs: return "songs"
        case .artists: return "artists"
        case .artist(let name, _): return "artist/\(name)"
        case .artistSongs(let name, _): return "artist-songs/\(name)"
        case .folders: return "folders"
        case .folder(let name, _): return "folder/\(name)"
        case .albums: return "albums"
        case .compilations: return "compilations"
        case .genres: return "genres"
        case .genre(let name, _): return "genre/\(name)"
        case .genreSongs(let name, _): return "genre-songs/\(name)"
        case .songMenu(let id, _): return "song-menu/\(id.rawValue)"
        case .albumMenu(let key, _): return "album-menu/\(key.artist)/\(key.title)"
        case .onTheGo: return "on-the-go"
        case .userPlaylist(let id, _): return "user-playlist/\(id)"
        case .addToPlaylist: return "add-to-playlist"
        case .confirmDelete: return "confirm-delete"
        case .audiobooks: return "audiobooks"
        case .audiobook(let key, _): return "audiobook/\(key.author)/\(key.title)"
        case .settings: return "settings"
        case .importMusic: return "import"
        case .extras: return "extras"
        case .extra(let app): return "extra/\(app.rawValue)"
        case .podcasts: return "podcasts"
        case .podcastSearch: return "podcasts/search"
        case .serverSearch: return "server/search"
        case .podcastShow(let show, _): return "podcasts/\(show.feed)"
        case .search: return "search"
        case .playlists: return "playlists"
        case .playlist(let kind, _): return "playlist/\(kind.rawValue)"
        case .genreMixes: return "genre-mixes"
        case .moodMixes: return "mood-mixes"
        case .mix(let mix, _): return "mix/\(mix.key)"
        case .artistInfo(let name): return "artist-info/\(name)"
        case .about: return "about"
        case .cloud(let path, _): return "cloud/\(path)"
        case .server(let place, _): return "server/\(place.key)"
        case .mediaLibrary: return "media-library"
        case .mediaPlaylist(let ref, _): return "media-playlist/\(ref.id)"
        case .icons: return "icons"
        case .equalizer: return "equalizer"
        case .settingsGroup(let group, _): return "settings/\(group.rawValue)"
        case .accounts: return "accounts"
        case .storage: return "storage"
        case .storagePart(let part, _): return "storage/\(part.rawValue)"
        case .advanced: return "advanced"
        case .watch: return "watch"
        case .latestEpisodes: return "podcasts-latest"
        case .podcastMenu(let show, _): return "podcast-menu/\(show.feed)"
        case .episodeMenu(_, let episode, _): return "episode-menu/\(episode)"
        case .radio: return "radio"
        case .radioGenres: return "radio-genres"
        case .radioList(let list, _): return "radio/\(list.title)"
        case .radioSearch: return "radio-search"
        case .archive(let shelf, _): return "archive/\(shelf.rawValue)"
        case .archiveSearch(let shelf, _): return "archive-search/\(shelf.rawValue)"
        case .archiveItem(_, let item, _): return "archive-item/\(item.id)"
        case .bookServer(let place, _): return "book-server/\(place.key)"
        case .nowPlaying: return "now"
        }
    }
}

struct LCDScreens: View {
    @Bindable var model: AppModel
    var size: CGSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var windows: [String: Int] = [:]
    @State private var banner = ""
    /// A row a touch was held on. Its release must not also press it.
    @State private var heldRow: Int?
    @State private var bannerTask: Task<Void, Never>?

    var body: some View {
        let metrics = LCDMetrics(size: size)
        let page = model.navigation.page
        VStack(spacing: 0) {
            titleBar(metrics, page: page)
            // Each page is a view of its own, moved out and in as one change. The page that leaves
            // keeps what it showed, and the page that arrives is off the side from its first frame.
            ZStack(alignment: .topLeading) {
                screen(page, metrics)
                    .id(page.screen)
                    .transition(PageSlide(model: model, width: size.width))
            }
            .frame(width: metrics.body.width, height: metrics.body.height, alignment: .topLeading)
            .clipped()
            .animation(pageMotion, value: page.screen)
        }
        .frame(width: size.width, height: size.height, alignment: .top)
        .foregroundStyle(Theme.lcdInk)
        .overlay(alignment: .bottom) { bannerView(metrics) }
        .overlay { letterView(metrics) }
        .onChange(of: page) { _, new in remember(new, metrics) }
        // A hold belongs to the page it was made on. Watched from here, as that page has left the
        // screen by then, and the first touch after its menu was passed over.
        .onChange(of: page.screen) { _, _ in heldRow = nil }
        .onChange(of: model.notices) { show(model.notice) }
        .onAppear { show(model.notice) }
    }

    private var pageMotion: Animation? {
        reduceMotion ? nil : .timingCurve(0.3, 0, 0.2, 1, duration: PageClock.slide)
    }

    // MARK: Title bar

    private func titleBar(_ m: LCDMetrics, page: Page) -> some View {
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
            // The title moves with its page, as far and as fast, and is seen between the play mark
            // and the battery only. Two titles are a screen apart, so they never meet.
            ZStack {
                SlidingText(text: shownTitle(model.rating ? "Rating" : model.showsLyrics ? "Lyrics" : model.title(for: page)), font: .lcd(15 * m.unit), active: true, unit: m.unit, alignment: .center)
                    .foregroundStyle(Theme.lcdInk)
                    .id(page.screen)
                    .transition(PageSlide(model: model, width: size.width))
            }
            .frame(width: max(0, size.width - 148 * m.unit), height: m.title)
            .clipped()
            .mask {
                HStack(spacing: 0) {
                    LinearGradient(colors: [.clear, .black], startPoint: .leading, endPoint: .trailing).frame(width: 8 * m.unit)
                    Color.black
                    LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing).frame(width: 8 * m.unit)
                }
            }
            .animation(pageMotion, value: page.screen)
            HStack(spacing: 5 * m.unit) {
                PlayStateGlyph(playing: model.isPlaying)
                    .fill(Theme.selection(model.navigation.settings.lcd))
                    .frame(width: 13 * m.unit, height: 13 * m.unit)
                    .accessibilityLabel(model.isPlaying ? "Playing" : "Paused")
                if model.sleep.setting != .off {
                    Image(systemName: "moon.fill")
                        .font(.system(size: 9.5 * m.unit, weight: .bold))
                        .foregroundStyle(Theme.lcdSecondary)
                        .accessibilityLabel("Sleep timer on")
                }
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
            .transaction { $0.animation = nil }
        }
        .frame(width: size.width, height: m.title)
        .clipped()
        .overlay(alignment: .bottom) { Rectangle().fill(Theme.lcdRule).frame(height: 1) }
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
            case .serverSearch(let index):
                SearchScreen(
                    metrics: m,
                    accent: model.navigation.settings.lcd,
                    placeholder: "Search the server",
                    query: model.server.query,
                    keyIndex: model.server.keyIndex,
                    index: index,
                    results: model.serverSearchRows,
                    note: model.server.searching ? "Searching…"
                        : model.server.searchNote.isEmpty ? "Artist, album or song.\nTurn the wheel to pick letters." : model.server.searchNote,
                    onQueryTap: { model.wantsKeyboard = true },
                    onPick: { pick(result: $0) }
                )
            case .radioSearch(let index):
                SearchScreen(
                    metrics: m,
                    accent: model.navigation.settings.lcd,
                    placeholder: "Search stations",
                    query: model.radio.query,
                    keyIndex: model.radio.keyIndex,
                    index: index,
                    results: model.radioSearchRows,
                    note: model.radio.searching ? "Searching…"
                        : model.radio.searchNote.isEmpty ? "Name or kind of station.\nTurn the wheel to pick letters." : model.radio.searchNote,
                    onQueryTap: { model.wantsKeyboard = true },
                    onPick: { pick(result: $0) }
                )
            case .archiveSearch(let shelf, let index):
                SearchScreen(
                    metrics: m,
                    accent: model.navigation.settings.lcd,
                    placeholder: shelf == .books ? "Search LibriVox" : "Search free music",
                    query: model.archive.query,
                    keyIndex: model.archive.keyIndex,
                    index: index,
                    results: model.archiveSearchRows,
                    note: model.archive.searching ? "Searching…"
                        : model.archive.searchNote.isEmpty ? (shelf == .books ? "Title or author." : "Band, album or place.") + "\nTurn the wheel to pick letters." : model.archive.searchNote,
                    drawn: { model.drawn($0) },
                    onQueryTap: { model.wantsKeyboard = true },
                    onPick: { pick(result: $0) }
                )
            case .search(let index):
                SearchScreen(
                    metrics: m,
                    accent: model.navigation.settings.lcd,
                    placeholder: "Search your library",
                    query: model.songQuery,
                    keyIndex: model.songKey,
                    index: index,
                    results: model.searchRows,
                    note: model.songQuery.trimmingCharacters(in: .whitespaces).isEmpty
                        ? "Song, artist, album, book or episode.\nTurn the wheel to pick letters." : "Nothing matches.",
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
                if case .playlists = page {
                    emptyCollection(m, line: "No playlists yet.")
                } else {
                    emptyCollection(m, line: "Your collection is empty.")
                }
            } else {
                HStack(spacing: 0) {
                    VStack(spacing: 0) {
                        ForEach(Array(rows.enumerated()).dropFirst(top).prefix(m.rows), id: \.offset) { index, row in
                            Button {
                                guard live else { return }
                                // The touch that was held already opened the song's menu.
                                if heldRow == index {
                                    heldRow = nil
                                    return
                                }
                                model.tapRow(index)
                            } label: {
                                LCDRowView(row: model.drawn(row), selected: index == page.index, accent: model.navigation.settings.lcd, metrics: m)
                            }
                            .buttonStyle(LCDButton())
                            .simultaneousGesture(LongPressGesture(minimumDuration: 0.5).onEnded { _ in
                                guard live else { return }
                                heldRow = index
                                model.holdRow(index)
                            })
                            .accessibilityAction(named: "Options") { model.holdRow(index) }
                            .frame(height: m.row)
                        }
                        Spacer(minLength: 0)
                    }
                    .accessibilityElement(children: .contain)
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
        VStack(alignment: .leading, spacing: 4 * m.unit) {
            Text(line)
                .font(.lcd(15 * m.unit, strong: false))
            Button("Add audio files") { model.send(.openImport) }
                .buttonStyle(LCDButton())
                .font(.lcd(15 * m.unit))
                .underline()
                .foregroundStyle(Theme.selection(model.navigation.settings.lcd))
                .frame(minHeight: CGFloat(Measured.minHit), alignment: .leading)
            if !model.navigation.settings.mediaLibrary {
                Button("Connect iTunes library") { model.send(.openMediaLibrary) }
                    .buttonStyle(LCDButton())
                    .font(.lcd(14 * m.unit, strong: false))
                    .underline()
                    .foregroundStyle(Theme.selection(model.navigation.settings.lcd))
                    .frame(minHeight: CGFloat(Measured.minHit), alignment: .leading)
            }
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
            if let track, model.showsLyrics {
                LyricsScreen(model: model, track: track, metrics: m)
            } else if let track {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 5 * m.unit) {
                        Text("\(position(of: track)) of \(model.playingList.count)")
                        // What Settings says about the list, as the hardware showed it beside the count.
                        if model.navigation.settings.shuffle != .off {
                            Image(systemName: "shuffle")
                                .font(.system(size: 9.5 * m.unit, weight: .bold))
                                .accessibilityLabel(model.navigation.settings.shuffle == .albums ? "Shuffle albums" : "Shuffle songs")
                        }
                        if model.navigation.settings.repeatMode != .off {
                            Image(systemName: model.navigation.settings.repeatMode == .one ? "repeat.1" : "repeat")
                                .font(.system(size: 9.5 * m.unit, weight: .bold))
                                .accessibilityLabel(model.navigation.settings.repeatMode == .one ? "Repeat one" : "Repeat all")
                        }
                        Spacer()
                        if model.stars(for: track) > 0, !model.rating {
                            StarRow(stars: model.stars(for: track), accent: model.navigation.settings.lcd)
                                .frame(width: 62 * m.unit, height: 11 * m.unit)
                            Spacer()
                        }
                        Text(formatBadge(for: track))
                    }
                    .font(.lcd(11.5 * m.unit))
                    .foregroundStyle(Theme.lcdSecondary)
                    Spacer(minLength: 4 * m.unit)
                    HStack(alignment: .center, spacing: 12 * m.unit) {
                        let cover = model.cover(for: track)
                        // A book's cover keeps its shape. A tall one takes less width, and the words
                        // come up beside it rather than leaving a gap.
                        let widthShare = track.isAudiobook ? min(1, cover.map { $0.size.width / max(1, $0.size.height) } ?? 1) : 1
                        SleeveArt(album: track.album, missing: !knownSleeve(track.album), image: cover, whole: track.isAudiobook)
                            .frame(width: side * widthShare, height: side)
                            .shadow(color: Theme.lcdInk.opacity(0.28), radius: 2.5 * m.unit, x: 0, y: 1.5 * m.unit)
                            .accessibilityLabel(cover != nil || knownSleeve(track.album) ? track.album : "Missing cover")
                        VStack(alignment: .leading, spacing: 5 * m.unit) {
                            SlidingText(text: shownTitle(track.title), font: .lcd(18 * m.unit), active: true, unit: m.unit)
                            SlidingText(text: track.id.isRadio && !model.radioTitle.isEmpty ? model.radioTitle : shownArtist(track.artist), font: .lcd(14.5 * m.unit, strong: false), active: true, unit: m.unit)
                            SlidingText(text: shownTitle(model.activeChapterTitle(for: track) ?? track.album), font: .lcd(13 * m.unit, strong: false), active: true, unit: m.unit)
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
                        .accessibilityHidden(track.id.isRadio)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: seek)
                        .accessibilityLabel("Playback position")
                        .accessibilityValue(clock(model.elapsed))
                        HStack {
                            Text(clock(model.elapsed))
                            Spacer()
                            Text(track.id.isRadio ? (model.isPlaying ? "On air" : "Paused") : model.duration > 0 ? "−" + clock(max(0, model.duration - model.elapsed)) : "–:––")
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

    private func formatBadge(for track: Track) -> String {
        if track.id.isRadio { return "LIVE" }
        return track.format.label + (model.speedBadge(for: track).map { " · \($0)" } ?? "")
    }

    private func position(of track: Track) -> Int {
        let list = model.playingList
        if model.playback.track?.id == track.id, let place = model.playback.place(in: list) { return place + 1 }
        return (list.firstIndex { $0.id == track.id } ?? 0) + 1
    }

    /// A tap on a search result: move the highlight there, then press the center.
    private func pick(result slot: Int) {
        model.pickSearchResult(slot)
    }

    // MARK: The letter a running list is at

    private func letterView(_ m: LCDMetrics) -> some View {
        Group {
            if let letter = model.letter {
                Text(letter)
                    .font(.lcd(44 * m.unit))
                    .foregroundStyle(Theme.lcdSurface)
                    .frame(width: 74 * m.unit, height: 74 * m.unit)
                    .background(Theme.lcdInk.opacity(0.86), in: RoundedRectangle(cornerRadius: 6 * m.unit))
                    .padding(.top, m.title)
                    .transition(.opacity)
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: model.letter == nil)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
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
                    .geometryGroup()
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

/// A touch on the LCD. Nothing dims under the finger: the highlight moving to the row is the answer.
/// A button animates its label when it is let go, so a row that has just been highlighted would
/// fade into it. Here it changes at once, as it does under the wheel.
struct LCDButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.transaction { $0.animation = nil }
    }
}

/// One line of a list on the LCD. `hint` of "›" draws the chevron for a row that opens something.
/// Where a row's cover comes from.
enum CoverRef: Equatable {
    case server(String?)
    case track(TrackID)
    /// An item on the Internet Archive, and one on the listener's Audiobookshelf.
    case archive(String)
    case shelf(String)
}

struct LCDRow: Equatable {
    /// A small cover at the start of the row. `.image(nil)` keeps the space while it loads.
    enum Thumb: Equatable {
        case none
        case image(UIImage?)
        /// A cover looked for only when the row is drawn. A page makes all its rows, and asking
        /// for every row's cover then asked a music server for a thousand covers to show eight.
        case cover(CoverRef)
    }

    var title: String
    var hint: String = ""
    /// A download in flight, 0 to 1, drawn along the bottom of the row.
    var progress: Double?
    var thumb: Thumb = .none
    /// The thumbnail is a book's cover, shown whole rather than cut to the square: book covers
    /// are tall, and cut to a square they lose their title.
    var wholeThumb = false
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
                    if row.wholeThumb, let picture {
                        // In the middle of the square, edged where the cover ends.
                        Image(uiImage: picture).resizable().interpolation(.medium).aspectRatio(contentMode: .fit)
                            .overlay(Rectangle().strokeBorder(Theme.lcdInk.opacity(0.35), lineWidth: 0.75))
                            .transition(.opacity)
                    } else {
                        ZStack {
                            Theme.lcdTitle
                            if let picture {
                                Image(uiImage: picture).resizable().interpolation(.medium).aspectRatio(contentMode: .fill)
                                    .transition(.opacity)
                            }
                        }
                        .frame(width: metrics.row - 6, height: metrics.row - 6)
                        .clipShape(Rectangle())
                        .overlay(Rectangle().strokeBorder(Theme.lcdInk.opacity(0.35), lineWidth: 0.75))
                    }
                }
                .animation(.easeOut(duration: 0.18), value: picture == nil)
                .frame(width: metrics.row - 6, height: metrics.row - 6)
                .accessibilityHidden(true)
            }
            SlidingText(text: shownTitle(row.title), font: .lcd(metrics.row * 0.58), active: selected, unit: metrics.unit)
            if row.hint == "›" {
                Chevron()
                    .stroke(style: StrokeStyle(lineWidth: 2.4 * metrics.unit, lineCap: .round, lineJoin: .round))
                    .frame(width: 6 * metrics.unit, height: 11 * metrics.unit)
            } else {
                // A hint takes what it needs, up to a third of the row, and the title gives way. Given
                // what a long title left over, an artist's name came down to a letter.
                Text(row.hint)
                    .font(.lcd(metrics.row * 0.46, strong: false))
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: metrics.size.width * 0.34, alignment: .trailing)
                    .fixedSize(horizontal: true, vertical: false)
                    .layoutPriority(1)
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

/// One line of text that takes the width it is given. Where it is too long for that it ends in an
/// ellipsis. When it is the line the listener is on, it fades out at the edge instead, waits a
/// second, and then slides past so the rest can be read.
///
/// Everything it draws is there from the first frame. What changes later is only how much of each
/// is seen and how far it has slid, so nothing is added to a page that is already moving.
struct SlidingText: View {
    var text: String
    var font: Font
    /// True for the highlighted row, the title bar, and the lines on Now Playing.
    var active: Bool
    var unit: CGFloat
    var alignment: Alignment = .leading
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Run: Equatable {
        var text: String
        var since: Date
    }

    private struct Watch: Equatable {
        var text: String
        var wanted: Bool
    }

    private struct Measure: Equatable {
        var text: String
        var width: CGFloat
    }

    @State private var whole = Measure(text: "", width: 0)
    @State private var box: CGFloat = 0
    @State private var run: Run?

    /// Seconds the line rests each time it comes round, so its start can be read again.
    private let rest = 1.4

    var body: some View {
        let line = Marquee(text: Double(whole.width), box: Double(box), gap: Double(38 * unit), speed: Double(30 * unit), hold: rest)
        let slides = active && !reduceMotion
        let wanted = slides && whole.text == text && line.overflows
        Text(text)
            .font(font)
            .lineLimit(1)
            .truncationMode(.tail)
            .opacity(wanted ? 0 : 1)
            .frame(maxWidth: .infinity, alignment: alignment)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { box = $0 }
            .background(alignment: .leading) {
                // The whole line, unseen, to learn how long it is.
                Text(text)
                    .font(font)
                    .lineLimit(1)
                    .fixedSize()
                    .hidden()
                    .onGeometryChange(for: Measure.self) { Measure(text: text, width: $0.size.width) } action: { whole = $0 }
            }
            .overlay(alignment: .leading) {
                if slides {
                    TimelineView(.animation(paused: !wanted || run?.text != text)) { timeline in
                        // The first lap starts moving at once: the wait was spent standing still.
                        let moved = wanted && run?.text == text ? CGFloat(line.offset(at: timeline.date.timeIntervalSince(run?.since ?? timeline.date) + rest)) : 0
                        HStack(spacing: CGFloat(line.gap)) {
                            Text(text).font(font).lineLimit(1).fixedSize()
                            Text(text).font(font).lineLimit(1).fixedSize()
                        }
                        .offset(x: -moved)
                        .frame(width: max(0, box), alignment: .leading)
                        .clipped()
                        .mask(edges(moved))
                    }
                    .opacity(wanted ? 1 : 0)
                    .allowsHitTesting(false)
                }
            }
            // The line reads the same to VoiceOver whether it is at rest or sliding.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(text)
            .task(id: Watch(text: text, wanted: wanted)) {
                run = nil
                guard wanted else { return }
                try? await Task.sleep(for: .seconds(1))
                if !Task.isCancelled { run = Run(text: text, since: .now) }
            }
    }

    /// Letters leave and arrive through a fade about two letters wide, so none is seen cut down
    /// to a stroke. The leading one is off while the line is at rest.
    private func edges(_ moved: CGFloat) -> some View {
        let lead = Double(min(1, max(0, moved / (8 * unit))))
        return HStack(spacing: 0) {
            LinearGradient(colors: [.black.opacity(1 - lead), .black], startPoint: .leading, endPoint: .trailing)
                .frame(width: 14 * unit)
            Color.black
            LinearGradient(
                stops: [.init(color: .black, location: 0), .init(color: .black.opacity(0.75), location: 0.35), .init(color: .clear, location: 1)],
                startPoint: .leading,
                endPoint: .trailing
            )
            .frame(width: 28 * unit)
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

/// Now Playing's lyrics, the step after the stars when Labs › Lyrics is on. Timed lines follow the
/// song, the line being sung highlighted as a menu row is. Plain lines are scrolled by the wheel,
/// and so are timed ones, which go back to following the song when the wheel stops.
private struct LyricsScreen: View {
    let model: AppModel
    let track: Track
    let metrics: LCDMetrics
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// How tall each line is, and all of them together. Heights, not places: a place read while the
    /// lines are moving is a place part of the way there, and the list chased it in a stutter.
    @State private var lineHeights: [Int: CGFloat] = [:]
    @State private var linesHeight: CGFloat = 0

    var body: some View {
        let m = metrics
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 6 * m.unit) {
                SlidingText(text: "\(shownTitle(track.title)) · \(shownArtist(track.artist))", font: .lcd(11.5 * m.unit), active: true, unit: m.unit)
                Text(clock(model.playback.track?.id == track.id ? model.elapsed : 0))
                    .font(.lcd(11.5 * m.unit).monospacedDigit())
                    .fixedSize()
            }
            .foregroundStyle(Theme.lcdSecondary)
            .padding(.horizontal, 13 * m.unit)
            .padding(.top, 8 * m.unit)
            .padding(.bottom, 5 * m.unit)
            Group {
                switch model.lyricsState(for: track) {
                case .found(let lyrics):
                    lines(lyrics)
                case .notFound:
                    note("No lyrics found")
                case .failed:
                    note("Could not get lyrics from \(model.navigation.settings.lyricsServer?.host ?? "the server").")
                case .loading, nil:
                    note("Looking for lyrics…")
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        // Asked for when the screen shows a song, and again when the song changes under it.
        .task(id: track.id) { model.wantLyrics(for: track) }
    }

    private func note(_ line: String) -> some View {
        Text(line)
            .font(.lcd(15 * metrics.unit, strong: false))
            .foregroundStyle(Theme.lcdInk)
            .padding(.horizontal, 13 * metrics.unit)
            .padding(.top, 6 * metrics.unit)
    }

    private func lines(_ lyrics: Lyrics) -> some View {
        let m = metrics
        let accent = model.navigation.settings.lcd
        let sung = lyrics.isTimed ? currentLyricLine(lyrics, atMillis: model.playingMillis(of: track)) : nil
        let turned = model.lyricsLine(for: track)
        // The line the list is kept at: the one the wheel moved to, else the one being sung.
        let focus = turned ?? sung ?? 0
        // The LCD is drawn through a layer effect, which cannot draw a ScrollView: it came out
        // blank. The lines are moved by hand instead, as the menus move their rows, and clipped.
        return HStack(spacing: 0) {
            GeometryReader { box in
                let gap = 2 * m.unit
                // Where the focused line starts: the lines above it, each with the gap after it.
                let top = (0..<focus).reduce(CGFloat(0)) { $0 + (lineHeights[$1] ?? 0) + gap }
                let wanted = top - (lyrics.isTimed ? box.size.height * 0.33 : 0)
                let shift = max(0, min(wanted, linesHeight - box.size.height))
                VStack(alignment: .leading, spacing: gap) {
                    ForEach(Array(lyrics.lines.enumerated()), id: \.offset) { index, line in
                        let current = index == sung
                        let words = line.text.isEmpty ? " " : line.text
                        // A line too long for the screen goes on to a second row instead of being
                        // cut short. Each line takes the rows it needs in the bold face of the
                        // line being sung, so it keeps them when it is sung and nothing below moves.
                        Text(words)
                            .font(.lcd(14.5 * m.unit, strong: true))
                            .fixedSize(horizontal: false, vertical: true)
                            .hidden()
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .overlay(alignment: .topLeading) {
                                Text(words)
                                    .font(.lcd(14.5 * m.unit, strong: current))
                                    .foregroundStyle(current ? Color.white : lyrics.isTimed && sung.map { index < $0 } == true ? Theme.lcdSecondary : Theme.lcdInk)
                            }
                            .padding(.horizontal, 13 * m.unit)
                            .padding(.vertical, 2 * m.unit)
                            .background {
                                if current {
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
                            .background {
                                GeometryReader { place in
                                    Color.clear.preference(key: LyricLineHeights.self, value: [index: place.size.height])
                                }
                            }
                    }
                }
                .padding(.bottom, 8 * m.unit)
                .background {
                    GeometryReader { all in Color.clear.preference(key: LyricLinesHeight.self, value: all.size.height) }
                }
                .offset(y: -shift)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.3), value: shift)
            }
            .clipped()
            .onPreferenceChange(LyricLineHeights.self) { lineHeights = $0 }
            .onPreferenceChange(LyricLinesHeight.self) { linesHeight = $0 }
            if lyrics.lines.count > m.rows {
                ScrollGauge(top: min(max(0, focus - (lyrics.isTimed ? m.rows / 3 : 0)), lyrics.lines.count - m.rows), visible: m.rows, count: lyrics.lines.count, accent: accent)
                    .frame(width: 9 * m.unit)
                    .padding(.vertical, 3 * m.unit)
                    .padding(.trailing, 2 * m.unit)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Lyrics")
        .accessibilityValue(lyrics.isTimed && lyrics.lines.indices.contains(focus) ? lyrics.lines[focus].text : lyrics.lines.map(\.text).joined(separator: "\n"))
    }

}

/// How tall each lyric line is, by its place in the song, for where the list is kept. Timed lines
/// keep the one being sung a third of the way down, with what comes next below it; plain lines
/// move from the top.
private struct LyricLineHeights: PreferenceKey {
    static let defaultValue: [Int: CGFloat] = [:]
    static func reduce(value: inout [Int: CGFloat], nextValue: () -> [Int: CGFloat]) {
        value.merge(nextValue()) { $1 }
    }
}

/// How tall the lyric lines are together, so the last line stops at the bottom of the screen.
private struct LyricLinesHeight: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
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
                        .buttonStyle(LCDButton())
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
                            SlidingText(text: shownTitle(albums[chosen].title), font: .lcd(16 * m.unit), active: true, unit: m.unit)
                            Text(shownArtist(albums[chosen].artist))
                                .font(.lcd(12.5 * m.unit, strong: false))
                                .foregroundStyle(Theme.lcdSecondary)
                                .lineLimit(1)
                                .truncationMode(.tail)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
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
        // Going round is hidden only where the shelf is longer than what shows. On a short shelf a
        // cover would fly across the front to get to the other end.
        guard count > 7 else { return slot - chosen }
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
        // One piece while it turns and moves: a cover that arrives meanwhile goes along.
        .geometryGroup()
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
    /// A book's cover is shown whole, in the middle of the square and edged where it ends.
    var whole = false

    var body: some View {
        if whole, let image {
            Image(uiImage: image)
                .resizable()
                .interpolation(.high)
                .aspectRatio(contentMode: .fit)
                .overlay(Rectangle().strokeBorder(Theme.lcdInk.opacity(0.35), lineWidth: 1))
        } else {
            filled
        }
    }

    private var filled: some View {
        // The picture fills the square the sleeve is given and is cut to it. Filled on its own, a
        // cover that is not square grows past that square and over the screen around it.
        Color.clear
            .overlay {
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
