import AVFoundation
import MediaPlayer
import OnePodCore

final class SystemAudio {
    private var installed = false

    func install(onCommand: @escaping (SessionCommand) -> Void) {
        guard !installed else { return }
        installed = true
        Self.activatePlayback()
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.pauseCommand.isEnabled = true
        center.togglePlayPauseCommand.isEnabled = true
        center.nextTrackCommand.isEnabled = true
        center.previousTrackCommand.isEnabled = true
        center.changePlaybackPositionCommand.isEnabled = true
        center.playCommand.addTarget { _ in onCommand(.remotePlay); return .success }
        center.pauseCommand.addTarget { _ in onCommand(.remotePause); return .success }
        center.togglePlayPauseCommand.addTarget { _ in onCommand(.remoteToggle); return .success }
        center.nextTrackCommand.addTarget { _ in onCommand(.remoteNext); return .success }
        center.previousTrackCommand.addTarget { _ in onCommand(.remotePrevious); return .success }
        center.changePlaybackPositionCommand.addTarget { event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            onCommand(.remoteSeek(event.positionTime))
            return .success
        }
        let session = AVAudioSession.sharedInstance()
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: session,
            queue: .main
        ) { note in
            onCommand(interruptionCommand(note.userInfo))
        }
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: session,
            queue: .main
        ) { note in
            onCommand(routeChangeCommand(note.userInfo))
        }
    }

    static func activatePlayback() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)
    }

    func update(_ info: NowPlayingInfo) {
        var payload: [String: Any] = [
            MPMediaItemPropertyTitle: info.title,
            MPMediaItemPropertyArtist: info.artist,
            MPMediaItemPropertyAlbumTitle: info.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: info.elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: info.rate,
        ]
        if info.duration.isFinite, info.duration > 0 {
            payload[MPMediaItemPropertyPlaybackDuration] = info.duration
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = payload
    }
}

private func interruptionCommand(_ userInfo: [AnyHashable: Any]?) -> SessionCommand {
    let type = userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
    if type == AVAudioSession.InterruptionType.began.rawValue {
        return .interruptionBegan
    }
    let options = userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
    let shouldResume = AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
    return .interruptionEnded(shouldResume: shouldResume)
}

private func routeChangeCommand(_ userInfo: [AnyHashable: Any]?) -> SessionCommand {
    let reasonValue = userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
    let reason: RouteChangeReason = reasonValue == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue
        ? .oldDeviceUnavailable
        : .other
    let previous = (userInfo?[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription)?
        .outputs.first?.portType.rawValue
    let current = AVAudioSession.sharedInstance().currentRoute.outputs.first?.portType.rawValue
    return routeCommand(reason: reason, previousPort: previous, currentPort: current)
}
