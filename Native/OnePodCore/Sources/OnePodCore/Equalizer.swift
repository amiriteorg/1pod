import Foundation

/// One second-order filter, as audio software has them: a bump, a shelf or a cut at a frequency.
public struct Biquad: Equatable, Sendable {
    public var b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0

    /// Raises or lowers what is around a frequency, by a gain in decibels.
    public static func peak(_ frequency: Double, gain: Double, q: Double, rate: Double) -> Biquad {
        let w = 2 * Double.pi * frequency / rate
        let alpha = sin(w) / (2 * q)
        let a = pow(10, gain / 40)
        let a0 = 1 + alpha / a
        return Biquad(b0: (1 + alpha * a) / a0, b1: -2 * cos(w) / a0, b2: (1 - alpha * a) / a0, a1: -2 * cos(w) / a0, a2: (1 - alpha / a) / a0)
    }

    /// How much a tone of some frequency is raised: 1 leaves it as it is.
    public func response(at frequency: Double, rate: Double) -> Double {
        let w = 2 * Double.pi * frequency / rate
        func size(_ c0: Double, _ c1: Double, _ c2: Double) -> Double {
            let re = c0 + c1 * cos(w) + c2 * cos(2 * w)
            let im = c1 * sin(w) + c2 * sin(2 * w)
            return (re * re + im * im).squareRoot()
        }
        return size(b0, b1, b2) / size(1, a1, a2)
    }
}

/// The sound settings under Settings › EQ, each a gain in decibels for ten frequencies an octave apart.
public enum EqualizerPreset: String, Codable, Equatable, Sendable, CaseIterable {
    case off, acoustic, bassBooster, bassReducer, classical, dance, electronic, hipHop, jazz, loudness, pop, rnb, rock, smallSpeakers, spokenWord, trebleBooster, trebleReducer, vocalBooster

    public static let frequencies: [Double] = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]

    public var title: String {
        switch self {
        case .off: return "Off"
        case .acoustic: return "Acoustic"
        case .bassBooster: return "Bass Booster"
        case .bassReducer: return "Bass Reducer"
        case .classical: return "Classical"
        case .dance: return "Dance"
        case .electronic: return "Electronic"
        case .hipHop: return "Hip-Hop"
        case .jazz: return "Jazz"
        case .loudness: return "Loudness"
        case .pop: return "Pop"
        case .rnb: return "R&B"
        case .rock: return "Rock"
        case .smallSpeakers: return "Small Speakers"
        case .spokenWord: return "Spoken Word"
        case .trebleBooster: return "Treble Booster"
        case .trebleReducer: return "Treble Reducer"
        case .vocalBooster: return "Vocal Booster"
        }
    }

    public var gains: [Double] {
        switch self {
        case .off: return [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
        case .acoustic: return [4, 4, 3, 1, 1.5, 1.5, 3, 3.5, 3, 2]
        case .bassBooster: return [6, 5, 4, 2.5, 1, 0, 0, 0, 0, 0]
        case .bassReducer: return [-6, -5, -4, -2.5, -1, 0, 0, 0, 0, 0]
        case .classical: return [4, 3.5, 3, 2, -1, -1, 0, 2, 3, 3.5]
        case .dance: return [4, 6, 4.5, 0, 1.5, 3, 4.5, 4, 3, 0]
        case .electronic: return [4, 3.5, 1, 0, -2, 2, 1, 1.5, 4, 4.5]
        case .hipHop: return [5, 4, 1.5, 3, -1, -1, 1.5, -0.5, 2, 3]
        case .jazz: return [4, 3, 1.5, 2, -1.5, -1.5, 0, 1.5, 3, 3.5]
        case .loudness: return [6, 4, 1, 0, -1, 0, 0, 1, 4, 5]
        case .pop: return [-1.5, -1, 0, 2, 4, 4, 2, 0, -1, -1.5]
        case .rnb: return [3, 6, 5, 1.5, -2, -1.5, 2, 2.5, 3, 3.5]
        case .rock: return [5, 4, 3, 1.5, -0.5, -1, 0.5, 2.5, 3.5, 4.5]
        case .smallSpeakers: return [5.5, 4.5, 3.5, 2.5, 1.5, 0, -1.5, -2.5, -3.5, -4]
        case .spokenWord: return [-3.5, -0.5, 0, 0.5, 3.5, 4.5, 4.5, 4, 2.5, 0]
        case .trebleBooster: return [0, 0, 0, 0, 0, 1, 2.5, 4, 5, 6]
        case .trebleReducer: return [0, 0, 0, 0, 0, -1, -2.5, -4, -5, -6]
        case .vocalBooster: return [-1.5, -3, -3, 1.5, 3.5, 3.5, 3, 1.5, 0, -1.5]
        }
    }

    /// The filters for sound of some sample rate. A band the rate has no room for is left out.
    public func filters(rate: Double) -> [Biquad] {
        zip(Self.frequencies, gains).filter { $0.1 != 0 && $0.0 < rate * 0.45 }.map { .peak($0.0, gain: $0.1, q: 1.1, rate: rate) }
    }

    /// How far the whole is turned down first. Music is recorded up to full scale, and a raised band
    /// would go over it and crackle.
    public func headroom(rate: Double) -> Double {
        let filters = filters(rate: rate)
        guard !filters.isEmpty else { return 1 }
        var most = 1.0
        var frequency = 20.0
        while frequency < min(20_000, rate / 2) {
            most = max(most, filters.reduce(1) { $0 * $1.response(at: frequency, rate: rate) })
            frequency *= 1.06
        }
        return 1 / most
    }
}

/// Runs sound through some filters, a buffer at a time. It takes no memory while it works, so it can
/// be used where the sound is played.
public final class FilterBank: @unchecked Sendable {
    private let filters: [Biquad]
    private let gain: Double
    private let channels: Int
    /// Two numbers for each filter in each channel: what is left of the sound before.
    private let state: UnsafeMutablePointer<Double>

    public init(_ filters: [Biquad], gain: Double = 1, channels: Int) {
        self.filters = filters
        self.gain = gain
        self.channels = max(1, channels)
        state = .allocate(capacity: max(1, filters.count * self.channels * 2))
        state.initialize(repeating: 0, count: max(1, filters.count * self.channels * 2))
    }

    public convenience init(_ preset: EqualizerPreset, rate: Double, channels: Int) {
        self.init(preset.filters(rate: rate), gain: preset.headroom(rate: rate), channels: channels)
    }

    deinit { state.deallocate() }

    /// `stride` is how far apart a channel's samples are: the number of channels where they are mixed in turn.
    public func process(_ samples: UnsafeMutablePointer<Float>, count: Int, channel: Int, stride: Int = 1) {
        guard channel < channels else { return }
        if gain != 1 {
            for i in 0..<count { samples[i * stride] = Float(Double(samples[i * stride]) * gain) }
        }
        filters.withUnsafeBufferPointer { filters in
            for index in 0..<filters.count {
                let f = filters[index]
                let kept = state + (channel * filters.count + index) * 2
                var z1 = kept[0], z2 = kept[1]
                for i in 0..<count {
                    let x = Double(samples[i * stride])
                    let y = f.b0 * x + z1
                    z1 = f.b1 * x - f.a1 * y + z2
                    z2 = f.b2 * x - f.a2 * y
                    samples[i * stride] = Float(y)
                }
                kept[0] = z1
                kept[1] = z2
            }
        }
    }
}

/// How loud a recording sounds, measured the way broadcasters do it (ITU-R BS.1770): the sound is
/// weighted as ears hear it, and quiet stretches do not count.
public struct LoudnessMeter {
    /// What songs are brought down to, in LUFS. Those that are quieter are left as they are.
    public static let target = -18.0

    private let channels: Int
    private let weights: FilterBank
    /// Loudness is taken over 0.4 seconds, every 0.1 seconds.
    private let hop: Int
    private var sum = 0.0
    private var held = 0
    private var hops: [Double] = []

    public init(rate: Double, channels: Int) {
        self.channels = max(1, channels)
        hop = max(1, Int(rate / 10))
        func shape(_ frequency: Double, _ q: Double) -> (k: Double, damp: Double, a0: Double) {
            let k = tan(Double.pi * frequency / rate)
            return (k, k / q, 1 + k / q + k * k)
        }
        let head = shape(1681.974450955533, 0.7071752369554196)
        let high = pow(10, 3.999843853973347 / 20), mid = pow(high, 0.4996667741545416)
        let low = shape(38.13547087602444, 0.5003270373238773)
        func poles(_ s: (k: Double, damp: Double, a0: Double)) -> (Double, Double) { (2 * (s.k * s.k - 1) / s.a0, (1 - s.damp + s.k * s.k) / s.a0) }
        weights = FilterBank([
            Biquad(b0: (high + mid * head.damp + head.k * head.k) / head.a0, b1: 2 * (head.k * head.k - high) / head.a0, b2: (high - mid * head.damp + head.k * head.k) / head.a0, a1: poles(head).0, a2: poles(head).1),
            Biquad(b0: 1, b1: -2, b2: 1, a1: poles(low).0, a2: poles(low).1),
        ], channels: self.channels)
    }

    /// Takes in more sound, its channels in turn. The samples are changed.
    public mutating func add(_ samples: UnsafeMutableBufferPointer<Float>) {
        guard let base = samples.baseAddress else { return }
        let frames = samples.count / channels
        for channel in 0..<channels { weights.process(base + channel, count: frames, channel: channel, stride: channels) }
        for frame in 0..<frames {
            for channel in 0..<channels {
                let x = Double(base[frame * channels + channel])
                sum += x * x
            }
            held += 1
            if held == hop {
                hops.append(sum / Double(hop))
                sum = 0
                held = 0
            }
        }
    }

    /// The loudness so far in LUFS, or nil for silence and for less than 0.4 seconds.
    public var loudness: Double? {
        guard hops.count >= 4 else { return nil }
        func level(_ power: Double) -> Double { -0.691 + 10 * log10(max(power, 1e-12)) }
        func mean(_ list: [Double]) -> Double { list.reduce(0, +) / Double(list.count) }
        let blocks = (3..<hops.count).map { (hops[$0] + hops[$0 - 1] + hops[$0 - 2] + hops[$0 - 3]) / 4 }.filter { level($0) > -70 }
        guard !blocks.isEmpty else { return nil }
        let floor = level(mean(blocks)) - 10
        return level(mean(blocks.filter { level($0) > floor }))
    }

    /// How far to turn a song down, 1 being as recorded.
    public static func gain(loudness: Double) -> Double {
        min(1, pow(10, (target - loudness) / 20))
    }
}
