import Foundation
import OnePodCore
import SwiftUI

/// Internet radio. The stations the listener keeps are on the phone. Lists and searches come from
/// Radio Browser, an open directory, when a page that shows them is opened; a search sends what
/// was typed. A station then plays from its own address.
@MainActor
@Observable
final class RadioDirectory {
    private(set) var saved = SavedStations()
    private(set) var lists: [RadioList: [ServerStation]] = [:]
    private(set) var loading: Set<RadioList> = []
    private(set) var failed: Set<RadioList> = []

    var query = "" {
        didSet { if query != oldValue { searchSoon() } }
    }
    var keyIndex = SearchKeys.start
    private(set) var results: [ServerStation] = []
    private(set) var searching = false
    private(set) var searchNote = ""

    @ObservationIgnored private let file: URL
    @ObservationIgnored private var read: [RadioList: Date] = [:]
    @ObservationIgnored private var searchTask: Task<Void, Never>?
    @ObservationIgnored private let session = URLSession(configuration: .ephemeral)

    init(root: URL) {
        file = root.appendingPathComponent("radio.json")
        if let data = try? Data(contentsOf: file), let kept = try? JSONDecoder().decode(SavedStations.self, from: data) { saved = kept }
    }

    /// Keeps a station, or lets go of one that is kept. Says which it did.
    func toggle(_ station: ServerStation) -> Bool {
        let keep = !saved.holds(station)
        if keep { saved.save(station) } else { saved.remove(station) }
        if let data = try? JSONEncoder().encode(saved) { try? data.write(to: file, options: .atomic) }
        return keep
    }

    /// Asks for a list unless it was read in the last hour.
    func load(_ list: RadioList, force: Bool = false) {
        guard !loading.contains(list), force || lists[list] == nil || Date.now.timeIntervalSince(read[list] ?? .distantPast) > 3600 else { return }
        loading.insert(list)
        failed.remove(list)
        Task {
            defer { loading.remove(list) }
            let found = await stations(at: radioListURL(list))
            await PageClock.settled()
            if let found {
                lists[list] = found
                read[list] = .now
            } else if lists[list] == nil {
                failed.insert(list)
            }
        }
    }

    private func stations(at url: URL?) async -> [ServerStation]? {
        guard let url else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 20)
        request.setValue("1Pod", forHTTPHeaderField: "User-Agent")
        guard let (data, response) = try? await session.data(for: request), (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return parseRadioStations(data)
    }

    /// Waits for typing to settle, then looks for stations by name, and by kind after those.
    private func searchSoon() {
        searchTask?.cancel()
        let term = query.trimmingCharacters(in: .whitespaces)
        guard term.count >= 2 else {
            results = []
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = Task {
            try? await Task.sleep(for: .milliseconds(650))
            guard !Task.isCancelled else { return }
            var found: [ServerStation] = []
            var answered = false
            for url in radioSearchURLs(term: term) {
                let more = await stations(at: url)
                guard !Task.isCancelled else { return }
                if let more {
                    answered = true
                    found += more.filter { station in !found.contains { $0.id == station.id } }
                }
            }
            results = found
            searchNote = !answered ? "Could not reach the radio directory." : found.isEmpty ? "No stations found." : ""
            searching = false
        }
    }
}

extension AppModel {
    /// Radio: the stations kept, then where to find more.
    /// Keeps a station, or lets it go. The kept ones come first in Radio, so the way back there
    /// follows the row it was left at.
    func keepOrLetGo(_ station: ServerStation) -> Bool {
        let before = radio.saved.stations.count
        let kept = radio.toggle(station)
        let moved = radio.saved.stations.count - before
        navigation.backStack = navigation.backStack.map { page in
            if case .radio(let index) = page, index >= before { return .radio(index: index + moved) }
            return page
        }
        return kept
    }

    func radioRows() -> [PageRow] {
        let kept = radio.saved.stations
        var rows = kept.map { stationRow($0, among: kept, hint: "") }
        rows.append(PageRow("Popular", "›") { [weak self] in self?.openRadioList(.popular) })
        // The country the phone is set to, whose stations are likely wanted most.
        if let code = Locale.current.region?.identifier, code.count == 2 {
            let list = RadioList.country(code)
            rows.append(PageRow(list.title, "›") { [weak self] in self?.openRadioList(list) })
        }
        rows += [
            PageRow("Genres", "›") { [weak self] in self?.open(.radioGenres(index: 0)) },
            PageRow("Search", "›") { [weak self] in self?.open(.radioSearch(index: 0)) },
        ]
        if kept.isEmpty { rows.append(PageRow("Hold the center on a station to keep it.")) }
        return rows
    }

    func radioGenreRows() -> [PageRow] {
        RadioList.genres.map { name in PageRow(name, "›") { [weak self] in self?.openRadioList(.genre(name)) } }
    }

    func radioListRows(_ list: RadioList) -> [PageRow] {
        guard let found = radio.lists[list] else {
            return [PageRow(radio.failed.contains(list) ? "Could not load. Press to retry." : "Loading…") { [weak self] in self?.radio.load(list, force: true) }]
        }
        guard !found.isEmpty else { return [PageRow("No stations found.")] }
        return found.map { stationRow($0, among: found, hint: $0.country ?? "") }
    }

    private func stationRow(_ station: ServerStation, among list: [ServerStation], hint: String) -> PageRow {
        let playing = stationTrack(station)?.id == playback.track?.id && playback.track != nil
        let mark = playing ? "▶" : !hint.isEmpty && radio.saved.holds(station) ? "✓" : hint
        return PageRow(LCDRow(title: station.name, hint: mark), press: { [weak self] in
            self?.tune(station, among: list)
        }, hold: { [weak self] in
            self?.holdStation(station)
        })
    }

    private func openRadioList(_ list: RadioList) {
        radio.load(list)
        openWhenReady(.radioList(list, index: 0)) { !self.radio.loading.contains(list) }
    }

    var radioSearchRows: [LCDRow] {
        radio.results.map { LCDRow(title: $0.name, hint: radio.saved.holds($0) ? "✓" : $0.country ?? "") }
    }

    /// Held on a station, its menu opens: whether it is kept.
    func holdStation(_ station: ServerStation) {
        guard let track = noted(station) else { return }
        heldTracks = [track]
        open(.songMenu(track.id, index: 0))
    }
}
