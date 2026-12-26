import Foundation
import OnePodCore
import os
import WatchConnectivity

/// What went wrong with the watch, for Console. No titles or names, only counts and error codes.
private let log = Logger(subsystem: "app.1pod.player", category: "watch")

/// The iPhone's side of the Apple Watch player, Settings › Labs › Apple Watch. It copies the
/// chosen songs to the watch with WatchConnectivity, which goes straight from phone to watch
/// over Bluetooth or Wi-Fi, and takes the presses of a watch that has no songs of its own.
/// Nothing goes anywhere else.
@MainActor
final class WatchLink: NSObject {
    /// A press on the watch's pad, for the phone's player.
    var onCommand: ((WatchProtocol.Command) -> Void)?
    /// What the phone is playing, for the watch's button that says it.
    var nowPlaying: () -> (title: String, artist: String, playing: Bool)? = { nil }
    /// The watch said which songs it holds, or the link came up: time to send what is missing.
    var onReady: (() -> Void)?

    private let session: WCSession? = WCSession.isSupported() ? WCSession.default : nil
    private var holding: Set<String> = []
    private var lastLists: [[String: Any]]?
    private var lastFinish: String?

    func start() {
        guard let session, session.delegate == nil else { return }
        session.delegate = self
        session.activate()
    }

    /// Whether a watch is paired with this iPhone, so choosing songs for it means something.
    var hasWatch: Bool {
        guard let session, session.activationState == .activated else { return false }
        return session.isPaired
    }

    /// Whether that watch has 1Pod on it. Without it, nothing can be sent.
    var hasWatchApp: Bool { hasWatch && session?.isWatchAppInstalled == true }

    /// Brings the watch to these lists, each its name and its files in order, and this color.
    /// Files it has and no longer wants are dropped by the watch when it reads the lists.
    func offer(_ lists: [(title: String, songs: [(track: Track, file: URL)])], finish: ShellFinish) {
        guard let session, session.activationState == .activated, session.isPaired, session.isWatchAppInstalled else { return }
        var songs: [(track: Track, file: URL)] = []
        var seen: Set<String> = []
        for list in lists {
            for song in list.songs where seen.insert(song.track.id.rawValue).inserted { songs.append(song) }
        }
        let ids = songs.map(\.track.id.rawValue)
        let named: [[String: Any]] = lists.map { [WatchProtocol.title: $0.title, WatchProtocol.ids: $0.songs.map(\.track.id.rawValue)] }
        if !sameLists(named, lastLists) || finish.rawValue != lastFinish {
            do {
                try session.updateApplicationContext([WatchProtocol.wanted: ids, WatchProtocol.lists: named, WatchProtocol.finish: finish.rawValue])
                lastLists = named
                lastFinish = finish.rawValue
            } catch {
                lastLists = nil
            }
        }
        let wanted = Set(ids)
        var sending: Set<String> = []
        for transfer in session.outstandingFileTransfers {
            guard let id = transfer.file.metadata?[WatchProtocol.id] as? String else { continue }
            // A song taken off the list stops on its way.
            if wanted.contains(id) { sending.insert(id) } else { transfer.cancel() }
        }
        let plan = watchSyncPlan(wanted: ids, onWatch: holding, sending: sending)
        let byID = Dictionary(songs.map { ($0.track.id.rawValue, $0) }, uniquingKeysWith: { first, _ in first })
        let encoder = JSONEncoder()
        for id in plan.send {
            guard let song = byID[id], let track = try? encoder.encode(song.track) else { continue }
            session.transferFile(song.file, metadata: [WatchProtocol.id: id, WatchProtocol.track: track])
        }
        log.info("offered \(ids.count) songs, sending \(plan.send.count), watch holds \(self.holding.count)")
    }

    private func sameLists(_ a: [[String: Any]], _ b: [[String: Any]]?) -> Bool {
        guard let b, a.count == b.count else { return false }
        return zip(a, b).allSatisfy { ($0[WatchProtocol.title] as? String) == ($1[WatchProtocol.title] as? String) && ($0[WatchProtocol.ids] as? [String]) == ($1[WatchProtocol.ids] as? [String]) }
    }

    private func heard(_ context: [String: Any]) {
        guard let ids = context[WatchProtocol.holding] as? [String] else { return }
        holding = Set(ids)
        onReady?()
    }

    private func reply(to message: [String: Any]) -> [String: Any] {
        if let raw = message[WatchProtocol.command] as? String, let command = WatchProtocol.Command(rawValue: raw), command != .ask {
            onCommand?(command)
        }
        guard let playing = nowPlaying() else { return [WatchProtocol.playing: false] }
        return [WatchProtocol.title: playing.title, WatchProtocol.artist: playing.artist, WatchProtocol.playing: playing.playing]
    }
}

extension WatchLink: WCSessionDelegate {
    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        let context = session.receivedApplicationContext
        Task { @MainActor in
            self.heard(context)
            self.onReady?()
        }
    }

    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}

    nonisolated func sessionDidDeactivate(_ session: WCSession) {
        // Another watch was chosen in the Watch app. Talk to that one, from the start.
        Task { @MainActor in
            self.holding = []
            self.lastLists = nil
            self.lastFinish = nil
            session.activate()
        }
    }

    nonisolated func sessionWatchStateDidChange(_ session: WCSession) {
        Task { @MainActor in
            self.lastLists = nil
            self.onReady?()
        }
    }

    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        Task { @MainActor in self.heard(applicationContext) }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any], replyHandler: @escaping ([String: Any]) -> Void) {
        let answer = UncheckedReply(replyHandler)
        Task { @MainActor in answer.send(self.reply(to: message)) }
    }

    nonisolated func session(_ session: WCSession, didFinish fileTransfer: WCSessionFileTransfer, error: Error?) {
        // A transfer that failed is sent again the next time the list is offered.
        if let error = error as NSError? { log.error("a song did not reach the watch: \(error.domain, privacy: .public) \(error.code)") }
    }
}

/// WatchConnectivity's reply handler, carried to the main actor where the answer is made.
private struct UncheckedReply: @unchecked Sendable {
    let send: ([String: Any]) -> Void
    init(_ send: @escaping ([String: Any]) -> Void) { self.send = send }
}
