import ImageIO
import OnePodCore
import SwiftUI
import UIKit

/// Keys on a search strip. The wheel walks them and the center types one.
enum SearchKeys {
    static let all: [String] = ["⌫", "␣"] + "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".map(String.init)
    /// The strip opens on A, with space and delete one and two steps to its left.
    static let start = 2

    static func type(_ key: String, into query: inout String) {
        switch key {
        case "⌫": if !query.isEmpty { query.removeLast() }
        case "␣": if !query.isEmpty, !query.hasSuffix(" ") { query += " " }
        default: if query.count < 40 { query += query.isEmpty ? key : key.lowercased() }
        }
    }
}

extension Page {
    var isSearch: Bool {
        switch self {
        case .search, .podcastSearch, .serverSearch, .radioSearch, .archiveSearch: return true
        default: return false
        }
    }
}

/// Decoded covers: the last ones used kept whatever happens, and more as memory allows. See
/// `RecentItems` for why both.
@MainActor
final class CoverCache {
    private let spare = NSCache<NSString, UIImage>()
    private var recent: RecentItems<UIImage>

    init(megabytes: Int, keep: Int = 24) {
        spare.totalCostLimit = megabytes * 1024 * 1024
        recent = RecentItems(capacity: keep)
    }

    func image(_ key: String) -> UIImage? {
        if let image = recent.value(for: key) { return image }
        guard let image = spare.object(forKey: key as NSString) else { return nil }
        recent.set(image, for: key)
        return image
    }

    func hold(_ image: UIImage, _ key: String) {
        let cost = (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0)
        spare.setObject(image, forKey: key as NSString, cost: cost)
        recent.set(image, for: key)
    }

    func remove(_ key: String) {
        spare.removeObject(forKey: key as NSString)
        recent.remove(key)
    }

    func removeAll() {
        spare.removeAllObjects()
        recent.removeAll()
    }
}

/// Where a cover stands for the screen: decoded and ready, being decoded off the main thread, or
/// not there. While one is being decoded nothing else is looked for, so a song whose own picture
/// is a moment away does not go asking online.
enum CoverState {
    case ready(UIImage)
    case pending
    case none

    var image: UIImage? {
        if case .ready(let image) = self { return image }
        return nil
    }
}

/// Covers and artist details. Pictures inside the listener's own files are read locally.
/// Anything fetched comes from MusicBrainz, or Wikidata where that has no answer, and the Cover
/// Art Archive, and only after "Online lookup" is switched on in Settings. Searches go out one a second.
@MainActor
@Observable
final class Lookup {
    enum ArtistState: Equatable {
        case searching
        case found(ArtistInfo)
        case unknown
        case unreachable
    }

    /// Goes up whenever a cover may have arrived, so a view that asked for one draws again.
    private(set) var arrivals = 0
    private(set) var artists: [String: ArtistState] = [:]

    /// Where an online cover stands while it is not on the phone.
    private enum Fetch {
        case queued
        /// The database has no cover for it. Asked again after this date.
        case missing(until: Date)
        /// The database or the archive did not answer. Asked again after this date.
        case failed(tries: Int, retryAt: Date)
    }

    private struct Wanted {
        var key: String
        var artist: String
        var album: String
        var tries: Int
        /// Asked for by something on screen, not ahead of time.
        var visible = false
    }

    private enum Found {
        case cover(Data, UIImage)
        case nothing
        /// The archive that holds the pictures did not answer for this one.
        case tryLater
        /// Neither catalogue can be reached, so there is no use asking about the next album.
        case closed
        /// Put aside, unfinished, for a cover something on screen is waiting for.
        case setAside
    }

    /// Albums the database had no cover for, and when to ask again. Kept so each launch does not ask afresh.
    private struct Misses: Codable {
        var search = Lookup.searchVersion
        var until: [String: Date] = [:]
    }

    /// Raised when the search gets better, so albums it missed before are asked for again.
    private static let searchVersion = 4

    @ObservationIgnored private let directory: URL
    /// Decoded covers. A cover is over a megabyte once decoded and a library has thousands, so
    /// this holds the ones in use and lets the rest go. They are read back from the phone when needed.
    @ObservationIgnored private let pictures = CoverCache(megabytes: 96)
    /// Tracks known to have no picture of their own, so the library is not asked on every frame.
    @ObservationIgnored private var bare: Set<String> = []
    /// Covers being decoded now, by their key in `pictures`.
    @ObservationIgnored private var decoding: Set<String> = []
    /// Pictures let go while they were being decoded. What comes of those is not kept.
    @ObservationIgnored private var outdated: Set<String> = []
    /// Albums with no fetched cover on the phone.
    @ObservationIgnored private var unfetched: Set<String> = []
    @ObservationIgnored private var fetches: [String: Fetch] = [:]
    @ObservationIgnored private var misses = Misses()
    @ObservationIgnored private var waiting: [Wanted] = []
    @ObservationIgnored private var worker: Task<Void, Never>?
    /// True from when online lookup is switched off until something asks again.
    @ObservationIgnored private var halted = false
    /// The database could not be reached, and is left alone until then.
    @ObservationIgnored private var databaseClosedUntil = Date.distantPast
    @ObservationIgnored private var databaseClosures = 0
    /// How many times in a row nothing could be reached.
    @ObservationIgnored private var closures = 0
    /// When the last request to the database was answered, or gave up. See `turn`.
    @ObservationIgnored private var lastAnswer = Date.distantPast
    /// True while a request to the database has its turn.
    @ObservationIgnored private var asking = false
    /// Requests waiting for their turn, first come first served.
    @ObservationIgnored private var inLine: [CheckedContinuation<Void, Never>] = []
    /// Called when a cover has arrived, for whoever shows covers outside the views.
    @ObservationIgnored var onArrival: (() -> Void)?

    init(root: URL) {
        directory = root.appendingPathComponent("Covers", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        if let data = try? Data(contentsOf: missesFile), let saved = try? JSONDecoder().decode(Misses.self, from: data),
           saved.search == Self.searchVersion {
            misses = saved
            for (key, until) in saved.until where until > .now { fetches[key] = .missing(until: until) }
        }
    }

    private var missesFile: URL { directory.appendingPathComponent("misses.json") }

    /// A picture at the size the screen shows it, decoded here and now so it does not appear a frame late.
    nonisolated static func picture(_ data: Data, maxPixel: Int = 600) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixel,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
    }

    private func hold(_ image: UIImage, as key: String) {
        pictures.hold(image, key)
    }

    /// The picture inside a file. Reading the few kilobytes kept for it is quick and happens here.
    /// Decoding it takes milliseconds, enough to make the wheel stutter, so that happens off the
    /// main thread and the screen draws again when it is done.
    func embedded(_ id: TrackID, read: () -> EmbeddedArtwork?) -> CoverState {
        _ = arrivals
        let key = "track/" + id.rawValue
        if let image = pictures.image(key) { return .ready(image) }
        if bare.contains(id.rawValue) { return .none }
        if decoding.contains(key) { return .pending }
        guard let art = read() else {
            bare.insert(id.rawValue)
            return .none
        }
        decode(art.bytes, as: key) { [weak self] in self?.bare.insert(id.rawValue) }
        return .pending
    }

    /// Decodes a picture off the main thread and keeps it. `failed` runs when it is not a picture.
    private func decode(_ bytes: Data, as key: String, failed: @escaping () -> Void) {
        decoding.insert(key)
        Task { [weak self] in
            let image = await Task.detached(priority: .userInitiated) { Self.picture(bytes) }.value
            guard let self else { return }
            self.decoding.remove(key)
            if self.outdated.remove(key) != nil {
                // The picture it came from is not the one to show any more. Drawing again reads the new one.
                self.arrivals += 1
                return
            }
            if let image { self.hold(image, as: key) } else { failed() }
            self.arrivals += 1
            if image != nil { self.onArrival?() }
        }
    }

    /// A cover one song of an album has shown, lent to the other songs of that album wherever they
    /// came from. It is kept with the covers found online, in memory only.
    func share(_ image: UIImage, artist: String, album: String) {
        guard !album.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        let key = "album/" + coverCacheKey(artist: artist, album: album)
        if pictures.image(key) !== image { hold(image, as: key) }
    }

    /// A song's picture changed where it came from. The one decoded before is let go, so it is read
    /// again: its own picture first, as always, and otherwise the new one.
    func refresh(coverFor id: TrackID) {
        let key = "track/" + id.rawValue
        pictures.remove(key)
        // The old one may still be on its way, and must not land after the new one.
        if decoding.contains(key) { outdated.insert(key) }
        found(coverFor: id)
    }

    /// A cover was found for a track that had none. Whatever shows it draws again.
    func found(coverFor id: TrackID) {
        bare.remove(id.rawValue)
        arrivals += 1
        onArrival?()
    }

    /// A cover found earlier, or nil while one is looked for. With `fetch` off nothing is requested.
    func cover(artist: String, album: String, fetch: Bool) -> UIImage? {
        _ = arrivals
        guard !album.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        let key = coverCacheKey(artist: artist, album: album)
        if let image = pictures.image("album/" + key) { return image }
        // One fetched before is on the phone. It is decoded off the main thread, and nothing is
        // asked online meanwhile.
        if !unfetched.contains(key) {
            if decoding.contains("album/" + key) { return nil }
            if let data = try? Data(contentsOf: file(key)) {
                decode(data, as: "album/" + key) { [weak self] in self?.unfetched.insert(key) }
                return nil
            }
            unfetched.insert(key)
        }
        guard fetch else { return nil }
        if case .queued = fetches[key] {
            // Asked for ahead of time and now on screen: it goes to the front of the line.
            if let place = waiting.firstIndex(where: { $0.key == key }) {
                var wanted = waiting.remove(at: place)
                wanted.visible = true
                waiting.append(wanted)
            }
            return nil
        }
        if let tries = mayAsk(key) {
            fetches[key] = .queued
            waiting.append(Wanted(key: key, artist: artist, album: album, tries: tries, visible: true))
            work()
        }
        return nil
    }

    /// Looks for covers nothing on screen needs yet. They wait behind any that is on screen.
    func prefetch(_ albums: [(artist: String, album: String)]) {
        for (artist, album) in albums where !album.trimmingCharacters(in: .whitespaces).isEmpty {
            let key = coverCacheKey(artist: artist, album: album)
            guard !FileManager.default.fileExists(atPath: file(key).path) else { continue }
            if case .queued = fetches[key] { continue }
            guard let tries = mayAsk(key) else { continue }
            fetches[key] = .queued
            waiting.insert(Wanted(key: key, artist: artist, album: album, tries: tries), at: 0)
        }
        work()
    }

    /// Online lookup was switched off. Nothing more is asked, not even what was half asked.
    func stopFetching() {
        halted = true
        for wanted in waiting { fetches[wanted.key] = nil }
        waiting = []
    }

    /// How often an album has been asked for and failed, or nil when it is not its turn again yet.
    private func mayAsk(_ key: String) -> Int? {
        switch fetches[key] {
        case .queued: return nil
        case .missing(let until): return until > .now ? nil : 0
        case .failed(let count, let retryAt): return retryAt > .now ? nil : count
        case nil: return 0
        }
    }

    private func file(_ key: String) -> URL { directory.appendingPathComponent(key + ".jpg") }

    /// One album at a time. The one asked for last goes first: it is the one on screen.
    private func work() {
        halted = false
        guard worker == nil else { return }
        worker = Task { [weak self] in
            while let self, let wanted = self.waiting.popLast() {
                let found = await self.find(wanted)
                if self.halted {
                    self.fetches[wanted.key] = nil
                    continue
                }
                if case .setAside = found {
                    // Back in line behind what is on screen, ahead of what was asked for ahead of time.
                    self.waiting.insert(wanted, at: self.waiting.firstIndex(where: \.visible) ?? self.waiting.count)
                    continue
                }
                if case .closed = found {
                    // Everything waits together, longer each time: a minute, two, up to ten.
                    self.waiting.append(wanted)
                    self.closures += 1
                    try? await Task.sleep(for: .seconds(min(600, 60 * pow(2, Double(self.closures - 1)))))
                    continue
                }
                self.closures = 0
                switch found {
                case .closed, .setAside: break
                case .cover(let bytes, let image):
                    await PageClock.settled()
                    try? bytes.write(to: self.file(wanted.key), options: .atomic)
                    self.hold(image, as: "album/" + wanted.key)
                    self.unfetched.remove(wanted.key)
                    self.fetches[wanted.key] = nil
                    self.arrivals += 1
                    self.onArrival?()
                case .nothing:
                    let until = Date.now.addingTimeInterval(14 * 86_400)
                    self.fetches[wanted.key] = .missing(until: until)
                    self.misses.until[wanted.key] = until
                    if let data = try? JSONEncoder().encode(self.misses) { try? data.write(to: self.missesFile, options: .atomic) }
                case .tryLater:
                    // Busy or out of reach. It is asked for again by itself, later each time.
                    let wait = min(600, 15 * pow(2, Double(wanted.tries)))
                    self.fetches[wanted.key] = .failed(tries: wanted.tries + 1, retryAt: Date.now.addingTimeInterval(wait))
                    Task { [weak self] in
                        try? await Task.sleep(for: .seconds(wait + 0.5))
                        guard let self, !self.halted, wanted.tries < 6, case .failed = self.fetches[wanted.key] else { return }
                        self.fetches[wanted.key] = .queued
                        self.waiting.insert(Wanted(key: wanted.key, artist: wanted.artist, album: wanted.album, tries: wanted.tries + 1), at: 0)
                        self.work()
                    }
                }
            }
            self?.worker = nil
        }
    }

    /// Tries each search of the database in turn, and for each the matches it gives, until one has
    /// a front cover. Then the other catalogue, which also stands in while the database is down.
    private func find(_ wanted: Wanted) async -> Found {
        var unanswered = false
        var reached = false
        var tried: Set<String> = []
        /// A search for an album nobody is looking at makes way, between two questions, for one
        /// that is on screen. Without this the one on screen waited behind every question of it.
        func makeWay() -> Bool { !wanted.visible && waiting.contains(where: \.visible) }
        func cover(among ids: [String]) async -> Found? {
            for id in ids where tried.insert(id).inserted {
                guard !halted else { return .tryLater }
                if makeWay() { return .setAside }
                switch await front(of: id) {
                case .cover(let bytes, let image): return .cover(bytes, image)
                case .nothing: continue
                case .setAside: return .setAside
                case .tryLater, .closed: unanswered = true
                }
            }
            return nil
        }
        if databaseClosedUntil > .now {
            unanswered = true
        } else {
            for search in coverLookupURLs(artist: wanted.artist, album: wanted.album) {
                guard !halted else { return .tryLater }
                if makeWay() { return .setAside }
                guard let reply = await ask(search) else {
                    unanswered = true
                    databaseClosures += 1
                    databaseClosedUntil = Date.now.addingTimeInterval(min(900, 60 * pow(2, Double(databaseClosures - 1))))
                    break
                }
                reached = true
                databaseClosures = 0
                let matches = rankCoverMatches(reply, artist: wanted.artist, album: wanted.album)
                if let found = await cover(among: Array(matches.prefix(4))) { return found }
            }
        }
        guard !halted else { return .tryLater }
        if makeWay() { return .setAside }
        if let search = catalogueSearchURL(artist: wanted.artist, album: wanted.album) {
            if let reply = await ask(search), let ids = parseCatalogueSearch(reply) {
                reached = true
                if let address = catalogueEntriesURL(ids) {
                    if let entries = await ask(address) {
                        let matches = rankCatalogueMatches(entries, order: ids, artist: wanted.artist, album: wanted.album)
                        if let found = await cover(among: Array(matches.prefix(3))) { return found }
                    } else {
                        unanswered = true
                    }
                }
            } else {
                unanswered = true
            }
        }
        if !reached { return .closed }
        return unanswered ? .tryLater : .nothing
    }

    /// The front cover of a release group, in the first size the archive has. The archive drops
    /// connections when it is busy, so each is tried again before the next.
    private func front(of id: String) async -> Found {
        let addresses = coverImageURLs(releaseGroup: id)
        var missing: Set<String> = []
        for address in addresses {
            for attempt in 1...3 {
                guard !halted else { return .tryLater }
                if let (bytes, response) = try? await URLSession.shared.data(for: Self.request(address)),
                   let status = (response as? HTTPURLResponse)?.statusCode {
                    if status == 200, let image = Self.picture(bytes) {
                        // Kept at the size the screen shows it. The archive's own can be many megabytes.
                        let kept = EmbeddedArtwork(mime: "", bytes: bytes).map { shrunkCover($0).bytes } ?? bytes
                        return .cover(kept, image)
                    }
                    if status == 404 {
                        missing.insert(address.lastPathComponent)
                        break
                    }
                }
                try? await Task.sleep(for: .seconds(Double(attempt) * 0.8))
            }
            // Neither at the usual size nor in full: there is no front cover.
            if missing.isSuperset(of: ["front-500", "front"]) { return .nothing }
        }
        return .tryLater
    }

    /// One search, in its turn. The database answers 503 when it is busy, which is often, so that
    /// is asked again a few times before giving up. Nil means it could not be reached.
    private func ask(_ url: URL) async -> Data? {
        for attempt in 1...3 {
            await turn()
            guard !halted || artists.values.contains(.searching) else {
                answered()
                return nil
            }
            let reply = try? await URLSession.shared.data(for: Self.request(url, timeout: 12))
            answered()
            if let (data, response) = reply,
               let status = (response as? HTTPURLResponse)?.statusCode {
                if status == 200 { return data }
                // A refused question has no answer to wait for. It counts as no match.
                if status != 503, status != 429, status < 500 { return Data() }
            }
            try? await Task.sleep(for: .seconds(Double(attempt) * 2))
        }
        return nil
    }

    /// Waits for this request's place in line: one a second to the database, whoever is asking.
    /// One request is out at a time, and the next goes 1.1 s after the one before was answered.
    /// Counting from when a request set off was not enough: a first request spends part of its
    /// second opening the connection, and the next, which reuses it, reached the server as little
    /// as 1.01 s after it. Found by the Android port's test. Every turn ends with `answered()`.
    private func turn() async {
        while asking {
            await withCheckedContinuation { inLine.append($0) }
        }
        asking = true
        let wait = lastAnswer.addingTimeInterval(1.1).timeIntervalSinceNow
        if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
    }

    /// The request that had its turn was answered, or gave up. The next in line may go.
    private func answered() {
        lastAnswer = .now
        asking = false
        if !inLine.isEmpty { inLine.removeFirst().resume() }
    }

    func findArtist(_ name: String, again: Bool = false) {
        if let state = artists[name], !again || state == .searching { return }
        if case .found = artists[name] { return }
        guard let url = artistLookupURL(name: name) else {
            artists[name] = .unknown
            return
        }
        artists[name] = .searching
        Task { [weak self] in
            guard let self else { return }
            guard let data = await self.ask(url) else {
                self.artists[name] = .unreachable
                return
            }
            self.artists[name] = parseArtistInfo(data).map { .found($0) } ?? .unknown
        }
    }

    private static func request(_ url: URL, timeout: TimeInterval = 25) -> URLRequest {
        var request = URLRequest(url: url, timeoutInterval: timeout)
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0"
        request.setValue("1Pod/\(version) ( https://1pod.app )", forHTTPHeaderField: "User-Agent")
        return request
    }
}

// MARK: Screens

/// A query line, what it finds, and a strip of keys the wheel walks.
/// Tapping the query line brings up the system keyboard instead.
struct SearchScreen: View {
    var metrics: LCDMetrics
    var accent: LCDAccent
    var placeholder: String
    var query: String
    var keyIndex: Int
    /// 0 is the key strip. Results start at 1.
    var index: Int
    var results: [LCDRow]
    var note: String
    /// Finds a row's cover as the row is drawn.
    var drawn: (LCDRow) -> LCDRow = { $0 }
    var onQueryTap: () -> Void
    var onPick: (Int) -> Void

    var body: some View {
        let m = metrics
        let typing = index == 0
        let visible = max(1, m.rows - 2)
        let top = LCDMetrics.window(previous: max(0, index - visible), selection: max(0, index - 1), visible: visible, count: results.count)
        VStack(spacing: 0) {
            Button(action: onQueryTap) {
                HStack(spacing: 6 * m.unit) {
                    Image(systemName: "magnifyingglass")
                        .font(.lcd(12 * m.unit))
                        .foregroundStyle(Theme.lcdSecondary)
                    Text(query.isEmpty ? placeholder : query)
                        .font(.lcd(m.row * 0.56))
                        .foregroundStyle(query.isEmpty ? Theme.lcdSecondary : Theme.lcdInk)
                        .lineLimit(1)
                        .truncationMode(.head)
                    if typing {
                        TimelineView(.periodic(from: .now, by: 0.5)) { timeline in
                            Rectangle()
                                .fill(Theme.selection(accent))
                                .frame(width: 2 * m.unit, height: m.row * 0.6)
                                .opacity(Int(timeline.date.timeIntervalSinceReferenceDate * 2) % 2 == 0 ? 1 : 0)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 8 * m.unit)
                .frame(height: m.row - 4)
                .background(Color.white.opacity(0.75))
                .overlay(Rectangle().strokeBorder(typing ? Theme.selection(accent) : Theme.lcdRule, lineWidth: 1.5))
                .padding(.horizontal, 4 * m.unit)
                .frame(height: m.row)
            }
            .buttonStyle(LCDButton())
            .accessibilityLabel(placeholder)
            .accessibilityValue(query)

            ForEach(Array(results.enumerated()).dropFirst(top).prefix(visible), id: \.offset) { slot, row in
                Button {
                    onPick(slot)
                } label: {
                    LCDRowView(row: drawn(row), selected: index == slot + 1, accent: accent, metrics: m)
                }
                .buttonStyle(LCDButton())
            }
            if results.isEmpty {
                Text(note)
                    .font(.lcd(12.5 * m.unit, strong: false))
                    .foregroundStyle(Theme.lcdSecondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 10 * m.unit)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            Spacer(minLength: 0)
            keyStrip(m, typing: typing)
        }
        .frame(width: m.body.width, height: m.body.height)
    }

    private func keyStrip(_ m: LCDMetrics, typing: Bool) -> some View {
        let keys = SearchKeys.all
        let cursor = min(max(keyIndex, 0), keys.count - 1)
        let shown = 13
        let cell = m.body.width / CGFloat(shown)
        return HStack(spacing: 0) {
            ForEach(-(shown / 2)...(shown / 2), id: \.self) { offset in
                let slot = ((cursor + offset) % keys.count + keys.count) % keys.count
                Text(keys[slot])
                    .font(.lcd(m.row * 0.56))
                    .frame(width: cell, height: m.row)
                    .foregroundStyle(offset == 0 && typing ? Color.white : Theme.lcdInk.opacity(1 - Double(abs(offset)) * 0.11))
                    .background {
                        if offset == 0 {
                            (typing ? Theme.selection(accent) : Theme.lcdRule)
                                .overlay(LinearGradient(colors: [.white.opacity(0.3), .clear, .black.opacity(0.12)], startPoint: .top, endPoint: .bottom))
                        }
                    }
            }
        }
        .frame(width: m.body.width, height: m.row)
        .background(Theme.lcdTitle.opacity(0.8))
        .overlay(alignment: .top) { Rectangle().fill(Theme.lcdRule).frame(height: 1) }
        .opacity(typing ? 1 : 0.55)
        .accessibilityHidden(true)
    }
}

/// What is known about an artist, and how much of them is in the collection.
struct ArtistInfoScreen: View {
    @Bindable var model: AppModel
    var name: String
    var metrics: LCDMetrics

    var body: some View {
        let m = metrics
        let songs = model.tracks.filter { $0.artist == name }
        let albums = Set(songs.map(\.album).filter { !$0.isEmpty }).count
        VStack(alignment: .leading, spacing: 5 * m.unit) {
            Text(shownArtist(name))
                .font(.lcd(19 * m.unit))
                .lineLimit(2)
                .minimumScaleFactor(0.7)
            Text("\(songs.count) \(songs.count == 1 ? "song" : "songs") · \(albums) \(albums == 1 ? "album" : "albums") here")
                .font(.lcd(12.5 * m.unit, strong: false))
                .foregroundStyle(Theme.lcdSecondary)
            Rectangle().fill(Theme.lcdRule).frame(height: 1)
            details(m)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12 * m.unit)
        .padding(.vertical, 9 * m.unit)
        .frame(width: m.body.width, height: m.body.height, alignment: .topLeading)
    }

    @ViewBuilder
    private func details(_ m: LCDMetrics) -> some View {
        if !model.navigation.settings.lookup {
            note("Artist details come from an online music database. Turn on Online lookup in Settings, Advanced to fetch them.", m)
        } else {
            switch model.lookup.artists[name] {
            case .found(let info):
                VStack(alignment: .leading, spacing: 4 * m.unit) {
                    fact("Kind", [info.kind, info.note].filter { !$0.isEmpty }.joined(separator: ", "), m)
                    fact("From", info.area, m)
                    fact("Active", info.began.isEmpty ? "" : info.began + "–" + info.ended, m)
                    fact("Style", info.tags.joined(separator: ", "), m)
                    Text("Source: MusicBrainz")
                        .font(.system(size: 9.5 * m.unit, weight: .semibold, design: .monospaced))
                        .foregroundStyle(Theme.lcdSecondary)
                        .padding(.top, 2 * m.unit)
                }
            case .unknown:
                note("No confident match for this artist.", m)
            case .unreachable:
                note("Could not reach the database. Press the center to try again.", m)
            case .searching, nil:
                note("Looking up…", m)
            }
        }
    }

    @ViewBuilder
    private func fact(_ label: String, _ value: String, _ m: LCDMetrics) -> some View {
        if !value.isEmpty {
            HStack(alignment: .firstTextBaseline, spacing: 8 * m.unit) {
                Text(label)
                    .font(.lcd(11.5 * m.unit))
                    .foregroundStyle(Theme.lcdSecondary)
                    .frame(width: 44 * m.unit, alignment: .leading)
                Text(value)
                    .font(.lcd(13.5 * m.unit, strong: false))
                    .lineLimit(2)
            }
        }
    }

    private func note(_ text: String, _ m: LCDMetrics) -> some View {
        Text(text)
            .font(.lcd(12.5 * m.unit, strong: false))
            .foregroundStyle(Theme.lcdSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// What the app is, what it does with data, and whose work it shows.
struct AboutScreen: View {
    var metrics: LCDMetrics

    var body: some View {
        let m = metrics
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? ""
        let build = info?["CFBundleVersion"] as? String ?? ""
        VStack(alignment: .leading, spacing: 4 * m.unit) {
            HStack(alignment: .firstTextBaseline) {
                Text("1Pod")
                    .font(.custom("SourceSans3-Bold", size: 24 * m.unit))
                Spacer()
                Text("\(version) (\(build))")
                    .font(.lcd(11.5 * m.unit, strong: false).monospacedDigit())
                    .foregroundStyle(Theme.lcdSecondary)
            }
            Rectangle().fill(Theme.lcdRule).frame(height: 1)
            line("Your music stays on this iPhone. No account, no ads, no analytics. Nothing about you is collected.", m, ink: true)
            line("Podcasts, Radio, LibriVox, Live & Free Music, links you add, Online lookup and your Accounts reach those services and your own servers, and only when you use them or have switched them on.", m)
            line("Metal housing photograph by Michał Sulik, CC BY 3.0, cropped and regraded. Type: Source Sans 3, SIL OFL 1.1.", m)
            line("An independent project. Not made by or connected with Apple.", m)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12 * m.unit)
        .padding(.vertical, 8 * m.unit)
        .frame(width: m.body.width, height: m.body.height, alignment: .topLeading)
    }

    private func line(_ text: String, _ m: LCDMetrics, ink: Bool = false) -> some View {
        Text(text)
            .font(.lcd(10.5 * m.unit, strong: false))
            .foregroundStyle(ink ? Theme.lcdInk : Theme.lcdSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .lineSpacing(0.5)
    }
}
