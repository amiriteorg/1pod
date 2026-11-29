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
        case .search, .podcastSearch: return true
        default: return false
        }
    }
}

/// Covers and artist details. Pictures inside the listener's own files are read locally.
/// Anything fetched comes from MusicBrainz and the Cover Art Archive, and only after
/// "Online lookup" is switched on in Settings. Requests go out one a second, as that service asks.
@MainActor
@Observable
final class Lookup {
    enum ArtistState: Equatable {
        case searching
        case found(ArtistInfo)
        case unknown
        case unreachable
    }

    private(set) var covers: [String: UIImage] = [:]
    private(set) var artists: [String: ArtistState] = [:]

    @ObservationIgnored private let directory: URL
    @ObservationIgnored private var embeddedCache: [String: UIImage?] = [:]
    @ObservationIgnored private var asked: Set<String> = []
    @ObservationIgnored private var line: Task<Void, Never>?

    init(root: URL) {
        directory = root.appendingPathComponent("Covers", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    /// The picture embedded in a file, decoded once.
    func embedded(_ id: TrackID, read: () -> EmbeddedArtwork?) -> UIImage? {
        if let cached = embeddedCache[id.rawValue] { return cached }
        let image = read().flatMap { UIImage(data: $0.bytes) }
        embeddedCache[id.rawValue] = .some(image)
        return image
    }

    /// A cover found earlier, or nil while one is looked for. With `fetch` off nothing is requested.
    func cover(artist: String, album: String, fetch: Bool) -> UIImage? {
        let key = coverCacheKey(artist: artist, album: album)
        if let image = covers[key] { return image }
        guard !album.trimmingCharacters(in: .whitespaces).isEmpty, asked.insert(key).inserted else { return nil }
        let file = directory.appendingPathComponent(key + ".jpg")
        enqueue { [weak self] in
            if let image = UIImage(contentsOfFile: file.path) {
                self?.covers[key] = image
                return false
            }
            guard fetch, let search = coverLookupURL(artist: artist, album: album) else {
                // Not allowed to ask yet. Forget the attempt so switching lookup on tries again.
                self?.asked.remove(key)
                return false
            }
            guard let found = try? await URLSession.shared.data(for: Self.request(search)).0,
                  let id = parseReleaseGroupID(found),
                  let address = coverImageURL(releaseGroup: id),
                  let (bytes, response) = try? await URLSession.shared.data(for: Self.request(address)),
                  (response as? HTTPURLResponse)?.statusCode == 200,
                  let image = UIImage(data: bytes)
            else { return true }
            try? bytes.write(to: file, options: .atomic)
            self?.covers[key] = image
            return true
        }
        return nil
    }

    func findArtist(_ name: String, again: Bool = false) {
        if let state = artists[name], !again || state == .searching { return }
        if case .found = artists[name] { return }
        guard let url = artistLookupURL(name: name) else {
            artists[name] = .unknown
            return
        }
        artists[name] = .searching
        enqueue { [weak self] in
            guard let data = try? await URLSession.shared.data(for: Self.request(url)).0 else {
                self?.artists[name] = .unreachable
                return true
            }
            self?.artists[name] = parseArtistInfo(data).map { .found($0) } ?? .unknown
            return true
        }
    }

    /// Jobs run one after another. A job returns true when it used the network, and the next one then waits its turn.
    private func enqueue(_ job: @escaping @MainActor () async -> Bool) {
        let previous = line
        line = Task {
            await previous?.value
            if await job() { try? await Task.sleep(for: .milliseconds(1100)) }
        }
    }

    private static func request(_ url: URL) -> URLRequest {
        var request = URLRequest(url: url, cachePolicy: .returnCacheDataElseLoad, timeoutInterval: 20)
        request.setValue("1Pod/0.1 ( https://1pod.app )", forHTTPHeaderField: "User-Agent")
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
            .buttonStyle(.plain)
            .accessibilityLabel(placeholder)
            .accessibilityValue(query)

            ForEach(Array(results.enumerated()).dropFirst(top).prefix(visible), id: \.offset) { slot, row in
                Button {
                    onPick(slot)
                } label: {
                    LCDRowView(row: row, selected: index == slot + 1, accent: accent, metrics: m)
                }
                .buttonStyle(.plain)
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
            note("Artist details come from an online music database. Turn on Online lookup in Settings to fetch them.", m)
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
            line("Podcasts, Online lookup and Nextcloud reach the iTunes podcast directory, podcast hosts, MusicBrainz, the Cover Art Archive and your own server, and only when you use them.", m)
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
