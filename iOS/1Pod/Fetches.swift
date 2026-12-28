import Foundation
import OnePodCore
import UIKit

/// Something being brought into the library from the internet: a LibriVox book, a concert, a book
/// from Audiobookshelf, or a file by its address. It is one row in the line of downloads.
struct Fetch: Sendable {
    /// One file of it, the names it goes under, and where the library keeps it.
    struct Part: Sendable {
        var name: String
        var path: String
        var byteLength: Int64
        /// Nil keeps the names the file has in it.
        var tags: AudioTags?
        /// Made as the file's turn comes, so the key in it has not run out by then. Nil when it cannot be.
        var request: @Sendable @MainActor () async -> URLRequest?
    }

    var title: String
    var parts: [Part]
    /// Sends the requests.
    var session: URLSession
    /// For the listener's own server: a redirect is followed only on that server.
    var sameServer = false
    /// A picture for the files that have none.
    var cover: @Sendable @MainActor () async -> EmbeddedArtwork?
    /// Told the library's id of each part when all are in, nil for one that could not be kept.
    var done: @Sendable @MainActor ([TrackID?]) -> Void = { _ in }
}

/// Follows one download, so its row can say how far it has got.
private final class Follower: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var task: URLSessionTask?
    private let sameServer: Bool

    init(sameServer: Bool) {
        self.sameServer = sameServer
    }

    func urlSession(_ session: URLSession, didCreateTask task: URLSessionTask) {
        lock.withLock { self.task = task }
    }

    var received: Int64 { lock.withLock { task?.countOfBytesReceived ?? 0 } }
    var expected: Int64 { lock.withLock { task?.countOfBytesExpectedToReceive ?? 0 } }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        // Asked in place of the session's own delegate, so it keeps to that one's rule.
        completionHandler(sameServer ? SameServerRedirects.redirected(task, to: request) : LoginStaysHome.redirected(task, to: request))
    }
}

extension AppModel {
    /// Puts something in the line of downloads. One that is in it already is not added again.
    func fetch(_ key: String, _ job: Fetch) {
        guard canAddToLibrary(), !job.parts.isEmpty else { return }
        switch fetchLine.add(key, job) {
        case .started(let entry):
            notice = "Downloading \(job.title)"
            run(entry)
        case .waiting:
            notice = "\(job.title) is in line to download."
        case .already: break
        }
    }

    /// What the Download row is while the download runs or waits: how far it has got, and a press
    /// stops it. It is the same row, so the ones after it do not move.
    func fetchRow(_ key: String) -> PageRow? {
        let row: LCDRow
        if let entry = fetchLine.running.first(where: { $0.key == key }) {
            let hint = entry.job.parts.count > 1 ? entry.count.map { "\($0.done) of \($0.total)" } ?? "…" : "\(Int(fetchShare * 100))%"
            row = LCDRow(title: "Stop Download", hint: hint, progress: fetchShare)
        } else if fetchLine.isWaiting(key) {
            row = LCDRow(title: "Stop Download", hint: "Waiting")
        } else {
            return nil
        }
        return PageRow(row, press: { [weak self] in self?.stopFetch(key) })
    }

    /// Stops a download. The parts that are in stay.
    func stopFetch(_ key: String) {
        let left = fetchLine.leave(key)
        if left.stopped != nil {
            fetchJob?.cancel()
            fetchJob = nil
            fetchShare = 0
        }
        left.started.forEach(run)
    }

    private func run(_ entry: DownloadLine<Fetch>.Entry) {
        let job = entry.job
        fetchShare = 0
        fetchJob = Task { [weak self] in
            guard let self else { return }
            let scratch = newScratchFolder(within: Self.importScratch)
            defer { try? FileManager.default.removeItem(at: scratch) }
            var ids: [TrackID?] = []
            var results: [ImportItemResult] = []
            var art: EmbeddedArtwork?
            var asked = false
            let whole = max(1, job.parts.reduce(0) { $0 + max(0, $1.byteLength) })
            var got: Int64 = 0
            for (index, part) in job.parts.enumerated() {
                if Task.isCancelled { break }
                fetchLine.count(entry.ticket, done: index + 1, of: job.parts.count)
                if let id = try? store.imported(relativePath: part.path, byteLength: part.byteLength, modifiedAtMillis: 0) {
                    ids.append(id)
                    results.append(.duplicate(id))
                    got += part.byteLength
                    fetchShare = min(1, Double(got) / Double(whole))
                    continue
                }
                let before = got
                let file = await download(part, of: job, into: scratch) { [weak self] bytes, expected in
                    guard let self, self.fetchLine.running.contains(where: { $0.ticket == entry.ticket }) else { return }
                    // An address says how long its file is only once it answers.
                    let share = job.parts.count == 1 && expected > 0 ? Double(bytes) / Double(expected) : Double(before + bytes) / Double(whole)
                    if share - self.fetchShare >= 0.01 { self.fetchShare = min(0.99, share) }
                }
                if Task.isCancelled { break }
                got += part.byteLength
                guard let file else {
                    ids.append(nil)
                    results.append(.failed(filename: part.name, reason: .unreadable))
                    continue
                }
                switch await Self.offMain({ Self.stage(file, into: scratch, take: true) }) {
                case .success(var ready):
                    if var tags = part.tags {
                        tags.artwork = ready.tags.artwork
                        tags.compilation = ready.tags.compilation
                        tags.genre = tags.genre ?? ready.tags.genre
                        ready.tags = tags
                    }
                    if ready.tags.artwork == nil {
                        if !asked { art = await job.cover() }
                        asked = true
                        ready.tags.artwork = art
                    }
                    let source = ImportSource(relativePath: part.path, modifiedAtMillis: 0, fileURL: ready.copy, staged: true, tags: ready.tags)
                    let report = (try? store.import([source])) ?? ImportReport(results: [.failed(filename: part.name, reason: .unreadable)])
                    try? FileManager.default.removeItem(at: ready.copy)
                    ids.append(report.added.first ?? report.duplicates.first)
                    results += report.results
                case .failure(let error):
                    try? FileManager.default.removeItem(at: file)
                    ids.append(nil)
                    results.append(stagingFailure(filename: part.name, error: error))
                }
            }
            reloadOwned()
            guard !Task.isCancelled else { return }
            fetchJob = nil
            fetchShare = 0
            let failed = ids.filter { $0 == nil }.count
            job.done(ids)
            notice = failed == 0 ? "\(job.title) is on this iPhone."
                : failed == ids.count ? "Could not download \(job.title)." : "\(job.title): \(failed) of \(ids.count) files could not be downloaded."
            prefetchCovers()
            for next in fetchLine.finish(entry.ticket) { run(next) }
        }
    }

    private func download(_ part: Fetch.Part, of job: Fetch, into scratch: URL, told: @escaping @MainActor (Int64, Int64) -> Void) async -> URL? {
        guard let request = await part.request() else { return nil }
        let follower = Follower(sameServer: job.sameServer)
        let watch = Task {
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(400))
                if !Task.isCancelled { told(follower.received, follower.expected) }
            }
        }
        defer { watch.cancel() }
        guard let (temporary, response) = try? await job.session.download(for: request, delegate: follower) else { return nil }
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            try? FileManager.default.removeItem(at: temporary)
            return nil
        }
        let file = scratch.appendingPathComponent(UUID().uuidString + "." + (part.path as NSString).pathExtension)
        do {
            try FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
            try FileManager.default.moveItem(at: temporary, to: file)
            return file
        } catch {
            return nil
        }
    }

    /// How many files of something are on the phone, by the folder the library keeps them in.
    func countOnPhone(_ paths: [String]) -> Int {
        let wanted = Set(paths)
        return owned.reduce(0) { $0 + (wanted.contains($1.relativePath) ? 1 : 0) }
    }

    /// Opens what was brought in: a book, or an album.
    func openKept(_ path: String) {
        guard let track = owned.first(where: { $0.relativePath == path }) else { return }
        if track.isAudiobook {
            loadChapters(for: track)
            open(.audiobook(audiobookKey(for: track), index: 0))
        } else {
            showOwnedCollection()
            open(.album(AlbumKey(artist: track.groupingArtist, title: track.album), index: 0))
        }
    }
}
