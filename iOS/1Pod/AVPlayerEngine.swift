import AVFoundation
import OnePodCore

final class AVPlayerEngine: PlaybackEngine {
    private let player = AVPlayer()
    private var endObserver: NSObjectProtocol?
    private var pinnedPosition: TimeInterval?
    var onEnded: (() -> Void)?
    private(set) var loadedURL: URL?

    func load(_ url: URL) throws {
        let item = AVPlayerItem(url: url)
        player.replaceCurrentItem(with: item)
        loadedURL = url
        pinnedPosition = 0
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            self?.onEnded?()
        }
    }

    func play() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)
        player.play()
    }

    func pause() { player.pause() }

    var isPlaying: Bool { player.timeControlStatus == .playing }

    var position: TimeInterval {
        if let pinnedPosition { return pinnedPosition }
        let seconds = player.currentTime().seconds
        return seconds.isFinite ? seconds : 0
    }

    func seek(to time: TimeInterval) {
        pinnedPosition = time
        player.seek(to: CMTime(seconds: max(0, time), preferredTimescale: 600)) { [weak self] finished in
            guard finished else { return }
            DispatchQueue.main.async { self?.pinnedPosition = nil }
        }
    }

    var duration: TimeInterval {
        let seconds = player.currentItem?.duration.seconds ?? 0
        return seconds.isFinite ? seconds : 0
    }
}
