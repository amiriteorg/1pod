import AVFoundation
import MediaToolbox
import OnePodCore
import os

/// The equalizer at work on one item: the system hands it the sound on its way out.
final class EqualizerTap: @unchecked Sendable {
    private struct Work {
        var bank: FilterBank?
        var preset: EqualizerPreset
        var rate = 0.0
        var channels = 0
        /// The sound comes as 32-bit floats. It always has; anything else is left alone.
        var known = false
    }

    private let work: OSAllocatedUnfairLock<Work>

    init(_ preset: EqualizerPreset) {
        work = OSAllocatedUnfairLock(uncheckedState: Work(preset: preset))
    }

    func set(_ preset: EqualizerPreset) {
        let (rate, channels, known) = work.withLockUnchecked { ($0.rate, $0.channels, $0.known) }
        // Made here and only swapped in below, so the thread that plays the sound never waits for it.
        let bank = known && preset != .off ? FilterBank(preset, rate: rate, channels: channels) : nil
        let old = work.withLockUnchecked { work in
            let old = work.bank
            work.preset = preset
            work.bank = bank
            return old
        }
        _ = old
    }

    /// Has an item play through this. An item whose sound cannot be got at, such as a live stream in
    /// pieces, plays as it is.
    @MainActor
    func attach(to item: AVPlayerItem) async {
        guard let track = try? await item.asset.loadTracks(withMediaType: .audio).first else { return }
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: Unmanaged.passRetained(self).toOpaque(),
            init: { _, info, storage in storage.pointee = info },
            finalize: { tap in Unmanaged<EqualizerTap>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release() },
            prepare: { tap, _, format in EqualizerTap.of(tap).prepare(format.pointee) },
            unprepare: { _ in },
            process: { tap, frames, _, buffers, framesOut, flagsOut in
                guard MTAudioProcessingTapGetSourceAudio(tap, frames, buffers, flagsOut, nil, framesOut) == noErr else { return }
                EqualizerTap.of(tap).process(buffers, frames: framesOut.pointee)
            }
        )
        var tap: MTAudioProcessingTap?
        guard MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PreEffects, &tap) == noErr, let tap else {
            Unmanaged.passUnretained(self).release()
            return
        }
        let input = AVMutableAudioMixInputParameters(track: track)
        input.audioTapProcessor = tap
        let mix = AVMutableAudioMix()
        mix.inputParameters = [input]
        item.audioMix = mix
    }

    private static func of(_ tap: MTAudioProcessingTap) -> EqualizerTap {
        Unmanaged<EqualizerTap>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
    }

    private func prepare(_ format: AudioStreamBasicDescription) {
        let preset = work.withLockUnchecked { work in
            work.rate = format.mSampleRate
            work.channels = Int(format.mChannelsPerFrame)
            work.known = format.mFormatID == kAudioFormatLinearPCM && format.mFormatFlags & kAudioFormatFlagIsFloat != 0 && format.mBitsPerChannel == 32
            return work.preset
        }
        set(preset)
    }

    private func process(_ list: UnsafeMutablePointer<AudioBufferList>, frames: CMItemCount) {
        // Never waited for: while a new setting is swapped in, one piece of sound goes by as it is.
        work.withLockIfAvailableUnchecked { work in
            guard let bank = work.bank else { return }
            var channel = 0
            for buffer in UnsafeMutableAudioBufferListPointer(list) {
                let across = Int(buffer.mNumberChannels)
                guard let base = buffer.mData?.assumingMemoryBound(to: Float.self) else { continue }
                for place in 0..<across {
                    bank.process(base + place, count: Int(frames), channel: channel, stride: across)
                    channel += 1
                }
            }
        }
    }
}

/// How loud each song is, so Sound Check can play them all alike. A song is measured once, before or
/// as it first plays, and what was found is kept.
@MainActor
final class SoundCheck {
    /// Loudness in LUFS, by the name of the song's file.
    private var known: [String: Double] = [:]
    private var measuring: Set<String> = []
    private let file: URL
    /// A song was measured.
    var onMeasured: ((URL) -> Void)?

    init(root: URL) {
        file = root.appendingPathComponent("loudness.json")
        if let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode([String: Double].self, from: data) { known = saved }
    }

    /// How far to turn a song down. A song not measured yet plays as recorded until it is.
    func gain(for url: URL) -> Float {
        known[Self.key(url)].map { Float(LoudnessMeter.gain(loudness: $0)) } ?? 1
    }

    func measure(_ url: URL) {
        let key = Self.key(url)
        guard url.isFileURL || url.scheme?.lowercased() == "ipod-library", known[key] == nil, measuring.insert(key).inserted else { return }
        Task { [weak self] in
            let found = await Self.loudness(of: url)
            guard let self else { return }
            self.measuring.remove(key)
            guard let found else { return }
            self.known[key] = found
            if let data = try? JSONEncoder().encode(self.known) { try? data.write(to: self.file, options: .atomic) }
            self.onMeasured?(url)
        }
    }

    /// The app's own files are named by the song's id. The folder they are in may move with an update.
    private static func key(_ url: URL) -> String { url.isFileURL ? url.lastPathComponent : url.absoluteString }

    /// Reads the song through, off the main thread. Silence, which has no loudness, counts as very quiet.
    private nonisolated static func loudness(of url: URL) async -> Double? {
        let asset = AVURLAsset(url: url)
        guard let track = try? await asset.loadTracks(withMediaType: .audio).first,
              let format = try? await track.load(.formatDescriptions).first?.audioStreamBasicDescription,
              let reader = try? AVAssetReader(asset: asset)
        else { return nil }
        let channels = min(2, max(1, Int(format.mChannelsPerFrame)))
        let rate = format.mSampleRate > 0 ? min(format.mSampleRate, 48_000) : 44_100
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true,
            AVLinearPCMIsNonInterleaved: false, AVLinearPCMIsBigEndianKey: false,
            AVSampleRateKey: rate, AVNumberOfChannelsKey: channels,
        ])
        output.alwaysCopiesSampleData = true
        guard reader.canAdd(output) else { return nil }
        reader.add(output)
        guard reader.startReading() else { return nil }
        var meter = LoudnessMeter(rate: rate, channels: channels)
        while let sample = output.copyNextSampleBuffer() {
            guard let block = CMSampleBufferGetDataBuffer(sample) else { continue }
            let count = CMBlockBufferGetDataLength(block) / MemoryLayout<Float>.size
            var samples = [Float](repeating: 0, count: count)
            samples.withUnsafeMutableBufferPointer { buffer in
                guard CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: count * MemoryLayout<Float>.size, destination: buffer.baseAddress!) == noErr else { return }
                meter.add(buffer)
            }
        }
        return reader.status == .completed ? meter.loudness ?? -70 : nil
    }
}
