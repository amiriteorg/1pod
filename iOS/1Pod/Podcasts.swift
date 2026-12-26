import Foundation
import OnePodCore
import SwiftUI
import UIKit

/// Podcasts are the one part of the player that uses the network, and only when asked:
/// a directory search, a feed refresh, or an episode download. A downloaded episode is
/// handed to the library and from then on is an owned file like any other.
@MainActor
@Observable
final class PodcastLibrary {
    private(set) var subscriptions: [PodcastShow] = []
    private(set) var episodes: [String: [PodcastEpisode]] = [:]
    private(set) var loading: Set<String> = []
    private(set) var failed: Set<String> = []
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
    @ObservationIgnored var onDownloaded: ((PodcastEpisode, PodcastRef, URL) -> Void)?
    @ObservationIgnored var onFailed: ((PodcastEpisode) -> Void)?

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
        } else {
            let author = results.first { $0.feed == show.feed }?.author ?? ""
            subscriptions.append(PodcastShow(feed: show.feed, title: show.title, author: author))
            subscriptions.sort { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
            keepCover(show.feed)
        }
        save()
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
                let (data, _) = try await URLSession.shared.data(for: Self.request(secureURL(address)))
                let feed = await Task.detached { parsePodcastFeed(data) }.value
                await PageClock.settled()
                guard !feed.episodes.isEmpty else {
                    if episodes[show.feed] == nil { failed.insert(show.feed) }
                    return
                }
                episodes[show.feed] = episodesKeepingDownloads(feed.episodes, before: episodes[show.feed] ?? [], downloaded: Set(owned.keys))
                refreshed[show.feed] = Date()
                learn(PodcastShow(feed: show.feed, title: show.title.isEmpty ? feed.title : show.title, author: feed.author))
                learnCover(feed.artwork, for: show.feed)
                save()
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

    /// The episode kept as this track was deleted from the phone. It can be downloaded again.
    func forget(track: TrackID) {
        guard showOfTrack[track.rawValue] != nil || owned.values.contains(track.rawValue) else { return }
        // One whose own address is gone cannot be downloaded again, so it leaves the list as well.
        if let feed = showOfTrack[track.rawValue] {
            let gone = Set(owned.filter { $0.value == track.rawValue }.keys)
            episodes[feed]?.removeAll { gone.contains($0.id) && $0.audio.absoluteString == feed }
        }
        owned = owned.filter { $0.value != track.rawValue }
        showOfTrack[track.rawValue] = nil
        titleOfTrack[track.rawValue] = nil
        save()
    }

    /// Downloads an episode, or puts it in line when three are downloading. One already on its way
    /// or in line is not asked for again.
    func download(_ episode: PodcastEpisode, from show: PodcastRef) {
        if case .started(let entry) = line.add(episode.id, (episode, show)) { start(entry) }
    }

    /// Whether an episode is waiting for its turn to download.
    func isWaiting(_ episode: PodcastEpisode) -> Bool {
        line.isWaiting(episode.id)
    }

    private func start(_ entry: DownloadLine<(episode: PodcastEpisode, show: PodcastRef)>.Entry) {
        let episode = entry.job.episode
        progress[episode.id] = 0
        let name = UUID().uuidString + "-" + episodeFileName(title: episode.title, audio: episode.audio)
        downloader.start(id: episode.id, request: Self.request(secureURL(episode.audio)), destination: scratch.appendingPathComponent(name))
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
            guard let item = ended(id) else { return }
            onDownloaded?(item.episode, item.show, url)
            try? FileManager.default.removeItem(at: url)
        case .failed(let id):
            progress[id] = nil
            if let item = ended(id) { onFailed?(item.episode) }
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

    private static func request(_ url: URL) -> URLRequest {
        var request = URLRequest(url: url, cachePolicy: .reloadRevalidatingCacheData, timeoutInterval: 30)
        request.setValue("1Pod/0.1", forHTTPHeaderField: "User-Agent")
        return request
    }

    private func save() {
        // Episodes and cover addresses are kept only for shows that are subscribed or have downloads.
        let kept = heldFeeds
        let saved = Saved(
            subscriptions: subscriptions,
            episodes: episodes.filter { kept.contains($0.key) },
            owned: owned,
            coverAddress: coverAddress.filter { kept.contains($0.key) },
            showOfTrack: showOfTrack,
            known: known.filter { kept.contains($0.key) },
            titleOfTrack: titleOfTrack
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
