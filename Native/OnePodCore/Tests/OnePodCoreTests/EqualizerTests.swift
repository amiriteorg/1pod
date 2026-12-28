import XCTest
@testable import OnePodCore

final class EqualizerTests: XCTestCase {
    private func decibels(_ ratio: Double) -> Double { 20 * log10(ratio) }

    /// A tone, its channels in turn.
    private func tone(_ frequency: Double, level: Double = 1, seconds: Double, rate: Double = 48_000, channels: Int = 1) -> [Float] {
        (0..<Int(seconds * rate)).flatMap { i in [Float](repeating: Float(level * sin(2 * .pi * frequency * Double(i) / rate)), count: channels) }
    }

    func testEveryPresetHasTenBandsAndDoesWhatItSays() {
        XCTAssertEqual(EqualizerPreset.allCases.first, .off)
        for preset in EqualizerPreset.allCases {
            XCTAssertEqual(preset.gains.count, EqualizerPreset.frequencies.count, preset.title)
            XCTAssertLessThanOrEqual(preset.gains.map(abs).max() ?? 0, 6, preset.title)
        }
        func gain(_ preset: EqualizerPreset, _ frequency: Double) -> Double {
            decibels(preset.filters(rate: 44_100).reduce(1) { $0 * $1.response(at: frequency, rate: 44_100) })
        }
        XCTAssertGreaterThan(gain(.bassBooster, 60), 5)
        XCTAssertEqual(gain(.bassBooster, 8000), 0, accuracy: 0.3)
        XCTAssertLessThan(gain(.bassReducer, 60), -5)
        XCTAssertGreaterThan(gain(.trebleBooster, 10_000), 4)
        XCTAssertGreaterThan(gain(.vocalBooster, 1000) - gain(.vocalBooster, 80), 6)
        XCTAssertTrue(EqualizerPreset.off.filters(rate: 44_100).isEmpty)
        XCTAssertEqual(EqualizerPreset.off.headroom(rate: 44_100), 1)
    }

    func testNoToneAtFullScaleGoesOverIt() {
        for rate in [8_000.0, 22_050, 44_100, 48_000, 96_000] {
            for preset in EqualizerPreset.allCases {
                let filters = preset.filters(rate: rate), headroom = preset.headroom(rate: rate)
                for frequency in stride(from: 25.0, to: min(20_000, rate / 2), by: 37) {
                    let gain = filters.reduce(headroom) { $0 * $1.response(at: frequency, rate: rate) }
                    XCTAssertLessThan(gain, 1.02, "\(preset.title) \(frequency) Hz at \(rate)")
                }
            }
        }
    }

    func testTheFiltersDoToSoundWhatTheirResponseSays() {
        for frequency in [64.0, 1000, 8000] {
            let rate = 48_000.0
            let bank = FilterBank(.rock, rate: rate, channels: 1)
            var sound = tone(frequency, level: 0.5, seconds: 0.5)
            // In uneven pieces, as the system hands them over.
            sound.withUnsafeMutableBufferPointer { buffer in
                var at = 0
                for piece in sequence(first: 1, next: { $0 * 3 }) {
                    let count = min(piece, buffer.count - at)
                    guard count > 0 else { break }
                    bank.process(buffer.baseAddress! + at, count: count, channel: 0)
                    at += count
                }
            }
            // From its power, since at 8 kHz no sample need fall on the top of the wave.
            let peak = (sound.suffix(9600).reduce(0) { $0 + Double($1) * Double($1) } / 9600 * 2).squareRoot()
            let told = EqualizerPreset.rock.filters(rate: rate).reduce(EqualizerPreset.rock.headroom(rate: rate)) { $0 * $1.response(at: frequency, rate: rate) }
            XCTAssertEqual(peak, 0.5 * told, accuracy: 0.004, "\(frequency) Hz")
        }
    }

    func testChannelsDoNotLeakIntoEachOther() {
        let bank = FilterBank(.dance, rate: 44_100, channels: 2)
        var sound = tone(200, seconds: 0.1, rate: 44_100, channels: 2)
        for i in stride(from: 1, to: sound.count, by: 2) { sound[i] = 0 }
        sound.withUnsafeMutableBufferPointer { buffer in
            for channel in 0..<2 { bank.process(buffer.baseAddress! + channel, count: buffer.count / 2, channel: channel, stride: 2) }
        }
        XCTAssertTrue(stride(from: 1, to: sound.count, by: 2).allSatisfy { sound[$0] == 0 })
        XCTAssertTrue(stride(from: 0, to: sound.count, by: 2).contains { sound[$0] != 0 })
    }

    func testThePresetIsChosenOnItsPageAndKept() throws {
        var state = NavigationState(surface: .player, page: .settingsGroup(.sound, index: 0), collection: .demo, selectedTrackID: nil)
        state.settings.equalizer = .jazz
        let settings = menuRows(page: state.page, tracks: [], collection: .demo, settings: state.settings)
        state.page = .settingsGroup(.sound, index: try XCTUnwrap(settings.firstIndex { $0.title == "EQ" }))
        XCTAssertEqual(settings[state.page.index].hint, "Jazz")
        state = reduce(state, .select, tracks: []).state
        // It opens on the one in use.
        XCTAssertEqual(state.page, .equalizer(index: try XCTUnwrap(EqualizerPreset.allCases.firstIndex(of: .jazz))))
        state = reduce(reduce(state, .wheel(-100), tracks: []).state, .wheel(2), tracks: []).state
        state = reduce(state, .select, tracks: []).state
        XCTAssertEqual(state.settings.equalizer, .bassBooster)
        XCTAssertEqual(state.page, .equalizer(index: 2), "the page stays, to try another")
        XCTAssertEqual(menuRows(page: state.page, tracks: [], collection: .demo, settings: state.settings).filter { $0.hint == "✓" }.map(\.title), ["Bass Booster"])
        state.settings.soundCheck = true
        let kept = try JSONDecoder().decode(PlayerSettings.self, from: JSONEncoder().encode(state.settings))
        XCTAssertEqual(kept, state.settings)
        XCTAssertEqual(try JSONDecoder().decode(PlayerSettings.self, from: Data(#"{"equalizer":"from a later version"}"#.utf8)).equalizer, .off)
    }

    // MARK: Loudness

    private func loudness(_ sound: [Float], rate: Double = 48_000, channels: Int = 1) -> Double? {
        var meter = LoudnessMeter(rate: rate, channels: channels)
        var sound = sound
        sound.withUnsafeMutableBufferPointer { meter.add($0) }
        return meter.loudness
    }

    func testLoudnessIsWhatTheStandardSays() throws {
        // BS.1770: a 997 Hz tone at full scale in one channel reads -3.01, and in two 0.
        for rate in [44_100.0, 48_000] {
            XCTAssertEqual(try XCTUnwrap(loudness(tone(997, seconds: 3, rate: rate), rate: rate)), -3.01, accuracy: 0.05)
            XCTAssertEqual(try XCTUnwrap(loudness(tone(997, seconds: 3, rate: rate, channels: 2), rate: rate, channels: 2)), 0, accuracy: 0.05)
        }
        // EBU Tech 3341, case 1: -23 dBFS in both channels reads -23.
        XCTAssertEqual(try XCTUnwrap(loudness(tone(1000, level: pow(10, -23.0 / 20), seconds: 20, channels: 2), channels: 2)), -23, accuracy: 0.1)
    }

    func testQuietStretchesDoNotCount() throws {
        // EBU Tech 3341, case 3: 10 seconds at -36, 60 at -23, 10 at -36 read -23.
        let quiet = tone(1000, level: pow(10, -36.0 / 20), seconds: 10, rate: 8000, channels: 2)
        let sound = quiet + tone(1000, level: pow(10, -23.0 / 20), seconds: 60, rate: 8000, channels: 2) + quiet
        XCTAssertEqual(try XCTUnwrap(loudness(sound, rate: 8000, channels: 2)), -23, accuracy: 0.15)
        XCTAssertNil(loudness([Float](repeating: 0, count: 48_000)))
        XCTAssertNil(loudness(tone(1000, seconds: 0.3)))
    }

    func testLoudSongsAreTurnedDownAndQuietOnesLeft() {
        XCTAssertEqual(LoudnessMeter.gain(loudness: -8), pow(10, -0.5), accuracy: 0.001)
        XCTAssertEqual(LoudnessMeter.gain(loudness: -18), 1)
        XCTAssertEqual(LoudnessMeter.gain(loudness: -30), 1)
    }
}
