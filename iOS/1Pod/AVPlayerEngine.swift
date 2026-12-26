import AVFoundation
import MediaPlayer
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

/// Plays local files, `ipod-library://` owned iTunes tracks, and HTTPS server/radio streams via
/// `AVPlayer`, and seamlessly hands off opted-in `apple-music://` cloud/DRM library tracks to
/// `MPMusicPlayerController.applicationMusicPlayer` without ever playing both at once.
final class AVPlayerEngine: PlaybackEngine {
    private enum Backend {
        case av
        case appleMusic
    }

    private var backend: Backend = .av
    private var titles: TitleListener?
    /// Called on the main queue with a title from the stream, and with nil when a new item is loaded.
    var onStreamTitle: ((String?) -> Void)?
    /// Resolves `apple-music://item/<hex>` to the target `MPMediaItem` (plus any consecutive cloud queue items).
    var resolveMediaItems: ((UInt64) -> [MPMediaItem])?
    /// Called on the main queue when `MPMusicPlayerController` advances to a later item in its queue on its own.
    var onExternalItemChange: ((UInt64) -> Void)?

    private let player = AVQueuePlayer()
    /// The item of the loaded song. The player is past it once a song made ready has begun.
    private var item: AVPlayerItem?
    /// The file that follows the song playing, or nil when the player is to stop at its end.
    var following: (() -> URL?)?
    /// The next song, open and in line behind the one playing, so it starts without a gap.
    private var ready: (url: URL, item: AVPlayerItem)?
    /// A file that could not be made ready. It is not tried again and again while the song ends.
    private var refused: URL?
    /// The song has played to its end, and what follows is being chosen.
    private var ending = false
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

    /// How loud, under the phone's own volume: 1 is as recorded. The system's player, which plays
    /// Apple Music, has no such level.
    var level: Float = 1 {
        didSet { if level != oldValue { player.volume = level * gain } }
    }

    /// How far the loaded song is turned down, for Sound Check.
    private(set) var gain: Float = 1
    /// What a song about to be loaded is turned down by.
    var gainFor: ((URL) -> Float)?
    private var gainRamp: Timer?

    /// Changes how far the song is turned down while it plays: over half a second, not at a stroke.
    func setGain(_ new: Float) {
        gainRamp?.invalidate()
        let from = gain
        guard isPlaying, new != from else {
            gain = new
            player.volume = level * gain
            return
        }
        var step: Float = 0
        gainRamp = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] timer in
            guard let self else { return timer.invalidate() }
            step += 0.1
            self.gain = step >= 1 ? new : from + (new - from) * step
            self.player.volume = self.level * self.gain
            if step >= 1 { timer.invalidate() }
        }
    }

    /// The equalizer. An item is given one when it is loaded or when one is first chosen, so with it
    /// off the sound is not touched.
    var equalizer: EqualizerPreset = .off {
        didSet {
            guard equalizer != oldValue else { return }
            if let tap { tap.set(equalizer) } else if let item { shape(item) }
            forgetReady()
        }
    }
    private var tap: EqualizerTap?

    private func shape(_ item: AVPlayerItem) {
        tap = nil
        guard equalizer != .off else { return }
        let tap = EqualizerTap(equalizer)
        self.tap = tap
        Task { @MainActor in await tap.attach(to: item) }
    }

    /// Puts the next song in line while the last seconds of this one play. Looked at again at every
    /// step of the clock, so a song put next, a new shuffle or the sleep timer still counts. Not
    /// with the equalizer on: the player starts afresh for it at every song, in line or not.
    private func makeReady() {
        let left = duration - position
        let wanted = equalizer == .off && duration > 0 && left < 8 && pinnedPosition == nil ? following?() : nil
        if let ready, ready.url != wanted || ready.item.status == .failed {
            if ready.item.status == .failed { refused = ready.url }
            forgetReady()
        }
        guard ready == nil, let item, let wanted, wanted != refused else { return }
        guard wanted.isFileURL || wanted.scheme?.lowercased() == "ipod-library" else { return }
        let next = AVPlayerItem(url: wanted)
        guard player.canInsert(next, after: item) else { return }
        ready = (wanted, next)
        player.insert(next, after: item)
        player.actionAtItemEnd = .advance
    }

    /// A song has played to its end. With another in line, the player says so before it moves on to
    /// that one, and it would move past anything put in until then: so that is waited for.
    private func ended(_ ended: AVPlayerItem, waits: Int = 0) {
        guard backend == .av, item === ended else { return }
        if ready != nil, player.currentItem === ended, waits < 20 {
            DispatchQueue.main.asyncAfter(deadline: .now() + (waits == 0 ? 0 : 0.01)) { [weak self] in
                self?.ended(ended, waits: waits + 1)
            }
            return
        }
        ending = true
        onEnded?()
        ending = false
        // Something else was chosen in the last moment, and the player is on the song that was in
        // line. It goes back to the one it was on.
        if ready != nil, item === ended, let url = loadedURL {
            let goesOn = player.rate != 0
            try? load(url)
            if goesOn { play() }
        }
    }

    private func forgetReady() {
        player.actionAtItemEnd = .pause
        guard let ready else { return }
        self.ready = nil
        player.remove(ready.item)
    }

    /// Desired playback rate (1.0 for music, 1.0–2.0 for audiobooks).
    private(set) var playbackRate: Float = 1.0

    // MARK: Apple Music backend state
    private var appleObserving = false
    private var appleStateObserver: NSObjectProtocol?
    private var appleItemObserver: NSObjectProtocol?
    private var appleTimer: Timer?
    private var applePrepared = false
    private var appleWantsPlay = false
    private var appleHadPlayed = false
    private var appleCurrentPID: UInt64 = 0
    private var appleDuration: TimeInterval = 0
    private var appleGeneration = 0

    init() {
        timeObserver = player.addPeriodicTimeObserver(
            forInterval: CMTime(value: 1, timescale: 5),
            queue: .main
        ) { [weak self] _ in
            guard let self, self.backend == .av, self.player.currentItem === self.item else { return }
            // A load pins the position at zero until the new item reports its own time.
            if self.pinnedByLoad {
                self.pinnedByLoad = false
                self.pinnedPosition = nil
            }
            if self.player.rate != 0 { self.makeReady() }
            self.onChange?()
        }
        // Like AVPlayer, it stays on a song that has ended, unless the next is in line.
        player.actionAtItemEnd = .pause
        rateObservation = player.observe(\.timeControlStatus) { [weak self] _, _ in
            DispatchQueue.main.async {
                guard let self, self.backend == .av else { return }
                self.onChange?()
            }
        }
    }

    deinit {
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        if let breakObserver { NotificationCenter.default.removeObserver(breakObserver) }
        stopAppleObservers()
    }

    /// True while playback is driven by `MPMusicPlayerController` (which manages its own lock screen info).
    var usesSystemMusicPlayer: Bool { backend == .appleMusic }

    func setRate(_ rate: Float) {
        let clamped = max(0.5, min(2.5, rate))
        playbackRate = clamped
        switch backend {
        case .av:
            if player.rate != 0 { player.rate = clamped }
        case .appleMusic:
            let mp = MPMusicPlayerController.applicationMusicPlayer
            if mp.playbackState == .playing { mp.currentPlaybackRate = clamped }
        }
    }

    func load(_ url: URL) throws {
        if url.scheme?.lowercased() == "apple-music" {
            loadAppleMusic(url)
            return
        }
        if backend == .appleMusic {
            stopAppleMusic()
            backend = .av
        }
        // The song before has just ended, and this one was in line: it is playing already.
        let begun = ending && ready?.url == url && ready?.item.status != .failed ? ready : nil
        if begun != nil { ready = nil }
        forgetReady()
        refused = nil
        let item = begun?.item ?? AVPlayerItem(url: url)
        self.item = item
        titles = nil
        if !url.isFileURL && url.scheme?.lowercased() != "ipod-library" {
            let listener = TitleListener { [weak self, weak item] text in
                guard let self, let item, self.item === item else { return }
                self.onStreamTitle?(text)
            }
            let output = AVPlayerItemMetadataOutput(identifiers: nil)
            output.setDelegate(listener, queue: .main)
            item.add(output)
            titles = listener
        }
        onStreamTitle?(nil)
        gainRamp?.invalidate()
        gain = gainFor?(url) ?? 1
        player.volume = level * gain
        shape(item)
        if begun == nil {
            // Not `replaceCurrentItem`: with a song in line that is just ending, it can leave the
            // player with nothing.
            player.removeAllItems()
            player.insert(item, after: nil)
        }
        loadedURL = url
        failed = false
        pinnedPosition = begun == nil ? 0 : nil
        pinnedByLoad = begun == nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            self?.ended(item)
        }
        // A stream whose connection is lost part way through says so here, and not by its status.
        if let breakObserver { NotificationCenter.default.removeObserver(breakObserver) }
        breakObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            guard let self, self.backend == .av, self.loadedURL == url else { return }
            self.failed = true
            self.onChange?()
        }
        itemObservation = item.observe(\.status) { [weak self] observed, _ in
            let broke = observed.status == .failed
            DispatchQueue.main.async {
                guard let self, self.backend == .av else { return }
                if broke, self.loadedURL == url { self.failed = true }
                self.onChange?()
            }
        }
    }

    func play() {
        switch backend {
        case .av:
            SystemAudio.activatePlayback()
            player.play()
            if playbackRate != 1.0 { player.rate = playbackRate }
        case .appleMusic:
            appleWantsPlay = true
            startAppleTimer()
            if applePrepared {
                let mp = MPMusicPlayerController.applicationMusicPlayer
                mp.play()
                if playbackRate != 1.0 { mp.currentPlaybackRate = playbackRate }
            }
            onChange?()
        }
    }

    func pause() {
        switch backend {
        case .av:
            player.pause()
        case .appleMusic:
            appleWantsPlay = false
            appleTimer?.invalidate()
            appleTimer = nil
            MPMusicPlayerController.applicationMusicPlayer.pause()
            onChange?()
        }
    }

    /// Unloads the current item cleanly, e.g. after disconnecting its source with nothing left to play.
    func unload() {
        if backend == .appleMusic {
            stopAppleMusic()
            backend = .av
        }
        player.pause()
        forgetReady()
        player.replaceCurrentItem(with: nil)
        item = nil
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
    var isAdvancing: Bool {
        switch backend {
        case .av:
            return player.timeControlStatus == .playing
        case .appleMusic:
            return MPMusicPlayerController.applicationMusicPlayer.playbackState == .playing
        }
    }

    /// True from the moment play is asked for, so the display does not show Paused while audio buffers.
    var isPlaying: Bool {
        switch backend {
        case .av:
            switch player.timeControlStatus {
            case .playing: return true
            case .waitingToPlayAtSpecifiedRate: return player.currentItem != nil && player.currentItem?.status != .failed
            // A track that follows another is for a moment called paused, with its rate already set.
            default: return player.rate != 0 && player.currentItem != nil && player.currentItem?.status != .failed
            }
        case .appleMusic:
            let state = MPMusicPlayerController.applicationMusicPlayer.playbackState
            if state == .playing { return true }
            return appleWantsPlay && !failed
        }
    }

    var position: TimeInterval {
        if let pinnedPosition { return pinnedPosition }
        switch backend {
        case .av:
            let seconds = player.currentTime().seconds
            return seconds.isFinite ? seconds : 0
        case .appleMusic:
            let seconds = MPMusicPlayerController.applicationMusicPlayer.currentPlaybackTime
            return seconds.isFinite && seconds >= 0 ? seconds : 0
        }
    }

    func seek(to time: TimeInterval) {
        let clamped = max(0, time)
        switch backend {
        case .av:
            pinnedPosition = clamped
            pinnedByLoad = false
            player.seek(to: CMTime(seconds: clamped, preferredTimescale: 600)) { [weak self] finished in
                guard finished else { return }
                DispatchQueue.main.async {
                    self?.pinnedPosition = nil
                    self?.onChange?()
                }
            }
        case .appleMusic:
            pinnedPosition = clamped
            pinnedByLoad = false
            if applePrepared {
                MPMusicPlayerController.applicationMusicPlayer.currentPlaybackTime = clamped
                let gen = appleGeneration
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self] in
                    guard let self, self.backend == .appleMusic, self.appleGeneration == gen else { return }
                    self.pinnedPosition = nil
                    self.onChange?()
                }
            }
            onChange?()
        }
    }

    /// True when the loaded item could not be opened: a stream the server refused or could not
    /// be reached for, an unavailable cloud track, or a file AVPlayer cannot read.
    private(set) var failed = false

    var duration: TimeInterval {
        switch backend {
        case .av:
            let seconds = player.currentItem?.duration.seconds ?? 0
            return seconds.isFinite ? seconds : 0
        case .appleMusic:
            if let itemDuration = MPMusicPlayerController.applicationMusicPlayer.nowPlayingItem?.playbackDuration,
               itemDuration.isFinite, itemDuration > 0 {
                return itemDuration
            }
            return appleDuration
        }
    }

    // MARK: Apple Music playback helpers

    private func loadAppleMusic(_ url: URL) {
        player.pause()
        forgetReady()
        player.replaceCurrentItem(with: nil)
        item = nil
        titles = nil
        onStreamTitle?(nil)

        backend = .appleMusic
        appleGeneration += 1
        let gen = appleGeneration
        loadedURL = url
        failed = false
        pinnedPosition = 0
        pinnedByLoad = true
        applePrepared = false
        appleWantsPlay = false
        appleHadPlayed = false

        guard let pid = appleMusicPersistentID(from: url),
              let items = resolveMediaItems?(pid),
              let primary = items.first
        else {
            failed = true
            onChange?()
            return
        }

        appleCurrentPID = primary.persistentID
        appleDuration = primary.playbackDuration.isFinite && primary.playbackDuration > 0 ? primary.playbackDuration : 0
        ensureAppleObservers()

        let mp = MPMusicPlayerController.applicationMusicPlayer
        mp.repeatMode = .none
        mp.shuffleMode = .off

        let descriptor = MPMusicPlayerMediaItemQueueDescriptor(itemCollection: MPMediaItemCollection(items: items))
        descriptor.startItem = primary
        mp.setQueue(with: descriptor)

        let fallbackStoreID = primary.playbackStoreID
        mp.prepareToPlay { [weak self] error in
            DispatchQueue.main.async {
                guard let self, self.backend == .appleMusic, self.appleGeneration == gen else { return }
                if error != nil, !fallbackStoreID.isEmpty {
                    let storeDescriptor = MPMusicPlayerStoreQueueDescriptor(storeIDs: [fallbackStoreID])
                    mp.setQueue(with: storeDescriptor)
                    mp.prepareToPlay { [weak self] retryError in
                        DispatchQueue.main.async {
                            guard let self, self.backend == .appleMusic, self.appleGeneration == gen else { return }
                            self.finishApplePrepare(error: retryError)
                        }
                    }
                    return
                }
                self.finishApplePrepare(error: error)
            }
        }
    }

    /// The list the system player was handed has changed: a song put next, a new shuffle, Repeat
    /// One. Its queue is made again from the item playing, which goes on from where it is. The
    /// system player cannot be told about one change at a time, so there may be a short pause.
    func reloadAppleQueue() {
        guard backend == .appleMusic, applePrepared, let url = loadedURL else { return }
        let at = position
        let playing = isPlaying
        loadAppleMusic(url)
        guard !failed else { return }
        pinnedPosition = at
        appleWantsPlay = playing
        if playing { startAppleTimer() }
    }

    private func finishApplePrepare(error: Error?) {
        guard error == nil else {
            failed = true
            appleWantsPlay = false
            appleTimer?.invalidate()
            appleTimer = nil
            onChange?()
            return
        }
        applePrepared = true
        let mp = MPMusicPlayerController.applicationMusicPlayer
        if let target = pinnedPosition, target > 0 {
            mp.currentPlaybackTime = target
        }
        if appleWantsPlay {
            mp.play()
            if playbackRate != 1.0 { mp.currentPlaybackRate = playbackRate }
            startAppleTimer()
        }
        pinnedByLoad = false
        pinnedPosition = nil
        onChange?()
    }

    private func stopAppleMusic() {
        appleGeneration += 1
        applePrepared = false
        appleWantsPlay = false
        appleHadPlayed = false
        appleCurrentPID = 0
        appleDuration = 0
        appleTimer?.invalidate()
        appleTimer = nil
        MPMusicPlayerController.applicationMusicPlayer.stop()
    }

    private func ensureAppleObservers() {
        guard !appleObserving else { return }
        appleObserving = true
        let mp = MPMusicPlayerController.applicationMusicPlayer
        mp.beginGeneratingPlaybackNotifications()
        appleStateObserver = NotificationCenter.default.addObserver(
            forName: .MPMusicPlayerControllerPlaybackStateDidChange,
            object: mp,
            queue: .main
        ) { [weak self] _ in
            self?.handleAppleStateChange()
        }
        appleItemObserver = NotificationCenter.default.addObserver(
            forName: .MPMusicPlayerControllerNowPlayingItemDidChange,
            object: mp,
            queue: .main
        ) { [weak self] _ in
            self?.handleAppleItemChange()
        }
    }

    private func stopAppleObservers() {
        appleTimer?.invalidate()
        appleTimer = nil
        guard appleObserving else { return }
        appleObserving = false
        if let appleStateObserver {
            NotificationCenter.default.removeObserver(appleStateObserver)
            self.appleStateObserver = nil
        }
        if let appleItemObserver {
            NotificationCenter.default.removeObserver(appleItemObserver)
            self.appleItemObserver = nil
        }
        MPMusicPlayerController.applicationMusicPlayer.endGeneratingPlaybackNotifications()
    }

    private func startAppleTimer() {
        guard appleTimer == nil else { return }
        appleTimer = Timer.scheduledTimer(withTimeInterval: 0.2, repeats: true) { [weak self] _ in
            guard let self, self.backend == .appleMusic else { return }
            self.handleAppleStateChange()
            self.onChange?()
        }
    }

    private func handleAppleStateChange() {
        guard backend == .appleMusic, applePrepared else { return }
        let mp = MPMusicPlayerController.applicationMusicPlayer
        switch mp.playbackState {
        case .playing:
            appleHadPlayed = true
            appleWantsPlay = true
            if playbackRate != 1.0, abs(mp.currentPlaybackRate - playbackRate) > 0.05 {
                mp.currentPlaybackRate = playbackRate
            }
        case .stopped:
            if appleHadPlayed && appleWantsPlay {
                appleHadPlayed = false
                appleWantsPlay = false
                appleTimer?.invalidate()
                appleTimer = nil
                onEnded?()
                return
            }
        case .paused:
            if appleHadPlayed && appleWantsPlay && mp.nowPlayingItem == nil {
                appleHadPlayed = false
                appleWantsPlay = false
                appleTimer?.invalidate()
                appleTimer = nil
                onEnded?()
                return
            }
        default:
            break
        }
        onChange?()
    }

    private func handleAppleItemChange() {
        guard backend == .appleMusic, applePrepared else { return }
        let mp = MPMusicPlayerController.applicationMusicPlayer
        guard let item = mp.nowPlayingItem, item.persistentID != 0, item.persistentID != appleCurrentPID else {
            return
        }
        appleCurrentPID = item.persistentID
        appleDuration = item.playbackDuration.isFinite && item.playbackDuration > 0 ? item.playbackDuration : 0
        appleHadPlayed = true
        loadedURL = appleMusicURL(persistentID: item.persistentID)
        onExternalItemChange?(item.persistentID)
        onChange?()
    }
}
