import XCTest
@testable import OnePodCore

final class WheelAndTagTests: XCTestCase {
    func testTwentyFourExactStepsCompleteARevolution() {
        var gesture = WheelGesture(angle: -.pi)
        var angle = -Double.pi
        var total = 0
        for _ in 0..<WheelGesture.stops {
            angle += WheelGesture.step
            if angle > .pi { angle -= 2 * .pi }
            total += gesture.rotate(to: angle)
        }
        XCTAssertEqual(total, 24)
        XCTAssertEqual(gesture.remainder, 0, accuracy: 1e-9)
    }

    func testClockwiseCrossesTheAngleDiscontinuityByOneStop() {
        var gesture = WheelGesture(angle: 3.1)
        XCTAssertEqual(gesture.rotate(to: -3.1), 0)
        let next = -3.1 + WheelGesture.step
        XCTAssertEqual(gesture.rotate(to: next), 1)
    }

    func testReversalHalfwayBetweenStopsCancels() {
        var gesture = WheelGesture(angle: 0)
        XCTAssertEqual(gesture.rotate(to: WheelGesture.step / 2), 0)
        XCTAssertFalse(gesture.moved)
        XCTAssertEqual(gesture.rotate(to: 0), 0)
        XCTAssertEqual(gesture.remainder, 0, accuracy: 1e-9)
    }

    func testDragPastTheThresholdSuppressesAFollowingTap() {
        var gesture = WheelGesture(angle: 0)
        _ = gesture.rotate(to: 0.2)
        XCTAssertTrue(gesture.moved)
        XCTAssertGreaterThan(gesture.distance, WheelGesture.dragThreshold)
    }

    func testTaggedMP3AndFLACAndDamagedBytes() {
        let mp3 = id3(title: "Glass Hours", artist: "Sora Vale", album: "Crosslight", disc: "2/3", track: "4/12")
        let tags = readTags(prefix: mp3)
        XCTAssertEqual(tags.title, "Glass Hours")
        XCTAssertEqual(tags.artist, "Sora Vale")
        XCTAssertEqual(tags.album, "Crosslight")
        XCTAssertEqual(tags.disc, 2)
        XCTAssertEqual(tags.trackNumber, 4)

        let flac = flacComment(title: "Low Orbit", artist: "Phase Index", album: "Soft Relay", pictureBytes: 32)
        let flacTags = readTags(prefix: flac)
        XCTAssertEqual(flacTags.title, "Low Orbit")
        XCTAssertEqual(flacTags.artist, "Phase Index")
        XCTAssertEqual(flacTags.album, "Soft Relay")

        XCTAssertEqual(readTags(prefix: Data([1, 2, 3, 4])), AudioTags())
        let real = try! Data(contentsOf: Fixture.audio.appendingPathComponent("glass.mp3"))
        XCTAssertNil(readTags(prefix: real).title)
        XCTAssertEqual(sniffFormat(header: real.prefix(16), filename: "glass.mp3"), .mp3)
        let orbit = try! Data(contentsOf: Fixture.audio.appendingPathComponent("orbit.flac"))
        XCTAssertEqual(sniffFormat(header: orbit.prefix(16), filename: "orbit.flac"), .flac)
    }

    func testFilenameFallbackAndDiscOrder() {
        let described = describeTrack(relativePath: "Rips/glass.mp3", tags: AudioTags())
        XCTAssertEqual(described.title, "glass")
        XCTAssertEqual(described.artist, "Unknown artist")
        XCTAssertEqual(described.album, "Rips")
        XCTAssertEqual(described.folder, "Rips")
        XCTAssertEqual(described.disc, 1)

        let albums = groupAlbums([
            sampleTrack(id: "b", title: "Second", disc: 1, number: 2),
            sampleTrack(id: "a", title: "First", disc: 1, number: 1),
            sampleTrack(id: "c", title: "Disc two", disc: 2, number: 1),
        ])
        XCTAssertEqual(albums.count, 1)
        XCTAssertEqual(albums[0].tracks.map(\.id.rawValue), ["a", "b", "c"])
    }
}

private func id3(title: String, artist: String, album: String, disc: String, track: String) -> Data {
    func frame(_ id: String, _ text: String) -> Data {
        let body = Data([3]) + Data(text.utf8)
        var size = body.count
        var encoded = [UInt8](repeating: 0, count: 4)
        for index in stride(from: 3, through: 0, by: -1) {
            encoded[index] = UInt8(size & 0x7F)
            size >>= 7
        }
        return Data(id.utf8) + Data(encoded) + Data([0, 0]) + body
    }
    let frames = frame("TIT2", title) + frame("TPE1", artist) + frame("TALB", album) + frame("TPOS", disc) + frame("TRCK", track)
    var size = frames.count
    var encoded = [UInt8](repeating: 0, count: 4)
    for index in stride(from: 3, through: 0, by: -1) {
        encoded[index] = UInt8(size & 0x7F)
        size >>= 7
    }
    return Data("ID3".utf8) + Data([4, 0, 0]) + Data(encoded) + frames
}

private func flacComment(title: String, artist: String, album: String, pictureBytes: Int) -> Data {
    func row(_ key: String, _ value: String) -> Data {
        let text = Data("\(key)=\(value)".utf8)
        var length = UInt32(text.count).littleEndian
        return Data(bytes: &length, count: 4) + text
    }
    let vendor = Data("test".utf8)
    var vendorLength = UInt32(vendor.count).littleEndian
    var count = UInt32(3).littleEndian
    let block = Data(bytes: &vendorLength, count: 4) + vendor + Data(bytes: &count, count: 4)
        + row("TITLE", title) + row("ARTIST", artist) + row("ALBUM", album)
    var data = Data("fLaC".utf8)
    if pictureBytes > 0 {
        data.append(6)
        data.append(UInt8((pictureBytes >> 16) & 0xFF))
        data.append(UInt8((pictureBytes >> 8) & 0xFF))
        data.append(UInt8(pictureBytes & 0xFF))
        data.append(Data(repeating: 0, count: pictureBytes))
    }
    data.append(0x84)
    data.append(UInt8((block.count >> 16) & 0xFF))
    data.append(UInt8((block.count >> 8) & 0xFF))
    data.append(UInt8(block.count & 0xFF))
    data.append(block)
    return data
}
