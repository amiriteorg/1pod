import Foundation
import OnePodCore
import SwiftUI
import UIKit

/// Podcasts are the one part of the player that uses the network, and only when asked:
/// a directory search, a feed refresh, or an episode download. A downloaded episode is
/// handed to the library and from then on is an owned file like any other. A feed that asks for a
/// name and password is sent them, and they go to no other host.
@MainActor
@Observable
final class PodcastLibrary {
    private(set) var subscriptions: [PodcastShow] = []
    private(set) var episodes: [String: [PodcastEpisode]] = [:]
    private(set) var loading: Set<String> = []
    private(set) var failed: Set<String> = []
    /// Shows whose feed asked for a name and password, or did not take the ones it was given.
    private(set) var locked: Set<String> = []
    /// Episodes that are not on the phone but were heard, or marked so; and those taken off the
    /// phone before they were heard. Neither is fetched again by itself.
    private(set) var heard: Set<String> = []
    private(set) var letGo: Set<String> = []
    /// Names and passwords of private feeds, by feed. Kept in the keychain.
    private var logins: [String: FeedLogin] = [:]
    @ObservationIgnored private let loginItem = KeychainItem<[String: FeedLogin]>(service: "app.1pod.player.feeds")
    @ObservationIgnored private let privateSession = URLSession(configuration: .ephemeral, delegate: LoginStaysHome(), delegateQueue: nil)
    private(set) var progress: [String: Double] = [:]
    private(set) var owned: [String: String] = [:]
    /// Show covers that have been fetched, by feed.
    private(set) var covers: [String: UIImage] = [:]
    private var coverAddress: [String: String] = [:]
    private var showOfTrack: [String: String] = [:]
    /// Name and author of every show met so far, by feed.
    private var known: [String: PodcastShow] = [:]
    /// The feed's title for each downloaded episode. Kept here because a feed drops old episodes.
    private var titleOfTrack: [String: String] = [:]
    /// Called when a show with downloaded episodes gets a new name or author.
    var onLabelsChanged: (() -> Void)?

    var query = "" {
        didSet { if query != oldValue { searchSoon() } }
    }
    private(set) var results: [PodcastShow] = []
    private(set) var searching = false
    private(set) var searchNote = ""
    var keyIndex = SearchKeys.start

    /// Called on the main actor with the episode, its show, and the downloaded file.
    /// Called when a show's cover has arrived.
    @ObservationIgnored var onCover: (() -> Void)?
    /// The last says whether somebody asked for it.
    @ObservationIgnored var onDownloaded: ((PodcastEpisode, PodcastRef, URL, Bool) -> Void)?
    @ObservationIgnored var onFailed: ((PodcastEpisode) -> Void)?
    /// Called when a show's episodes have been read from its feed.
    @ObservationIgnored var onRefreshed: ((PodcastRef) -> Void)?
    /// Downloads nobody pressed for. One that fails says nothing and is tried another time.
    @ObservationIgnored private var unasked: Set<String> = []

    @ObservationIgnored private let file: URL
    @ObservationIgnored private let scratch: URL
    @ObservationIgnored private let coverFolder: URL
    @ObservationIgnored private var coverAsked: Set<String> = []
    /// Show covers that could not be fetched: how many times, and when last. Asked again later, each time later.
    @ObservationIgnored private var coverFailures: [String: (count: Int, at: Date)] = [:]
    /// Goes up when a cover that failed may be asked for again, so whatever shows it draws again and asks.
    private var coverRetries = 0
    /// Covers read back from the phone. Not observed: they are found while a view is being drawn.
    @ObservationIgnored private var kept: [String: UIImage] = [:]
    @ObservationIgnored private var searchTask: Task<Void, Never>?
    @ObservationIgnored private var refreshed: [String: Date] = [:]
    @ObservationIgnored private lazy var downloader = Downloader { [weak self] event in
        MainActor.assumeIsolated { self?.handle(event) }
    }
    /// Episodes chosen for download, in the order chosen. Three download at once and the rest wait
    /// their turn: the system lets four connections to one server run at once, and a download kept
    /// waiting behind them for longer than its timeout failed without having started.
    private var line = DownloadLine<(episode: PodcastEpisode, show: PodcastRef)>(lanes: 3)

    private struct Saved: Codable {
        var subscriptions: [PodcastShow] = []
        var episodes: [String: [PodcastEpisode]] = [:]
        var owned: [String: String] = [:]
        var coverAddress: [String: String]?
        var showOfTrack: [String: String]?
        var known: [String: PodcastShow]?
        var titleOfTrack: [String: String]?
        var heard: [String]?
        var letGo: [String]?
    }

    init(root: URL) {
        file = root.appendingPathComponent("podcasts.json")
        scratch = FileManager.default.temporaryDirectory.appendingPathComponent("1Pod-podcasts", isDirectory: true)
        coverFolder = root.appendingPathComponent("PodcastCovers", isDirectory: true)
        try? FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: coverFolder, withIntermediateDirectories: true)
        if let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode(Saved.self, from: data) {
            subscriptions = saved.subscriptions
            episodes = saved.episodes
            owned = saved.owned
            coverAddress = saved.coverAddress ?? [:]
            showOfTrack = saved.showOfTrack ?? [:]
            known = saved.known ?? [:]
            titleOfTrack = saved.titleOfTrack ?? [:]
            heard = Set(saved.heard ?? [])
            letGo = Set(saved.letGo ?? [])
            for show in subscriptions where known[show.feed] == nil { known[show.feed] = show }
            // Downloads made before shows were recorded: find each one's show from the cached feeds.
            for (episode, track) in owned where showOfTrack[track] == nil {
                if let feed = episodes.first(where: { $0.value.contains { $0.id == episode } })?.key {
                    showOfTrack[track] = feed
                }
            }
            // Downloads their feed dropped before such were kept in its list. Their own address is
            // gone, so the feed's stands in: nothing is fetched from it while the episode is here.
            for (episode, track) in owned {
                guard let feed = showOfTrack[track], let title = titleOfTrack[track], let address = URL(string: feed),
                      episodes[feed]?.contains(where: { $0.id == episode }) != true else { continue }
                episodes[feed, default: []].append(PodcastEpisode(id: episode, title: title, published: nil, duration: nil, audio: address, byteLength: nil))
            }
        }
        logins = loginItem.load() ?? [:]
        sweepCovers()
    }

    // MARK: Covers

    /// The shows whose covers and episodes are kept on the phone: subscribed, or with downloads.
    private var heldFeeds: Set<String> { Set(subscriptions.map(\.feed)).union(showOfTrack.values) }

    private func coverFile(_ feed: String) -> URL {
        coverFolder.appendingPathComponent(coverCacheKey(artist: "podcast", album: feed) + ".jpg")
    }

    /// Covers on the phone for shows that are neither subscribed nor downloaded from go: a search
    /// shows a page of them, once.
    private func sweepCovers() {
        let wanted = Set(heldFeeds.map { coverFile($0).lastPathComponent })
        for file in (try? FileManager.default.contentsOfDirectory(at: coverFolder, includingPropertiesForKeys: nil)) ?? [] where !wanted.contains(file.lastPathComponent) {
            try? FileManager.default.removeItem(at: file)
        }
    }

    /// Puts the cover of a show that is now held on the phone. It came while the show was only looked at.
    private func keepCover(_ feed: String) {
        let file = coverFile(feed)
        guard let image = covers[feed], !FileManager.default.fileExists(atPath: file.path) else { return }
        try? image.jpegData(compressionQuality: 0.9)?.write(to: file, options: .atomic)
    }

    /// The show's cover, or nil while it is being fetched. A held show's is kept on disk after the first fetch.
    func cover(for feed: String) -> UIImage? {
        _ = coverRetries
        if let image = covers[feed] ?? kept[feed] { return image }
        if let failed = coverFailures[feed], failed.count >= 4 || Date.now < failed.at.addingTimeInterval(Self.retryDelay(failed.count)) {
            return nil
        }
        guard coverAsked.insert(feed).inserted else { return nil }
        let local = coverFile(feed)
        // One fetched before is on the phone. It is read here and now, so it is in place when the page slides in.
        if let data = try? Data(contentsOf: local), let image = Lookup.picture(data) {
            kept[feed] = image
            return image
        }
        // No address yet, so nothing to ask. Learning one asks again.
        guard let address = coverAddress[feed], let url = URL(string: address) else { return nil }
        Task {
            guard let (bytes, response) = try? await URLSession.shared.data(for: Self.request(secureURL(url))),
                  (response as? HTTPURLResponse)?.statusCode == 200,
                  let image = Lookup.picture(bytes)
            else {
                coverFailed(feed)
                return
            }
            coverFailures[feed] = nil
            if heldFeeds.contains(feed) { try? bytes.write(to: local, options: .atomic) }
            await PageClock.settled()
            covers[feed] = image
            onCover?()
        }
        return nil
    }

    /// Notes a show's name and author, so its episodes can be labelled with them.
    func learn(_ show: PodcastShow) {
        var entry = known[show.feed] ?? show
        if !show.title.isEmpty { entry.title = show.title }
        if !show.author.isEmpty { entry.author = show.author }
        guard known[show.feed] != entry else { return }
        known[show.feed] = entry
        if showOfTrack.values.contains(show.feed) { onLabelsChanged?() }
    }

    /// The feed's title and the show for a downloaded episode, or nil for a track that is not one.
    func label(for id: TrackID) -> (title: String?, show: PodcastShow?)? {
        guard let feed = showOfTrack[id.rawValue] else { return nil }
        let show = known[feed] ?? subscriptions.first { $0.feed == feed }
        let title = titleOfTrack[id.rawValue] ?? (episodes[feed] ?? []).first { owned[$0.id] == id.rawValue }?.title
        return (title, show)
    }

    /// Whether an owned track is a downloaded episode. Episodes are listed under Podcasts, not with the music.
    func holds(_ id: TrackID) -> Bool {
        showOfTrack[id.rawValue] != nil
    }

    /// How many owned tracks are episodes. It changes when an episode is downloaded or let go.
    var heldCount: Int { showOfTrack.count }

    func show(of id: TrackID) -> String? {
        showOfTrack[id.rawValue]
    }

    /// The cover for a downloaded episode, found through the show it came from.
    func cover(forTrack id: TrackID) -> UIImage? {
        showOfTrack[id.rawValue].flatMap { cover(for: $0) }
    }

    /// A cover that did not come is asked for again by itself after a while, each time later, as
    /// the music server's are: after 15 seconds, a minute and four minutes, then not while the app is open.
    private func coverFailed(_ feed: String) {
        coverAsked.remove(feed)
        let failures = (coverFailures[feed]?.count ?? 0) + 1
        coverFailures[feed] = (failures, .now)
        guard failures < 4 else { return }
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(Self.retryDelay(failures) + 0.5))
            self?.coverRetries += 1
        }
    }

    private static func retryDelay(_ failures: Int) -> TimeInterval {
        [0, 15, 60, 240][min(max(failures, 0), 3)]
    }

    private func learnCover(_ address: String?, for feed: String) {
        guard let address, coverAddress[feed] != address else { return }
        coverAddress[feed] = address
        coverAsked.remove(feed)
        // Another address is asked at once.
        coverFailures[feed] = nil
    }

    // MARK: Shows

    /// The shows listed under Podcasts: the subscribed ones, and any other that episodes were
    /// downloaded from, so those can be found.
    var shows: [PodcastShow] {
        let subscribed = Set(subscriptions.map(\.feed))
        let others = Set(showOfTrack.values).subtracting(subscribed)
        guard !others.isEmpty else { return subscriptions }
        return (subscriptions + others.map { known[$0] ?? PodcastShow(feed: $0, title: $0, author: "") })
            .sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    func isSubscribed(_ show: PodcastRef) -> Bool {
        subscriptions.contains { $0.feed == show.feed }
    }

    func toggleSubscription(_ show: PodcastRef) {
        if let index = subscriptions.firstIndex(where: { $0.feed == show.feed }) {
            subscriptions.remove(at: index)
            save()
        } else {
            let author = results.first { $0.feed == show.feed }?.author ?? known[show.feed]?.author ?? ""
            subscribe([PodcastShow(feed: show.feed, title: show.title, author: author)])
        }
    }

    /// Subscribes to shows, and says how many were not subscribed to already.
    @discardableResult
    func subscribe(_ shows: [PodcastShow]) -> Int {
        let new = shows.filter { show in !subscriptions.contains { $0.feed == show.feed } }
        guard !new.isEmpty else { return 0 }
        subscriptions += new
        subscriptions.sort { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        for show in new {
            learn(show)
            keepCover(show.feed)
        }
        save()
        return new.count
    }

    /// Subscribes to a show by its address, with what its feed has just answered.
    func add(_ address: URL, _ feed: PodcastFeed, login: FeedLogin?) -> PodcastRef {
        let key = address.absoluteString
        let show = PodcastShow(feed: key, title: feed.title.isEmpty ? address.host ?? key : feed.title, author: feed.author)
        if let login {
            logins[key] = login
            loginItem.save(logins)
        }
        locked.remove(key)
        failed.remove(key)
        episodes[key] = episodesKeepingDownloads(feed.episodes, before: episodes[key] ?? [], downloaded: Set(owned.keys))
        refreshed[key] = Date()
        learnCover(feed.artwork, for: key)
        subscribe([show])
        save()
        return show.ref
    }

    func isPrivate(_ show: PodcastRef) -> Bool { logins[show.feed] != nil }

    /// Everything about a show goes: its subscription, its episodes' names, its cover, and the name
    /// and password of a private one. The downloaded files are the library's, and are deleted there first.
    func remove(_ show: PodcastRef) {
        for entry in line.running + line.waiting where entry.job.show.feed == show.feed { cancel(entry.job.episode) }
        subscriptions.removeAll { $0.feed == show.feed }
        let gone = (episodes[show.feed] ?? []).map(\.id)
        episodes[show.feed] = nil
        // A show and its private feed can list the same episodes. Those of the other are not touched.
        let others = Set(episodes.values.joined().map(\.id))
        heard.subtract(gone.filter { !others.contains($0) })
        letGo.subtract(gone.filter { !others.contains($0) })
        refreshed[show.feed] = nil
        failed.remove(show.feed)
        locked.remove(show.feed)
        kept[show.feed] = nil
        try? FileManager.default.removeItem(at: coverFile(show.feed))
        save()
    }

    /// Reads the feeds of all subscribed shows again that were not read lately.
    func refreshAll() {
        for show in subscriptions { refresh(show.ref) }
    }

    /// Fetches the feed unless it was read in the last ten minutes.
    func refresh(_ show: PodcastRef, force: Bool = false) {
        guard !loading.contains(show.feed) else { return }
        if !force, let last = refreshed[show.feed], Date().timeIntervalSince(last) < 600, episodes[show.feed] != nil { return }
        guard let address = URL(string: show.feed) else {
            failed.insert(show.feed)
            return
        }
        loading.insert(show.feed)
        failed.remove(show.feed)
        Task {
            defer { loading.remove(show.feed) }
            do {
                let request = request(secureURL(address), of: show.feed)
                let session = request.value(forHTTPHeaderField: "Authorization") == nil ? URLSession.shared : privateSession
                let (data, response) = try await session.data(for: request)
                let feed = await Task.detached { parsePodcastFeed(data) }.value
                await PageClock.settled()
                if (response as? HTTPURLResponse)?.statusCode == 401 {
                    locked.insert(show.feed)
                    return
                }
                locked.remove(show.feed)
                guard !feed.episodes.isEmpty else {
                    if episodes[show.feed] == nil { failed.insert(show.feed) }
                    return
                }
                episodes[show.feed] = episodesKeepingDownloads(feed.episodes, before: episodes[show.feed] ?? [], downloaded: Set(owned.keys))
                refreshed[show.feed] = Date()
                learn(PodcastShow(feed: show.feed, title: show.title.isEmpty ? feed.title : show.title, author: feed.author))
                learnCover(feed.artwork, for: show.feed)
                save()
                onRefreshed?(show)
            } catch {
                if episodes[show.feed] == nil { failed.insert(show.feed) }
            }
        }
    }

    // MARK: Episodes

    func trackID(for episode: PodcastEpisode) -> TrackID? {
        owned[episode.id].flatMap { TrackID(rawValue: $0) }
    }

    func remember(_ episode: PodcastEpisode, as track: TrackID, from show: PodcastRef) {
        owned[episode.id] = track.rawValue
        heard.remove(episode.id)
        letGo.remove(episode.id)
        showOfTrack[track.rawValue] = show.feed
        titleOfTrack[track.rawValue] = episode.title
        if known[show.feed] == nil { known[show.feed] = PodcastShow(feed: show.feed, title: show.title, author: "") }
        keepCover(show.feed)
        save()
    }

    func forget(_ episode: PodcastEpisode) {
        owned[episode.id] = nil
        save()
    }

    /// Marks episodes that are not on the phone as heard, or as not.
    func mark(_ episodes: [PodcastEpisode], heard isHeard: Bool) {
        let ids = episodes.map(\.id)
        if isHeard { heard.formUnion(ids) } else { heard.subtract(ids) }
        letGo.subtract(ids)
        save()
    }

    /// The episode kept as this track was deleted from the phone. It can be downloaded again.
    func forget(track: TrackID, heard wasHeard: Bool = false) {
        guard showOfTrack[track.rawValue] != nil || owned.values.contains(track.rawValue) else { return }
        // One whose own address is gone cannot be downloaded again, so it leaves the list as well.
        if let feed = showOfTrack[track.rawValue] {
            let gone = Set(owned.filter { $0.value == track.rawValue }.keys)
            episodes[feed]?.removeAll { gone.contains($0.id) && $0.audio.absoluteString == feed }
            if wasHeard { heard.formUnion(gone) } else { letGo.formUnion(gone) }
        }
        owned = owned.filter { $0.value != track.rawValue }
        showOfTrack[track.rawValue] = nil
        titleOfTrack[track.rawValue] = nil
        save()
    }

    /// Downloads an episode, or puts it in line when three are downloading. One already on its way
    /// or in line is not asked for again.
    func download(_ episode: PodcastEpisode, from show: PodcastRef, asked: Bool = true) {
        if asked { unasked.remove(episode.id) } else if !line.contains(episode.id) { unasked.insert(episode.id) }
        if case .started(let entry) = line.add(episode.id, (episode, show)) { start(entry) }
    }

    /// Whether an episode is downloading or in line to.
    func isComing(_ episode: PodcastEpisode) -> Bool { line.contains(episode.id) }

    /// Stops an episode's download, or takes it out of the line.
    func cancel(_ episode: PodcastEpisode) {
        let left = line.leave(episode.id)
        if left.stopped != nil { downloader.cancel(id: episode.id) }
        progress[episode.id] = nil
        unasked.remove(episode.id)
        left.started.forEach(start)
    }

    /// Auto-download was switched off: what it was fetching is let go.
    func cancelUnasked() {
        for entry in line.running + line.waiting where unasked.contains(entry.key) { cancel(entry.job.episode) }
    }

    /// Whether an episode is waiting for its turn to download.
    func isWaiting(_ episode: PodcastEpisode) -> Bool {
        line.isWaiting(episode.id)
    }

    private func start(_ entry: DownloadLine<(episode: PodcastEpisode, show: PodcastRef)>.Entry) {
        let episode = entry.job.episode
        progress[episode.id] = 0
        let name = UUID().uuidString + "-" + episodeFileName(title: episode.title, audio: episode.audio)
        var request = request(secureURL(episode.audio), of: entry.job.show.feed)
        // Nobody pressed for it, so it waits for Wi-Fi.
        if unasked.contains(episode.id) {
            request.allowsExpensiveNetworkAccess = false
            request.allowsConstrainedNetworkAccess = false
        }
        downloader.start(id: episode.id, request: request, destination: scratch.appendingPathComponent(name))
    }

    /// Takes a download that ended out of the line, and starts the next in its place.
    private func ended(_ id: String) -> (episode: PodcastEpisode, show: PodcastRef)? {
        guard let entry = line.running.first(where: { $0.key == id }) else { return nil }
        for next in line.finish(entry.ticket) { start(next) }
        return entry.job
    }

    private func handle(_ event: Downloader.Event) {
        switch event {
        case .progress(let id, let fraction):
            if let current = progress[id], fraction - current >= 0.01 { progress[id] = fraction }
        case .finished(let id, let url):
            progress[id] = nil
            let asked = unasked.remove(id) == nil
            guard let item = ended(id) else { return }
            onDownloaded?(item.episode, item.show, url, asked)
            try? FileManager.default.removeItem(at: url)
        case .failed(let id):
            progress[id] = nil
            let quiet = unasked.remove(id) != nil
            if let item = ended(id), !quiet { onFailed?(item.episode) }
        }
    }

    // MARK: Search

    /// Waits for typing to settle, then asks the directory.
    private func searchSoon() {
        searchTask?.cancel()
        let term = query.trimmingCharacters(in: .whitespaces)
        guard term.count >= 2, let url = podcastSearchURL(term: term) else {
            results = []
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = Task {
            try? await Task.sleep(for: .milliseconds(650))
            guard !Task.isCancelled else { return }
            do {
                let (data, _) = try await URLSession.shared.data(for: Self.request(url))
                guard !Task.isCancelled else { return }
                results = try parsePodcastSearch(data)
                // The covers of the search before this one are let go.
                let shown = heldFeeds.union(results.map(\.feed))
                for feed in covers.keys where !shown.contains(feed) {
                    covers[feed] = nil
                    coverAsked.remove(feed)
                }
                results.forEach {
                    learn($0)
                    learnCover($0.artwork, for: $0.feed)
                }
                searchNote = results.isEmpty ? "No shows found." : ""
            } catch {
                guard !Task.isCancelled else { return }
                results = []
                searchNote = "Could not reach the directory."
            }
            searching = false
        }
    }

    /// A request to a feed's own host carries the feed's name and password, when it has them.
    private func request(_ url: URL, of feed: String) -> URLRequest {
        var request = Self.request(url)
        if let login = logins[feed], let home = URL(string: feed)?.host, url.host == home {
            request.setValue(login.authorization, forHTTPHeaderField: "Authorization")
        }
        return request
    }

    private static func request(_ url: URL) -> URLRequest {
        var request = URLRequest(url: url, cachePolicy: .reloadRevalidatingCacheData, timeoutInterval: 30)
        request.setValue("1Pod/0.1", forHTTPHeaderField: "User-Agent")
        return request
    }

    private func save() {
        // Episodes and cover addresses are kept only for shows that are subscribed or have downloads.
        let kept = heldFeeds
        // The name and password of a private one go with the last of it. Its page asks for them again.
        let done = logins.keys.filter { !kept.contains($0) }
        if !done.isEmpty {
            for feed in done {
                logins[feed] = nil
                refreshed[feed] = nil
                locked.insert(feed)
            }
            loginItem.save(logins)
        }
        let listed = Set(kept.flatMap { (episodes[$0] ?? []).map(\.id) })
        let saved = Saved(
            subscriptions: subscriptions,
            episodes: episodes.filter { kept.contains($0.key) },
            owned: owned,
            coverAddress: coverAddress.filter { kept.contains($0.key) },
            showOfTrack: showOfTrack,
            known: known.filter { kept.contains($0.key) },
            titleOfTrack: titleOfTrack,
            heard: heard.filter(listed.contains).sorted(),
            letGo: letGo.filter(listed.contains).sorted()
        )
        if let data = try? JSONEncoder().encode(saved) {
            try? data.write(to: file, options: .atomic)
        }
    }
}

/// Runs episode downloads and reports them on the main queue.
private final class Downloader: NSObject, URLSessionDownloadDelegate {
    enum Event {
        case progress(String, Double)
        case finished(String, URL)
        case failed(String)
    }

    private let report: (Event) -> Void
    private var destinations: [Int: (id: String, url: URL)] = [:]
    private lazy var session = URLSession(configuration: .default, delegate: self, delegateQueue: .main)

    init(report: @escaping (Event) -> Void) {
        self.report = report
    }

    func start(id: String, request: URLRequest, destination: URL) {
        let task = session.downloadTask(with: request)
        destinations[task.taskIdentifier] = (id, destination)
        task.resume()
    }

    /// Stops a download. Nothing more is reported about it.
    func cancel(id: String) {
        guard let number = destinations.first(where: { $0.value.id == id })?.key else { return }
        destinations[number] = nil
        session.getAllTasks { $0.first { $0.taskIdentifier == number }?.cancel() }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(LoginStaysHome.redirected(task, to: request))
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        guard let item = destinations[downloadTask.taskIdentifier], totalBytesExpectedToWrite > 0 else { return }
        report(.progress(item.id, min(0.99, Double(totalBytesWritten) / Double(totalBytesExpectedToWrite))))
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard let item = destinations.removeValue(forKey: downloadTask.taskIdentifier) else { return }
        let status = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 200
        guard (200..<300).contains(status) else {
            report(.failed(item.id))
            return
        }
        do {
            // The temporary file is gone when this method returns, so it is moved here.
            try? FileManager.default.removeItem(at: item.url)
            try FileManager.default.moveItem(at: location, to: item.url)
            report(.finished(item.id, item.url))
        } catch {
            report(.failed(item.id))
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard error != nil, let item = destinations.removeValue(forKey: task.taskIdentifier) else { return }
        report(.failed(item.id))
    }
}
