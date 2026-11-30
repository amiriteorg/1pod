import AVFoundation
import OnePodCore

final class AVPlayerEngine: PlaybackEngine {
    private let player = AVPlayer()
    private var endObserver: NSObjectProtocol?
    private var timeObserver: Any?
    private var rateObservation: NSKeyValueObservation?
    private var itemObservation: NSKeyValueObservation?
    private var pinnedPosition: TimeInterval?
    private var pinnedByLoad = false
    var onEnded: (() -> Void)?
    /// Called on the main queue when the position, the duration, or the playing state moves.
    var onChange: (() -> Void)?
    private(set) var loadedURL: URL?

    init() {
        timeObserver = player.addPeriodicTimeObserver(
            forInterval: CMTime(value: 1, timescale: 5),
            queue: .main
        ) { [weak self] _ in
            guard let self else { return }
            // A load pins the position at zero until the new item reports its own time.
            if self.pinnedByLoad {
                self.pinnedByLoad = false
                self.pinnedPosition = nil
            }
            self.onChange?()
        }
        rateObservation = player.observe(\.timeControlStatus) { [weak self] _, _ in
            DispatchQueue.main.async { self?.onChange?() }
        }
    }

    deinit {
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
    }

    func load(_ url: URL) throws {
        let item = AVPlayerItem(url: url)
        player.replaceCurrentItem(with: item)
        loadedURL = url
        failed = false
        pinnedPosition = 0
        pinnedByLoad = true
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            self?.onEnded?()
        }
        itemObservation = item.observe(\.status) { [weak self] observed, _ in
            let broke = observed.status == .failed
            DispatchQueue.main.async {
                guard let self else { return }
                if broke, self.loadedURL == url { self.failed = true }
                self.onChange?()
            }
        }
    }

    func play() {
        SystemAudio.activatePlayback()
        player.play()
    }

    func pause() { player.pause() }

    /// True from the moment play is asked for, so the display does not show Paused while audio buffers.
    var isPlaying: Bool {
        switch player.timeControlStatus {
        case .playing: return true
        case .waitingToPlayAtSpecifiedRate: return player.currentItem != nil && player.currentItem?.status != .failed
        default: return false
        }
    }

    var position: TimeInterval {
        if let pinnedPosition { return pinnedPosition }
        let seconds = player.currentTime().seconds
        return seconds.isFinite ? seconds : 0
    }

    func seek(to time: TimeInterval) {
        pinnedPosition = time
        pinnedByLoad = false
        player.seek(to: CMTime(seconds: max(0, time), preferredTimescale: 600)) { [weak self] finished in
            guard finished else { return }
            DispatchQueue.main.async {
                self?.pinnedPosition = nil
                self?.onChange?()
            }
        }
    }

    /// True when the loaded item could not be opened: a stream the server refused or could not
    /// be reached for, or a file AVPlayer cannot read. AVPlayer drops a failed item, so this is
    /// remembered when the item reports it rather than read back from the player.
    private(set) var failed = false

    var duration: TimeInterval {
        let seconds = player.currentItem?.duration.seconds ?? 0
        return seconds.isFinite ? seconds : 0
    }
}
