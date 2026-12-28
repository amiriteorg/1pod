import OnePodCore
import SwiftUI

/// One row of a page the app fills: what it shows, and what the center does when it is pressed or
/// held on it. A row with nothing to do only says something.
@MainActor
struct PageRow {
    var row: LCDRow
    var press: (() -> Void)?
    var hold: (() -> Void)?

    init(_ row: LCDRow, press: (() -> Void)? = nil, hold: (() -> Void)? = nil) {
        self.row = row
        self.press = press
        self.hold = hold
    }

    init(_ title: String, _ hint: String = "", press: (() -> Void)? = nil) {
        self.init(LCDRow(title: title, hint: hint), press: press)
    }
}

extension AppModel {
    /// The rows of the pages that are read and worked in one way: the wheel moves along them, the
    /// center presses or holds the one it is on, and a touch does the same. Nil for any other page.
    func pageRows(_ page: Page) -> [PageRow]? {
        switch page {
        case .podcasts: return podcastRows()
        case .latestEpisodes: return latestRows()
        case .podcastShow(let show, _): return showRows(show)
        case .podcastMenu(let show, _): return showMenuRows(show)
        case .episodeMenu(let show, let episode, _): return episodeMenuRows(episode, of: show)
        case .radio: return radioRows()
        case .radioGenres: return radioGenreRows()
        case .radioList(let list, _): return radioListRows(list)
        case .archive(let shelf, _): return archiveRows(shelf)
        case .archiveItem(let shelf, let item, _): return archiveItemRows(item, on: shelf)
        case .bookServer(let place, _): return bookServerRows(place)
        case .accounts: return accountRows()
        case .advanced: return advancedRows()
        case .storage: return storageRows()
        case .storagePart(let part, _): return storageRows(part)
        default: return nil
        }
    }

    // MARK: Accounts

    /// Settings › Accounts. A place that is signed in to opens; another asks to sign in.
    private func accountRows() -> [PageRow] {
        [
            PageRow("Music server", server.account.map { $0.kind == .subsonic ? server.host : $0.kind.title } ?? "Sign in") { [weak self] in
                guard let self else { return }
                if self.server.account == nil { self.showServerSetup = true } else { self.open(.server(.root, index: 0)) }
            },
            PageRow("Audiobookshelf", books.account.map { _ in books.host } ?? "Sign in") { [weak self] in
                guard let self else { return }
                if self.books.account == nil { self.showBookSetup = true } else { self.openBookPlace(.root) }
            },
            PageRow("Nextcloud", cloud.account.map { _ in cloud.host } ?? "Sign in") { [weak self] in
                guard let self else { return }
                if self.cloud.account == nil { self.showCloudSetup = true } else { self.cloud.list(""); self.open(.cloud("", index: 0)) }
            },
            PageRow("Private podcast", "+") { [weak self] in self?.askForLink(.privatePodcast) },
        ]
    }

    // MARK: Advanced

    private func advancedRows() -> [PageRow] {
        [
            PageRow("Online lookup", navigation.settings.lookup ? "On" : "Off") { [weak self] in self?.toggleLookup() },
            // Turning Lyrics on asks for the server's address first.
            PageRow("Lyrics", navigation.settings.lyricsServer == nil ? "Off" : "On") { [weak self] in
                guard let self else { return }
                if self.navigation.settings.lyricsServer == nil { self.showLyricsSetup = true } else { self.turnOffLyrics() }
            },
            PageRow("Apple Watch", watchPicks.isEmpty ? "›" : "\(watchPicks.count) ›") { [weak self] in self?.open(.watch(index: 0)) },
            PageRow("Export podcasts", podcasts.subscriptions.isEmpty ? "None" : "\(podcasts.subscriptions.count)") { [weak self] in self?.exportShows() },
        ]
    }

    private func toggleLookup() {
        navigation.settings.lookup.toggle()
        if navigation.settings.lookup { prefetchCovers() } else { lookup.stopFetching() }
        try? store.saveSettings(navigation.settings)
    }

    /// The subscribed shows as an OPML file, for another podcast app.
    private func exportShows() {
        guard !podcasts.subscriptions.isEmpty else {
            notice = "Subscribe to a podcast first."
            return
        }
        // A private feed is no use without its name and password, which are never written to a file.
        let shows = podcasts.subscriptions.filter { !podcasts.isPrivate($0.ref) }
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("1Pod podcasts.opml")
        guard !shows.isEmpty, (try? showList(shows).write(to: file, options: .atomic)) != nil else {
            notice = "Only private podcasts here, and those are not exported."
            return
        }
        sharing = SharedFile(url: file)
    }

    // MARK: Storage

    private func shares(_ part: StoragePart) -> [StorageShare] {
        storageShares(part, tracks: owned) { track in
            self.podcasts.show(of: track.id).map { PodcastRef(feed: $0, title: self.podcasts.label(for: track.id)?.show?.title ?? "Podcast") }
        }
    }

    /// Settings › Storage: what takes up the phone, then what could go.
    private func storageRows() -> [PageRow] {
        var rows = StoragePart.allCases.map { part in
            PageRow(part.title, sizeText(shares(part).reduce(0) { $0 + $1.bytes })) { [weak self] in self?.open(.storagePart(part, index: 0)) }
        }
        let heard = owned.filter { podcasts.holds($0.id) && resumePoints.state($0.id) == .played }
        let finished = shares(.books).flatMap { share in share.tracks.first.map { bookmarks[audiobookKey(for: $0).storageKey]?.finished == true } == true ? share.tracks : [] }
        let spares = spareCopies(owned.filter { !podcasts.holds($0.id) }, seconds: expectedDuration(for:))
        for (title, tracks) in [("Heard episodes", heard), ("Finished books", finished), ("Duplicate songs", spares)] where !tracks.isEmpty {
            rows.append(PageRow(title, sizeText(storedBytes(tracks))) { [weak self] in self?.askToDelete(.named(tracks, title.lowercased())) })
        }
        if let free = try? URL(fileURLWithPath: NSHomeDirectory()).resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage {
            rows.append(PageRow("Free on this iPhone", sizeText(free)))
        }
        return rows
    }

    private func storageRows(_ part: StoragePart) -> [PageRow] {
        let found = shares(part)
        guard !found.isEmpty else { return [PageRow("Nothing here")] }
        return found.map { share in
            // A show stays when its episodes go, so the question names the episodes.
            let what = part != .podcasts ? "“\(share.title)”" : share.tracks.count == 1 ? "1 episode" : "\(share.tracks.count) episodes"
            return PageRow(share.title, sizeText(share.bytes)) { [weak self] in self?.askToDelete(.named(share.tracks, what)) }
        }
    }
}

/// A file on its way out of the app, through the system's share sheet.
struct SharedFile: Identifiable {
    let url: URL
    var id: URL { url }
}

struct ShareSheet: UIViewControllerRepresentable {
    let file: SharedFile

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [file.url], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
