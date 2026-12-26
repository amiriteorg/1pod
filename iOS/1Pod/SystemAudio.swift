import AVFoundation
import MediaPlayer
import OnePodCore
import UIKit

final class SystemAudio {
    private var installed = false

    func install(onCommand: @escaping (SessionCommand) -> Void) {
        guard !installed else { return }
        installed = true
        // Taking the sound over stops whatever another app is playing. Opening the player is no
        // reason to: Play does it.
        if AVAudioSession.sharedInstance().isOtherAudioPlaying {
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        } else {
            Self.activatePlayback()
        }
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

    private var coverKey = ""
    private var cover: MPMediaItemArtwork?

    /// What the lock screen, Control Center, the Dynamic Island, CarPlay and a watch show.
    /// iOS draws all of them from this, so the cover handed over here is the one the LCD shows.
    func update(_ info: NowPlayingInfo, cover picture: (key: String, image: UIImage)? = nil, index: Int? = nil, count: Int? = nil, live: Bool = false) {
        var payload: [String: Any] = [
            MPMediaItemPropertyTitle: info.title,
            MPMediaItemPropertyArtist: info.artist,
            MPMediaItemPropertyAlbumTitle: info.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: info.elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: info.rate,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: info.defaultRate,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
        if live {
            payload[MPNowPlayingInfoPropertyIsLiveStream] = true
        } else if info.duration.isFinite, info.duration > 0 {
            payload[MPMediaItemPropertyPlaybackDuration] = info.duration
        }
        MPRemoteCommandCenter.shared().changePlaybackPositionCommand.isEnabled = !live
        if let index, let count, count > 0 {
            payload[MPNowPlayingInfoPropertyPlaybackQueueIndex] = index
            payload[MPNowPlayingInfoPropertyPlaybackQueueCount] = count
        }
        if let picture {
            // The same object while the cover is the same, so the system does not redraw it on every update.
            if picture.key != coverKey || cover == nil {
                let image = picture.image
                cover = MPMediaItemArtwork(boundsSize: image.size) { @Sendable _ in image }
                coverKey = picture.key
            }
            payload[MPMediaItemPropertyArtwork] = cover
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = payload
    }

    func clear() {
        coverKey = ""
        cover = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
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
