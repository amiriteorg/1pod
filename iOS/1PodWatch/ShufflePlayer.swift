import AVFoundation
import MediaPlayer
import Observation
import OnePodCore
import WatchKit

/// The watch's player. It keeps the files the phone copied in Application Support as
/// `<id>.<ext>`, with their tracks in `songs.json` and the lists, the switch, the volume and
/// where each book or episode was left in `state.json`. It plays the chosen list, or all of it,
/// in the order the switch says. Held, the button on top reads out the lists to choose from, as
/// on the player it looks like. With nothing on it, the pad works the phone's player.
@MainActor
@Observable
final class ShufflePlayer {
    /// The songs on the watch, in the order the phone listed them.
    private(set) var songs: [Track] = []
    /// The order they play in: as listed, or shuffled with the playing song first.
    private(set) var order: [Track] = []
    private(set) var playing = false
    private(set) var position = ShuffleSwitch.inOrder
    private(set) var volume = 0.75
    private(set) var finish = ShellFinish.bone
    /// The lists the phone sent, each a name and its files in order.
    private(set) var lists: [Named] = []
    /// Which list plays: 0 for everything, then the lists in order.
    private(set) var choice = 0
    /// The list the menu is on while it is open, the button on top held to open it.
    private(set) var menu: Int?

    struct Named: Codable, Equatable {
        var title: String
        var ids: [String]
    }

    /// The names the menu reads out: everything first, then each list.
    var choices: [String] { ["All Songs"] + lists.map(\.title) }

    @ObservationIgnored private let engine = WatchEngine()
    @ObservationIgnored private lazy var controller = PlaybackController(engine: engine)
    @ObservationIgnored private let speech = AVSpeechSynthesizer()
    @ObservationIgnored private let voice = Voice()
    /// What a call, or headphones taken away, does to the sound: the same rules as on the phone.
    @ObservationIgnored private var session = PlaybackSession()
    @ObservationIgnored private var keeping: Task<Void, Never>?
    @ObservationIgnored private let link: PhoneLink
    @ObservationIgnored private let songsFile: URL
    @ObservationIgnored private let stateFile: URL
    @ObservationIgnored private var wanted: [String]?
    @ObservationIgnored private var sessionActive = false
    @ObservationIgnored private var volumeIdle: Task<Void, Never>?
    /// Where each book part or episode was left, by id, so it goes on from there.
    @ObservationIgnored private var places: [String: Double] = [:]
    @ObservationIgnored private var started: TrackID?
    /// The song Play starts from before anything has played: the one last heard, or the first.
    private var cued: Track?

    private struct Saved: Codable {
        var position: ShuffleSwitch
        var volume: Double
        var finish: ShellFinish
        var wanted: [String]?
        var current: String?
        var lists: [Named]?
        var choice: Int?
        var places: [String: Double]?
    }

    init() {
        let root = (try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))
            ?? FileManager.default.temporaryDirectory
        let folder = root.appendingPathComponent("Songs", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        link = PhoneLink(folder: folder)
        songsFile = root.appendingPathComponent("songs.json")
        stateFile = root.appendingPathComponent("state.json")
        var current: String?
        if let data = try? Data(contentsOf: stateFile), let saved = try? JSONDecoder().decode(Saved.self, from: data) {
            position = saved.position
            volume = saved.volume
            finish = saved.finish
            wanted = saved.wanted
            current = saved.current
            lists = saved.lists ?? []
            choice = saved.choice ?? 0
            places = saved.places ?? [:]
        }
        if let data = try? Data(contentsOf: songsFile), let kept = try? JSONDecoder().decode([Track].self, from: data) {
            // Only songs whose files are still there.
            songs = kept.filter { FileManager.default.fileExists(atPath: file(for: $0).path) }
        }
        engine.volume = Float(volume)
        speech.delegate = voice
        voice.onQuiet = { [weak self] in
            Task { @MainActor in
                guard let self, self.voice.speaking == nil else { return }
                self.engine.volume = Float(self.volume)
            }
        }
        engine.onEnd = { [weak self] in Task { @MainActor in self?.songEnded() } }
        cued = current.flatMap { id in songs.first { $0.id.rawValue == id } }
        arrange(keeping: cued)
        if cued == nil { cued = order.first }
        self.current = cued
        link.onWanted = { [weak self] ids, lists, finish in self?.phoneWants(ids, lists: lists, finish: finish) }
        link.onSong = { [weak self] track, url in self?.arrived(track, at: url) }
        link.start()
        installRemoteCommands()
        listenToSession()
    }

    /// The song playing, or the one Play starts from. Kept here, not read from the controller,
    /// so the screen and VoiceOver hear when it changes.
    private(set) var current: Track?

    // MARK: The pad, the switch and the button

    func press(_ control: ShuffleControl) {
        // Switched off, nothing answers but the press itself, as on the player it looks like.
        guard position != .off else {
            WKInterfaceDevice.current().play(.failure)
            return
        }
        WKInterfaceDevice.current().play(.click)
        switch control {
        case .volumeUp, .volumeDown:
            setVolume(shuffleVolume(volume, steps: control == .volumeUp ? 1 : -1))
            return
        default:
            break
        }
        // With the list menu open, back and next step through the lists and the center chooses.
        if let open = menu {
            switch control {
            case .next, .previous:
                let count = choices.count
                let at = ((open + (control == .next ? 1 : -1)) % count + count) % count
                menu = at
                say(choices[at])
            case .playPause:
                choose(open)
            case .volumeUp, .volumeDown:
                break
            }
            return
        }
        if songs.isEmpty {
            pressPhone(control)
            return
        }
        switch control {
        case .playPause:
            playing ? pause() : play()
        case .next, .previous:
            skip(control == .next ? 1 : -1)
        case .volumeUp, .volumeDown:
            break
        }
    }

    /// The crown and the pad both set the volume, in sixteenths.
    func setVolume(_ value: Double) {
        let stepped = shuffleVolume(value, steps: 0)
        guard stepped != volume else { return }
        volume = stepped
        engine.volume = Float(stepped)
        // The volume is heard, not shown, and kept once it stops changing.
        volumeIdle?.cancel()
        volumeIdle = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1.2))
            guard !Task.isCancelled else { return }
            self?.save()
        }
    }

    func flipSwitch() {
        position = position.next
        WKInterfaceDevice.current().play(.click)
        menu = nil
        if position == .off {
            pause()
        } else {
            arrange(keeping: current)
        }
        say(position.title)
        save()
    }

    /// The button on the top edge says what is playing, or what the phone is playing when the
    /// watch has no songs of its own.
    func sayWhatIsPlaying() {
        WKInterfaceDevice.current().play(.click)
        // A press with the list menu open closes it, and the list playing stays.
        if menu != nil {
            menu = nil
            say(choices[min(choice, choices.count - 1)])
            return
        }
        guard songs.isEmpty else {
            say(spokenTitle(of: current ?? order.first))
            return
        }
        link.send(.ask) { [weak self] answer in
            guard let self else { return }
            guard let answer, !answer.title.isEmpty else {
                self.say(spokenTitle(of: nil))
                return
            }
            self.say(answer.artist.isEmpty ? answer.title : "\(answer.title), by \(answer.artist)")
        }
    }

    /// The button on top held: the list menu opens on the list playing and says it.
    func openListMenu() {
        guard !songs.isEmpty, position != .off else {
            WKInterfaceDevice.current().play(.failure)
            say(spokenTitle(of: nil))
            return
        }
        WKInterfaceDevice.current().play(.start)
        let at = min(choice, choices.count - 1)
        menu = at
        say("Playlists. \(choices[at])")
    }

    /// A list chosen in the menu plays from its start.
    private func choose(_ index: Int) {
        keepPlace()
        menu = nil
        choice = index
        let first = base.first
        arrange(keeping: first)
        cued = order.first
        if controller.track != nil, let start = order.first {
            withSession { [weak self] in
                guard let self else { return }
                try? self.controller.play(start, url: self.file(for: start), collection: .owned, at: 0)
                self.changed()
            }
        } else {
            changed()
        }
        say(choices[index])
    }

    /// What the chosen list holds that is on the watch, in its order; everything for 0.
    private var base: [Track] {
        guard choice > 0, lists.indices.contains(choice - 1) else { return songs }
        let byID = Dictionary(songs.map { ($0.id.rawValue, $0) }, uniquingKeysWith: { first, _ in first })
        let held = lists[choice - 1].ids.compactMap { byID[$0] }
        return held.isEmpty ? songs : held
    }

    // MARK: Playing

    private func play() {
        guard let track = current ?? order.first else { return }
        withSession { [weak self] in
            guard let self else { return }
            let index = self.controller.track == nil ? self.place(of: track) : (self.controller.place(in: self.order) ?? self.place(of: track))
            try? self.controller.play(track, url: self.file(for: track), collection: .owned, at: index)
            self.changed()
        }
    }

    private func skip(_ delta: Int) {
        guard !order.isEmpty else { return }
        keepPlace()
        // Before anything has played, a skip only moves which song Play starts from.
        if controller.track == nil {
            let index = cued.flatMap(place(of:)) ?? 0
            cued = order[((index + delta) % order.count + order.count) % order.count]
            changed()
            return
        }
        withSession { [weak self] in
            guard let self else { return }
            try? self.controller.skip(delta: delta, tracks: self.order, url: self.file(for:))
            self.changed()
        }
    }

    private func place(of track: Track) -> Int? {
        order.firstIndex { $0.id == track.id }
    }

    private func pause() {
        keepPlace()
        controller.pause()
        changed()
    }

    /// A book part or an episode left part way is remembered; one heard to its end is not.
    private func keepPlace() {
        guard let track = controller.track else { return }
        let duration = engine.duration
        guard duration >= 600 else { return }
        let at = engine.position
        places[track.id.rawValue] = at >= duration - 30 ? nil : at
    }

    private func songEnded() {
        if let track = controller.track { places[track.id.rawValue] = nil }
        // The list plays round, as the player it looks like did, until it is paused or switched off.
        try? controller.advanceAfterEnd(tracks: order, url: file(for:), repeatMode: .all)
        changed()
    }

    private func pressPhone(_ control: ShuffleControl) {
        let command: WatchProtocol.Command
        switch control {
        case .playPause: command = .toggle
        case .next: command = .next
        case .previous: command = .previous
        case .volumeUp, .volumeDown: return
        }
        link.send(command) { answer in
            if answer == nil { WKInterfaceDevice.current().play(.failure) }
        }
    }

    /// The long-form audio session is opened before the first sound. Without headphones
    /// connected, watchOS offers to connect some.
    private func withSession(_ then: @escaping @MainActor () -> Void) {
        if sessionActive {
            then()
            return
        }
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default, policy: .longFormAudio)
        session.activate(options: []) { [weak self] active, _ in
            Task { @MainActor in
                guard let self else { return }
                self.sessionActive = active
                if active { then() } else { WKInterfaceDevice.current().play(.failure) }
            }
        }
    }

    /// A call or Siri takes the sound, and headphones may go: the system pauses the song without
    /// telling the player, which has to show it, keep its place, and open the session again.
    private func listenToSession() {
        let center = NotificationCenter.default
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let began = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt == AVAudioSession.InterruptionType.began.rawValue
            let options = AVAudioSession.InterruptionOptions(rawValue: note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            MainActor.assumeIsolated { self?.heard(began ? .interruptionBegan : .interruptionEnded(shouldResume: options.contains(.shouldResume))) }
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] note in
            let gone = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue
            let before = (note.userInfo?[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription)?.outputs.first?.portType.rawValue
            MainActor.assumeIsolated { if gone { self?.heard(routeCommand(reason: .oldDeviceUnavailable, previousPort: before, currentPort: nil)) } }
        }
    }

    private func heard(_ command: SessionCommand) {
        session.notePlayback(isPlaying: playing)
        let action = session.handle(command)
        if action == .pause, playing {
            sessionActive = false
            pause()
        } else if action == .play, position != .off {
            play()
        }
    }

    private func say(_ text: String) {
        speech.stopSpeaking(at: .immediate)
        let utterance = AVSpeechUtterance(string: text)
        utterance.rate = AVSpeechUtteranceDefaultSpeechRate
        // The song goes quiet under the voice and comes back after it.
        engine.volume = Float(volume) * 0.25
        voice.speaking = ObjectIdentifier(utterance)
        speech.speak(utterance)
    }

    // MARK: Songs from the phone

    private func phoneWants(_ ids: [String], lists named: [Named], finish: ShellFinish?) {
        if let finish { self.finish = finish }
        wanted = ids
        let chosen = choice > 0 && lists.indices.contains(choice - 1) ? lists[choice - 1].title : nil
        lists = named
        // The chosen list stays chosen if it is still there, by its name; otherwise everything plays.
        choice = chosen.flatMap { title in named.firstIndex { $0.title == title }.map { $0 + 1 } } ?? 0
        if let open = menu, open >= choices.count { menu = nil }
        let held = Set(songs.map(\.id.rawValue))
        places = places.filter { held.contains($0.key) }
        let keep = Set(ids)
        for song in songs where !keep.contains(song.id.rawValue) {
            if controller.track?.id == song.id { controller.pause() }
            try? FileManager.default.removeItem(at: file(for: song))
        }
        let byID = Dictionary(songs.map { ($0.id.rawValue, $0) }, uniquingKeysWith: { first, _ in first })
        songs = ids.compactMap { byID[$0] }
        settle()
    }

    private func arrived(_ track: Track, at url: URL) {
        var kept = track
        kept.relativePath = url.lastPathComponent
        kept.collection = .owned
        kept.available = true
        if let wanted, !wanted.contains(track.id.rawValue) {
            try? FileManager.default.removeItem(at: url)
            return
        }
        songs.removeAll { $0.id == kept.id }
        songs.append(kept)
        if let wanted {
            let rank = Dictionary(wanted.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
            songs.sort { (rank[$0.id.rawValue] ?? .max) < (rank[$1.id.rawValue] ?? .max) }
        }
        settle()
    }

    /// After the songs changed: the play order, the list kept, and the phone told.
    private func settle() {
        if let playing = controller.track, !songs.contains(where: { $0.id == playing.id }) {
            controller.pause()
        }
        let still = current.flatMap { track in songs.first { $0.id == track.id } }
        arrange(keeping: still)
        if still == nil { cued = order.first }
        if let data = try? JSONEncoder().encode(songs) { try? data.write(to: songsFile, options: .atomic) }
        link.report(holding: songs.map(\.id.rawValue))
        changed()
    }

    private func arrange(keeping track: Track?) {
        let list = base
        let from = track.flatMap { kept in list.firstIndex { $0.id == kept.id } } ?? 0
        order = playOrder(list, from: from, shuffle: position.order ?? .off).tracks
        controller.moved(to: track.flatMap(place(of:)))
    }

    func file(for track: Track) -> URL {
        link.folder.appendingPathComponent(track.relativePath)
    }

    // MARK: What shows and what is kept

    private func changed() {
        // A book part or an episode that has just started goes on from where it was left.
        if let track = controller.track, track.id != started {
            started = track.id
            let at = watchResume(at: places[track.id.rawValue], duration: engine.duration)
            if at > 0, engine.position < 1 { controller.seek(to: at) }
        }
        current = controller.track ?? cued
        playing = engine.isPlaying
        publishNowPlaying()
        save()
        keepPlaceWhilePlaying()
    }

    /// The watch may end the app at any time, so where a book is gets kept while it plays, not only
    /// when it is paused.
    private func keepPlaceWhilePlaying() {
        keeping?.cancel()
        guard playing, engine.duration >= 600 else { return }
        keeping = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(20))
                guard !Task.isCancelled, let self, self.engine.isPlaying else { return }
                self.keepPlace()
                self.save()
            }
        }
    }

    private func save() {
        let saved = Saved(position: position, volume: volume, finish: finish, wanted: wanted, current: current?.id.rawValue, lists: lists, choice: choice, places: places)
        if let data = try? JSONEncoder().encode(saved) { try? data.write(to: stateFile, options: .atomic) }
    }

    // MARK: Headphone buttons and the watch's Now Playing

    private func installRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in if self?.playing == false { self?.press(.playPause) } }
            return .success
        }
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in if self?.playing == true { self?.press(.playPause) } }
            return .success
        }
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.press(.playPause) }
            return .success
        }
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.press(.next) }
            return .success
        }
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.press(.previous) }
            return .success
        }
    }

    private func publishNowPlaying() {
        guard let track = current, !songs.isEmpty else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPMediaItemPropertyAlbumTitle: track.album,
            MPMediaItemPropertyPlaybackDuration: engine.duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: engine.position,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? 1.0 : 0.0,
        ]
    }
}

/// Hears when the voice is done. Asked whether it is speaking, the synthesizer says no until it has
/// begun, a tenth of a second or so after it was told to.
private final class Voice: NSObject, AVSpeechSynthesizerDelegate {
    /// What was said last. An earlier line cut off by it is not the end of the speaking.
    var speaking: ObjectIdentifier?
    var onQuiet: (() -> Void)?

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) { done(utterance) }
    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) { done(utterance) }

    private func done(_ utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        DispatchQueue.main.async {
            guard self.speaking == id else { return }
            self.speaking = nil
            self.onQuiet?()
        }
    }
}

/// Plays one file at a time with AVAudioPlayer, for the core's playback rules.
final class WatchEngine: NSObject, PlaybackEngine, AVAudioPlayerDelegate {
    private var player: AVAudioPlayer?
    private(set) var loadedURL: URL?
    var onEnd: (() -> Void)?
    var volume: Float = 0.75 {
        didSet { player?.volume = volume }
    }

    func load(_ url: URL) throws {
        let next = try AVAudioPlayer(contentsOf: url)
        next.delegate = self
        next.volume = volume
        next.prepareToPlay()
        player?.stop()
        player = next
        loadedURL = url
    }

    func play() { player?.play() }
    func pause() { player?.pause() }
    var isPlaying: Bool { player?.isPlaying ?? false }
    var position: TimeInterval { player?.currentTime ?? 0 }
    func seek(to time: TimeInterval) { player?.currentTime = time }
    var duration: TimeInterval { player?.duration ?? 0 }

    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        onEnd?()
    }
}
