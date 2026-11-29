import AudioToolbox
import OnePodCore
import UIKit

final class UIKitHaptics {
    private let press = UIImpactFeedbackGenerator(style: .medium)
    private let selection = UISelectionFeedbackGenerator()

    func perform(_ cue: HapticCue) {
        render(sensoryOutputs(haptic: cue, click: false))
    }

    func click() {
        render(sensoryOutputs(haptic: nil, click: true))
    }

    private func render(_ outputs: [SensoryOutput]) {
        for output in outputs {
            switch output {
            case .selectionTick:
                selection.selectionChanged()
                selection.prepare()
            case .centerImpact:
                press.impactOccurred(intensity: 0.72)
                press.prepare()
            case .click:
                AudioServicesPlaySystemSound(1104)
            }
        }
    }
}
