import Foundation
import OnePodCore
import UIKit

/// LibriVox audiobooks and the Internet Archive's free music. A list is asked for when its page is
/// opened, and a search sends what was typed; nothing about the listener goes with either. What is
/// downloaded becomes a book or an album in the library like any other.
@MainActor
@Observable
final class ArchiveLibrary {
    /// What an item holds, once it has been opened.
    struct Contents {
        var files: [ArchiveFile]
        var picture: URL?
    }

    private(set) var lists: [ArchiveShelf: [ArchiveItem]] = [:]
    private(set) var contents: [String: Contents] = [:]
    /// Shelves, by their name, and items being asked for, or that could not be read.
    private(set) var loading: Set<String> = []
    private(set) var failed: Set<String> = []
    private(set) var arrivals = 0
    @ObservationIgnored var onArrival: (() -> Void)?

    /// The shelf the search is on. Moving to the other one starts it afresh.
    var shelf = ArchiveShelf.books {
        didSet { if shelf != oldValue { query = ""; keyIndex = SearchKeys.start } }
    }
    var query = "" {
        didSet { if query != oldValue { searchSoon() } }
    }
    var keyIndex = SearchKeys.start
    private(set) var results: [ArchiveItem] = []
    private(set) var searching = false
    private(set) var searchNote = ""

    @ObservationIgnored private var searchTask: Task<Void, Never>?
    @ObservationIgnored let session: URLSession
    @ObservationIgnored private let covers = CoverCache(megabytes: 24)
    @ObservationIgnored private var coverAsked: Set<String> = []

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 40
        configuration.httpAdditionalHeaders = ["User-Agent": "1Pod"]
        session = URLSession(configuration: configuration)
    }

    private func ask(_ url: URL?) async -> Data? {
        guard let url, let (data, response) = try? await session.data(from: url), (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return data
    }

    func load(_ shelf: ArchiveShelf, force: Bool = false) {
        let key = shelf.rawValue
        guard !loading.contains(key), force || lists[shelf] == nil else { return }
        loading.insert(key)
        failed.remove(key)
        Task {
            defer { loading.remove(key) }
            let found = await ask(archiveListURL(shelf)).flatMap(parseArchiveList)
            await PageClock.settled()
            if let found { lists[shelf] = found } else { failed.insert(key) }
        }
    }

    func open(_ item: ArchiveItem, on shelf: ArchiveShelf, force: Bool = false) {
        guard !loading.contains(item.id), force || contents[item.id] == nil else { return }
        loading.insert(item.id)
        failed.remove(item.id)
        Task {
            defer { loading.remove(item.id) }
            let data = await ask(archiveItemURL(item.id))
            let read = await Task.detached { () -> Contents? in
                guard let data, let files = parseArchiveFiles(data, shelf: shelf) else { return nil }
                return Contents(files: files, picture: archivePictureURL(item.id, data))
            }.value
            await PageClock.settled()
            if let read { contents[item.id] = read } else { failed.insert(item.id) }
        }
    }

    /// The small picture an item is listed with.
    func cover(_ id: String) -> UIImage? {
        _ = arrivals
        if let image = covers.image(id) { return image }
        guard coverAsked.insert(id).inserted, let url = archiveCoverURL(id) else { return nil }
        Task {
            guard let data = await ask(url), let image = await Task.detached(operation: { Lookup.picture(data) }).value,
                  isArchiveCover(width: Int(image.size.width), height: Int(image.size.height)) else { return }
            await PageClock.settled()
            covers.hold(image, id)
            coverAsked.remove(id)
            arrivals += 1
            onArrival?()
        }
        return nil
    }

    /// The picture to keep with an item's files: its own, or the small one.
    func picture(_ item: ArchiveItem) async -> EmbeddedArtwork? {
        for url in [contents[item.id]?.picture, archiveCoverURL(item.id)] {
            if let data = await ask(url), let size = UIImage(data: data)?.size, isArchiveCover(width: Int(size.width), height: Int(size.height)),
               let art = EmbeddedArtwork(mime: "", bytes: data) { return await Task.detached { shrunkCover(art) }.value }
        }
        return nil
    }

    private func searchSoon() {
        searchTask?.cancel()
        let term = query.trimmingCharacters(in: .whitespaces)
        guard term.count >= 2, let url = archiveListURL(shelf, term: term) else {
            results = []
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = Task {
            try? await Task.sleep(for: .milliseconds(650))
            guard !Task.isCancelled else { return }
            let found = await ask(url).flatMap(parseArchiveList)
            guard !Task.isCancelled else { return }
            results = found ?? []
            searchNote = found == nil ? "Could not reach the Internet Archive." : results.isEmpty ? "Nothing found." : ""
            searching = false
        }
    }
}

extension AppModel {
    func archiveRows(_ shelf: ArchiveShelf) -> [PageRow] {
        var rows = [PageRow("Search", "›") { [weak self] in
            self?.archive.shelf = shelf
            self?.open(.archiveSearch(shelf, index: 0))
        }]
        guard let list = archive.lists[shelf] else {
            rows.append(PageRow(archive.failed.contains(shelf.rawValue) ? "Could not load. Press to retry." : "Loading…") { [weak self] in self?.archive.load(shelf, force: true) })
            return rows
        }
        rows += list.map { item in
            PageRow(archiveRow(item), press: { [weak self] in self?.openArchive(item, on: shelf) })
        }
        return rows
    }

    func archiveRow(_ item: ArchiveItem) -> LCDRow {
        LCDRow(title: item.title, hint: item.creator.isEmpty ? "›" : item.creator, thumb: .cover(.archive(item.id)))
    }

    func openArchive(_ item: ArchiveItem, on shelf: ArchiveShelf) {
        archive.open(item, on: shelf)
        openWhenReady(.archiveItem(shelf, item, index: 0)) { !self.archive.loading.contains(item.id) }
    }

    /// A book or an album: download it, or press a part of it to listen first.
    func archiveItemRows(_ item: ArchiveItem, on shelf: ArchiveShelf) -> [PageRow] {
        guard let held = archive.contents[item.id] else {
            return [PageRow(archive.failed.contains(item.id) ? "Could not load. Press to retry." : "Loading…") { [weak self] in self?.archive.open(item, on: shelf, force: true) }]
        }
        guard !held.files.isEmpty else { return [PageRow("Nothing here that 1Pod can play")] }
        let key = "archive/" + item.id
        let paths = held.files.map { archiveLibraryPath(item, $0, shelf: shelf) }
        let here = countOnPhone(paths)
        var rows: [PageRow] = []
        if let row = fetchRow(key) {
            rows = [row]
        } else if here >= paths.count {
            rows = [PageRow("On this iPhone", "›") { [weak self] in self?.openKept(paths[0]) }]
        } else {
            let size = sizeText(held.files.reduce(0) { $0 + $1.byteLength })
            rows = [PageRow(here > 0 ? "Download the Rest" : "Download", here > 0 ? "\(here) of \(paths.count)" : size) { [weak self] in
                self?.keep(item, on: shelf, files: held.files)
            }]
        }
        let playing = playback.track?.id
        rows += held.files.map { file in
            let track = serverTrack(archiveSong(item, file, shelf: shelf))
            return PageRow(file.title, track != nil && track?.id == playing ? "▶" : file.seconds > 0 ? clock(TimeInterval(file.seconds)) : "") { [weak self] in
                self?.listen(to: file, of: item, among: held.files, on: shelf)
            }
        }
        return rows
    }

    private func keep(_ item: ArchiveItem, on shelf: ArchiveShelf, files: [ArchiveFile]) {
        let parts = files.compactMap { file in
            archiveFileURL(item.id, file).map { url in
                Fetch.Part(name: file.title, path: archiveLibraryPath(item, file, shelf: shelf), byteLength: file.byteLength, tags: archiveTags(item, file, shelf: shelf), request: { URLRequest(url: url) })
            }
        }
        fetch("archive/" + item.id, Fetch(title: item.title, parts: parts, session: archive.session, cover: { [weak self] in await self?.archive.picture(item) }))
    }

    /// Plays a part from the Archive, and the rest after it. Nothing is kept.
    private func listen(to file: ArchiveFile, of item: ArchiveItem, among files: [ArchiveFile], on shelf: ArchiveShelf) {
        let list = files.compactMap { file -> Track? in
            let song = archiveSong(item, file, shelf: shelf)
            guard let track = serverTrack(song), let url = archiveFileURL(item.id, file) else { return nil }
            streams[track.id.rawValue] = ArchiveStream(track: track, address: url, item: item, seconds: file.seconds)
            return track
        }
        guard let track = serverTrack(archiveSong(item, file, shelf: shelf)), list.contains(where: { $0.id == track.id }) else { return }
        streamFailure = nil
        play(track, in: list)
    }

    var archiveSearchRows: [LCDRow] { archive.results.map(archiveRow) }
}

/// A recording on the Internet Archive that has been put on a list to play.
struct ArchiveStream {
    var track: Track
    var address: URL
    var item: ArchiveItem
    var seconds: Int
}
