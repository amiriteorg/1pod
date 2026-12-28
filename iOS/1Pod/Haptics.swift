import AVFoundation
import CoreHaptics
import OnePodCore
import UIKit

/// What the wheel feels and sounds like.
///
/// Each detent is a sharp transient with a soft body a few milliseconds behind it, which
/// reads as a part moving rather than a buzz. Turning slowly lands every detent hard.
/// Turning fast lightens and sharpens them so they run together like a ratchet.
/// Phones without a Taptic Engine fall back to the UIKit generators.
final class Haptics {
    /// Multiplies the intensity of everything played. Set from Settings › Sound › Haptic strength.
    var strength: Float = 0.78

    private var engine: CHHapticEngine?
    private var running = false
    private var lastTick: TimeInterval = 0
    private let fallbackTick = UISelectionFeedbackGenerator()
    private let fallbackPress = UIImpactFeedbackGenerator(style: .rigid)
    private var clickPlayers: [AVAudioPlayer] = []
    private var nextClick = 0
    private var others = false
    private var othersAsked: TimeInterval = 0

    init() {
        startEngine()
        prepareClick()
    }

    /// One wheel detent.
    func tick() {
        let now = CACurrentMediaTime()
        let gap = now - lastTick
        lastTick = now
        let speed = Float(min(1, max(0, (0.13 - gap) / 0.10)))
        guard engine != nil else {
            fallbackTick.selectionChanged()
            fallbackTick.prepare()
            return
        }
        play([
            transient(intensity: 0.92 - 0.42 * speed, sharpness: 0.74 + 0.24 * speed, at: 0),
            transient(intensity: 0.34 - 0.20 * speed, sharpness: 0.18, at: 0.011),
        ])
    }

    /// The dome under the center or a wheel button going down.
    func press() {
        guard engine != nil else {
            fallbackPress.impactOccurred(intensity: CGFloat(0.9 * strength))
            fallbackPress.prepare()
            return
        }
        play([
            transient(intensity: 1.0, sharpness: 0.42, at: 0),
            continuous(intensity: 0.42, sharpness: 0.12, at: 0.004, duration: 0.034),
        ])
    }

    /// The dome coming back up.
    func release() {
        guard engine != nil else {
            fallbackPress.impactOccurred(intensity: 0.55)
            fallbackPress.prepare()
            return
        }
        play([transient(intensity: 0.62, sharpness: 0.88, at: 0)])
    }

    /// A wheel button pressed and let go as one tap.
    func button() {
        guard engine != nil else {
            fallbackPress.impactOccurred(intensity: 0.72)
            fallbackPress.prepare()
            return
        }
        play([
            transient(intensity: 0.95, sharpness: 0.5, at: 0),
            transient(intensity: 0.5, sharpness: 0.9, at: 0.05),
        ])
    }

    /// The end of a list: the wheel turns but nothing moves.
    func bump() {
        guard engine != nil else {
            fallbackPress.impactOccurred(intensity: 0.4)
            fallbackPress.prepare()
            return
        }
        play([
            transient(intensity: 0.8, sharpness: 0.1, at: 0),
            continuous(intensity: 0.3, sharpness: 0.05, at: 0.01, duration: 0.07),
        ])
    }

    /// Two curtains of a small shutter.
    func shutter() {
        guard engine != nil else {
            fallbackPress.impactOccurred(intensity: 1)
            fallbackPress.prepare()
            return
        }
        play([
            transient(intensity: 1.0, sharpness: 1.0, at: 0),
            continuous(intensity: 0.5, sharpness: 0.3, at: 0.01, duration: 0.05),
            transient(intensity: 0.85, sharpness: 0.7, at: 0.09),
        ])
    }

    /// The click from the player's own speaker. It mixes with the player's music and does not stop
    /// it. Another app's music it would stop, so while that plays the wheel is silent.
    func click() {
        guard !clickPlayers.isEmpty, !othersPlaying() else { return }
        let player = clickPlayers[nextClick]
        nextClick = (nextClick + 1) % clickPlayers.count
        player.currentTime = 0
        player.play()
    }

    /// Whether another app is playing, asked at most twice a second: the wheel clicks far oftener.
    private func othersPlaying() -> Bool {
        let now = CACurrentMediaTime()
        if now - othersAsked > 0.5 {
            others = AVAudioSession.sharedInstance().isOtherAudioPlaying
            othersAsked = now
        }
        return others
    }

    // MARK: Engine

    private func startEngine() {
        guard CHHapticEngine.capabilitiesForHardware().supportsHaptics else { return }
        guard let engine = try? CHHapticEngine() else { return }
        engine.playsHapticsOnly = true
        engine.stoppedHandler = { [weak self] _ in self?.running = false }
        engine.resetHandler = { [weak self] in self?.running = false }
        self.engine = engine
        running = (try? engine.start()) != nil
    }

    private func play(_ events: [CHHapticEvent]) {
        guard let engine else { return }
        do {
            if !running {
                try engine.start()
                running = true
            }
            let pattern = try CHHapticPattern(events: events, parameters: [])
            try engine.makePlayer(with: pattern).start(atTime: CHHapticTimeImmediate)
        } catch {
            running = false
        }
    }

    private func transient(intensity: Float, sharpness: Float, at time: TimeInterval) -> CHHapticEvent {
        CHHapticEvent(
            eventType: .hapticTransient,
            parameters: [
                CHHapticEventParameter(parameterID: .hapticIntensity, value: max(0, min(1, intensity * strength))),
                CHHapticEventParameter(parameterID: .hapticSharpness, value: max(0, min(1, sharpness))),
            ],
            relativeTime: time
        )
    }

    private func continuous(intensity: Float, sharpness: Float, at time: TimeInterval, duration: TimeInterval) -> CHHapticEvent {
        CHHapticEvent(
            eventType: .hapticContinuous,
            parameters: [
                CHHapticEventParameter(parameterID: .hapticIntensity, value: max(0, min(1, intensity * strength))),
                CHHapticEventParameter(parameterID: .hapticSharpness, value: max(0, min(1, sharpness))),
            ],
            relativeTime: time,
            duration: duration
        )
    }

    // MARK: Click

    /// Twelve milliseconds: two partials and a grain of noise, all decaying fast.
    private func prepareClick() {
        let rate = 44_100.0
        let count = Int(rate * 0.012)
        var noise: UInt32 = 0x1F2E3D4C
        var samples = Data(capacity: count * 2)
        for index in 0..<count {
            let t = Double(index) / rate
            noise = noise &* 1_664_525 &+ 1_013_904_223
            let grain = (Double(noise >> 8) / Double(1 << 24) - 0.5) * exp(-t * 1500) * 0.6
            let tone = sin(2 * .pi * 3900 * t) * 0.62 + sin(2 * .pi * 6700 * t) * 0.24
            let value = (tone * exp(-t * 560) + grain) * 0.8
            var sample = Int16(max(-1, min(1, value)) * Double(Int16.max)).littleEndian
            withUnsafeBytes(of: &sample) { samples.append(contentsOf: $0) }
        }
        var wav = Data()
        func append<T: FixedWidthInteger>(_ value: T) {
            var little = value.littleEndian
            withUnsafeBytes(of: &little) { wav.append(contentsOf: $0) }
        }
        wav.append(contentsOf: Array("RIFF".utf8))
        append(UInt32(36 + samples.count))
        wav.append(contentsOf: Array("WAVEfmt ".utf8))
        append(UInt32(16))
        append(UInt16(1))
        append(UInt16(1))
        append(UInt32(rate))
        append(UInt32(rate) * 2)
        append(UInt16(2))
        append(UInt16(16))
        wav.append(contentsOf: Array("data".utf8))
        append(UInt32(samples.count))
        wav.append(samples)
        for _ in 0..<4 {
            guard let player = try? AVAudioPlayer(data: wav, fileTypeHint: AVFileType.wav.rawValue) else { continue }
            player.volume = 0.6
            // Getting ready takes the sound over, which would stop another app's.
            if !othersPlaying() { player.prepareToPlay() }
            clickPlayers.append(player)
        }
    }
}
