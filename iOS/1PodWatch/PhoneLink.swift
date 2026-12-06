import Foundation
import OnePodCore
import os
import WatchConnectivity

/// What went wrong with the phone, for Console. No titles or names, only error codes.
private let log = Logger(subsystem: "app.1pod.player.watchkitapp", category: "phone")

/// The watch's side of the link with the iPhone. The phone names the songs the watch should hold
/// and sends each as a file. With no songs of its own, the pad's presses go to the phone. Both go
/// through WatchConnectivity, straight between the two, and nowhere else.
final class PhoneLink: NSObject, @unchecked Sendable {
    /// The phone named the files to hold, the lists they make up, and the player's color.
    var onWanted: (@MainActor ([String], [ShufflePlayer.Named], ShellFinish?) -> Void)?
    /// A song arrived and is in its place in the songs folder.
    var onSong: (@MainActor (Track, URL) -> Void)?

    private let session: WCSession? = WCSession.isSupported() ? WCSession.default : nil
    let folder: URL

    init(folder: URL) {
        self.folder = folder
        super.init()
    }

    func start() {
        guard let session, session.delegate == nil else { return }
        session.delegate = self
        session.activate()
    }

    /// Whether the phone can be asked something now.
    var phoneReachable: Bool { session?.isReachable ?? false }

    /// Tells the phone which songs the watch holds, so it sends only what is missing.
    func report(holding ids: [String]) {
        guard let session, session.activationState == .activated else { return }
        try? session.updateApplicationContext([WatchProtocol.holding: ids])
    }

    /// Hands a press to the phone's player and gives back what the phone is playing, or nil when
    /// the phone could not be reached.
    func send(_ command: WatchProtocol.Command, answer: @escaping @MainActor ((title: String, artist: String, playing: Bool)?) -> Void) {
        guard let session, session.activationState == .activated, session.isReachable else {
            Task { @MainActor in answer(nil) }
            return
        }
        session.sendMessage([WatchProtocol.command: command.rawValue], replyHandler: { reply in
            let title = reply[WatchProtocol.title] as? String ?? ""
            let artist = reply[WatchProtocol.artist] as? String ?? ""
            let playing = reply[WatchProtocol.playing] as? Bool ?? false
            Task { @MainActor in answer((title, artist, playing)) }
        }, errorHandler: { _ in
            Task { @MainActor in answer(nil) }
        })
    }

    /// Where a song is kept on the watch: its id, with the extension of the file it came as.
    func place(for id: String, extension ext: String) -> URL {
        folder.appendingPathComponent(id).appendingPathExtension(ext.isEmpty ? "mp3" : ext.lowercased())
    }

    private func wanted(from context: [String: Any]) {
        guard let ids = context[WatchProtocol.wanted] as? [String] else { return }
        let finish = (context[WatchProtocol.finish] as? String).flatMap(ShellFinish.init(rawValue:))
        let lists = (context[WatchProtocol.lists] as? [[String: Any]] ?? []).compactMap { list -> ShufflePlayer.Named? in
            guard let title = list[WatchProtocol.title] as? String, let ids = list[WatchProtocol.ids] as? [String] else { return nil }
            return ShufflePlayer.Named(title: title, ids: ids)
        }
        Task { @MainActor in self.onWanted?(ids, lists, finish) }
    }
}

extension PhoneLink: WCSessionDelegate {
    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        wanted(from: session.receivedApplicationContext)
    }

    func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        wanted(from: applicationContext)
    }

    func session(_ session: WCSession, didReceive file: WCSessionFile) {
        // The system deletes the file when this returns, so it is moved into place here.
        guard let id = file.metadata?[WatchProtocol.id] as? String,
              let data = file.metadata?[WatchProtocol.track] as? Data,
              let track = try? JSONDecoder().decode(Track.self, from: data),
              track.id.rawValue == id else {
            log.error("a song arrived without its track")
            return
        }
        let ext = file.fileURL.pathExtension.isEmpty ? track.format.rawValue : file.fileURL.pathExtension
        let target = place(for: id, extension: ext)
        let manager = FileManager.default
        do {
            try manager.createDirectory(at: folder, withIntermediateDirectories: true)
            if manager.fileExists(atPath: target.path) { try manager.removeItem(at: target) }
            try manager.moveItem(at: file.fileURL, to: target)
        } catch {
            log.error("a song could not be kept: \((error as NSError).code)")
            return
        }
        Task { @MainActor in self.onSong?(track, target) }
    }
}
