import AudioToolbox
import OnePodCore
import UIKit

final class UIKitHaptics {
    private let press = UIImpactFeedbackGenerator(style: .medium)
    private let selection = UISelectionFeedbackGenerator()

    func perform(_ cue: HapticCue) {
        switch cue {
        case .selection:
            selection.selectionChanged()
            selection.prepare()
        case .centerPress:
            press.impactOccurred(intensity: 0.72)
            press.prepare()
        }
    }

    func click() {
        AudioServicesPlaySystemSound(1104)
    }
}
