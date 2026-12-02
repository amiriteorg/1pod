import AVFoundation
import OnePodCore

/// Hears the song titles a radio station sends along with its sound.
private final class TitleListener: NSObject, AVPlayerItemMetadataOutputPushDelegate {
    let heard: (String) -> Void

    init(_ heard: @escaping (String) -> Void) { self.heard = heard }

    func metadataOutput(_ output: AVPlayerItemMetadataOutput, didOutputTimedMetadataGroups groups: [AVTimedMetadataGroup], from track: AVPlayerItemTrack?) {
        for item in groups.flatMap(\.items) where item.identifier == .icyMetadataStreamTitle || item.identifier == .commonIdentifierTitle {
            if let text = item.stringValue { heard(text) }
        }
    }
}

final class AVPlayerEngine: PlaybackEngine {
    private var titles: TitleListener?
    /// Called on the main queue with a title from the stream, and with nil when a new item is loaded.
    var onStreamTitle: ((String?) -> Void)?
    private let player = AVPlayer()
    private var endObserver: NSObjectProtocol?
    private var breakObserver: NSObjectProtocol?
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
        if let breakObserver { NotificationCenter.default.removeObserver(breakObserver) }
    }

    func load(_ url: URL) throws {
        let item = AVPlayerItem(url: url)
        titles = nil
        if !url.isFileURL && url.scheme?.lowercased() != "ipod-library" {
            let listener = TitleListener { [weak self, weak item] text in
                guard let self, let item, self.player.currentItem === item else { return }
                self.onStreamTitle?(text)
            }
            let output = AVPlayerItemMetadataOutput(identifiers: nil)
            output.setDelegate(listener, queue: .main)
            item.add(output)
            titles = listener
        }
        onStreamTitle?(nil)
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
        // A stream whose connection is lost part way through says so here, and not by its status.
        if let breakObserver { NotificationCenter.default.removeObserver(breakObserver) }
        breakObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            guard let self, self.loadedURL == url else { return }
            self.failed = true
            self.onChange?()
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

    /// Unloads the current item cleanly, e.g. after disconnecting its source with nothing left to play.
    func unload() {
        player.pause()
        player.replaceCurrentItem(with: nil)
        loadedURL = nil
        failed = false
        pinnedPosition = nil
        pinnedByLoad = false
        titles = nil
        itemObservation = nil
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
        if let breakObserver {
            NotificationCenter.default.removeObserver(breakObserver)
            self.breakObserver = nil
        }
        onStreamTitle?(nil)
    }

    /// True only while sound is moving: not while it loads.
    var isAdvancing: Bool { player.timeControlStatus == .playing }

    /// True from the moment play is asked for, so the display does not show Paused while audio buffers.
    var isPlaying: Bool {
        switch player.timeControlStatus {
        case .playing: return true
        case .waitingToPlayAtSpecifiedRate: return player.currentItem != nil && player.currentItem?.status != .failed
        // A track that follows another is for a moment called paused, with its rate already set.
        default: return player.rate != 0 && player.currentItem != nil && player.currentItem?.status != .failed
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
