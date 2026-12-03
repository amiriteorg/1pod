import Foundation
import XCTest
@testable import OnePodCore

/// The tag reader on every kind of file the player takes, and the ways a cover is found when a
/// song has none of its own.
final class CoverFinderTests: XCTestCase {
    private func b32(_ value: Int) -> Data { Data([UInt8(value >> 24 & 255), UInt8(value >> 16 & 255), UInt8(value >> 8 & 255), UInt8(value & 255)]) }
    private func l32(_ value: Int) -> Data { Data([UInt8(value & 255), UInt8(value >> 8 & 255), UInt8(value >> 16 & 255), UInt8(value >> 24 & 255)]) }
    private func sync(_ value: Int) -> Data { Data([UInt8(value >> 21 & 127), UInt8(value >> 14 & 127), UInt8(value >> 7 & 127), UInt8(value & 127)]) }
    private func latin(_ text: String) -> Data { text.data(using: .isoLatin1)! }

    /// Reads the bytes the two ways the app can, and expects the same answer.
    private func read(_ data: Data, _ name: String = "file.bin", file: StaticString = #filePath, line: UInt = #line) throws -> AudioTags {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let url = root.appendingPathComponent(name)
        try data.write(to: url)
        let tags = readTags(file: url)
        if data.count < 3_000_000 { XCTAssertEqual(tags, readTags(prefix: data), file: file, line: line) }
        return tags
    }

    // MARK: M4A

    private func box(_ type: String, _ body: Data) -> Data { b32(body.count + 8) + latin(type) + body }
    private func value(_ kind: Int, _ body: Data) -> Data { box("data", b32(kind) + b32(0) + body) }

    private func m4a(covers: [Data] = [], moovFirst: Bool = false, longAudio: Bool = false, plainMeta: Bool = false, audio: Int = 4096) -> Data {
        var list = box("\u{A9}nam", value(1, Data("Fallin'".utf8))) + box("\u{A9}ART", value(1, Data("Alicia Keys".utf8)))
        list += box("\u{A9}alb", value(1, Data("Songs In A Minor".utf8))) + box("aART", value(1, Data("Alicia Keys & Co".utf8)))
        list += box("trkn", value(0, Data([0, 0, 0, 4, 0, 16, 0, 0]))) + box("disk", value(0, Data([0, 0, 0, 2, 0, 2])))
        if !covers.isEmpty { list += box("covr", covers.reduce(Data()) { $0 + value(13, $1) }) }
        let handler = box("hdlr", Data(count: 25))
        let meta = box("meta", (plainMeta ? Data() : b32(0)) + handler + box("ilst", list))
        let moov = box("moov", box("mvhd", Data(count: 100)) + box("trak", Data(count: 300)) + box("udta", meta))
        let start = box("ftyp", latin("M4A ") + b32(0) + latin("M4A mp42"))
        let mdat = longAudio ? b32(1) + latin("mdat") + b32(0) + b32(audio + 16) + Data(repeating: 0x55, count: audio) : box("mdat", Data(repeating: 0x55, count: audio))
        return start + (moovFirst ? moov + mdat : mdat + moov)
    }

    func testM4ANamesAndCoverAreReadWhereverTheyAreInTheFile() throws {
        let cover = try jpeg(side: 64)
        let back = try jpeg(side: 48)
        for data in [m4a(covers: [cover, back]), m4a(covers: [cover], moovFirst: true), m4a(covers: [cover], longAudio: true), m4a(covers: [cover], plainMeta: true)] {
            let tags = try read(data, "song.m4a")
            XCTAssertEqual(tags.title, "Fallin'")
            XCTAssertEqual(tags.artist, "Alicia Keys")
            XCTAssertEqual(tags.album, "Songs In A Minor")
            XCTAssertEqual(tags.albumArtist, "Alicia Keys & Co")
            XCTAssertEqual(tags.trackNumber, 4)
            XCTAssertEqual(tags.disc, 2)
            XCTAssertEqual(tags.artwork?.bytes, cover)
        }
        XCTAssertNil(try read(m4a()).artwork)
        // Audio of any length in front costs nothing: thirty megabytes of it, with the names after.
        XCTAssertEqual(try read(m4a(covers: [cover], audio: 30 * 1024 * 1024), "long.m4a").artwork?.bytes, cover)
        // Cut anywhere, it gives what it has and stops.
        let whole = m4a(covers: [cover])
        for cut in stride(from: 0, to: whole.count, by: 97) { _ = readTags(prefix: whole.prefix(cut)) }
        // Sizes that lie are not followed.
        _ = readTags(prefix: box("ftyp", latin("M4A ")) + b32(0x7FFF_FFFF) + latin("moov") + Data(count: 40))
        _ = readTags(prefix: box("ftyp", latin("M4A ")) + b32(1) + latin("moov") + Data(repeating: 0xFF, count: 8) + Data(count: 40))
        _ = readTags(prefix: box("ftyp", latin("M4A ")) + b32(3) + latin("moov") + Data(count: 40))
    }

    // MARK: MP3

    private func frame(_ id: String, _ body: Data, flags: UInt8 = 0, size: Data? = nil) -> Data { Data(id.utf8) + (size ?? b32(body.count)) + Data([0, flags]) + body }
    private func text(_ id: String, _ value: String, v4: Bool = false) -> Data {
        let body = Data([3]) + Data(value.utf8)
        return frame(id, body, size: v4 ? sync(body.count) : b32(body.count))
    }
    private func tag(_ version: UInt8, _ frames: Data, flags: UInt8 = 0) -> Data { Data("ID3".utf8) + Data([version, 0, flags]) + sync(frames.count) + frames }
    private func treated(_ data: Data) -> Data {
        var out = Data()
        let bytes = [UInt8](data)
        for (index, byte) in bytes.enumerated() {
            out.append(byte)
            let next = index + 1 < bytes.count ? bytes[index + 1] : 0
            if byte == 0xFF, next >= 0xE0 || next == 0 { out.append(0) }
        }
        return out
    }
    private let audio = Data([0xFF, 0xFB, 0x90, 0x00]) + Data(repeating: 0x55, count: 400)

    func testMP3TagsOfEveryShapeAreRead() throws {
        let cover = try jpeg(side: 64)
        XCTAssertTrue(cover.starts(with: [0xFF, 0xD8, 0xFF, 0xE0]), "the picture has to hold the bytes that are treated")
        let picture = Data([0]) + Data("image/jpg".utf8) + Data([0, 3, 0]) + cover
        let names = text("TIT2", "Shout") + text("TPE1", "Tears for Fears")

        // 2.3 with the whole tag treated.
        var tags = try read(tag(3, treated(names + frame("APIC", picture)), flags: 0x80) + audio)
        XCTAssertEqual(tags.title, "Shout")
        XCTAssertEqual(tags.artwork?.bytes, cover)
        // The flag set by a program that did not do it.
        tags = try read(tag(3, names + frame("APIC", picture), flags: 0x80) + audio)
        XCTAssertEqual(tags.artwork?.bytes, cover)
        // 2.4: each frame treated, with a length in front of it.
        let body = b32(picture.count) + treated(picture)
        tags = try read(tag(4, text("TIT2", "Shout", v4: true) + frame("APIC", body, flags: 0x03, size: sync(body.count)), flags: 0x80) + audio)
        XCTAssertEqual(tags.title, "Shout")
        XCTAssertEqual(tags.artwork?.bytes, cover)
        // An extended header in front, in both layouts.
        XCTAssertEqual(try read(tag(3, b32(6) + Data(count: 6) + names, flags: 0x40) + audio).artist, "Tears for Fears")
        XCTAssertEqual(try read(tag(4, sync(6) + Data([1, 0]) + text("TIT2", "Shout", v4: true), flags: 0x40) + audio).title, "Shout")
        // 2.4 with 2.3's sizes, as iTunes wrote them, where the two differ.
        let long = Data([0]) + Data("image/jpeg".utf8) + Data([0, 3, 0]) + cover
        XCTAssertGreaterThan(long.count, 127)
        tags = try read(tag(4, frame("APIC", long, size: b32(long.count)) + text("TIT2", "Shout", v4: true)) + audio)
        XCTAssertEqual(tags.artwork?.bytes, cover)
        XCTAssertEqual(tags.title, "Shout")
        // An empty frame, and padding.
        tags = try read(tag(3, frame("TCON", Data()) + names + Data(count: 500)) + audio)
        XCTAssertEqual(tags.title, "Shout")
        // A description in UTF-16 ended with one zero instead of two.
        let odd = Data([1]) + Data("image/jpeg".utf8) + Data([0, 3, 0]) + cover
        XCTAssertEqual(try read(tag(3, frame("APIC", odd)) + audio).artwork?.bytes, cover)
        // Two artists in one frame, and UTF-8 that says it is Latin-1.
        let two = frame("TPE1", Data([3]) + Data("Alicia Keys\0Jay-Z".utf8)) + frame("TALB", Data([0]) + Data("Déjà".utf8))
        tags = try read(tag(3, two) + audio)
        XCTAssertEqual(tags.artist, "Alicia Keys; Jay-Z")
        XCTAssertEqual(tags.album, "Déjà")
        // UTF-16 with no mark.
        XCTAssertEqual(try read(tag(3, frame("TIT2", Data([1]) + "Woman".data(using: .utf16LittleEndian)!)) + audio).title, "Woman")
    }

    func testTagsAtTheEndOfAFileAreRead() throws {
        func fixed(_ text: String, _ size: Int) -> Data { latin(text) + Data(count: size - latin(text).count) }
        let v1 = Data("TAG".utf8) + fixed("Mad World", 30) + fixed("Tears for Fears", 30) + fixed("The Hurting", 30) + fixed("1983", 4) + fixed("", 28) + Data([0, 2, 17])
        XCTAssertEqual(v1.count, 128)
        var tags = try read(audio + v1, "old.mp3")
        XCTAssertEqual(tags.title, "Mad World")
        XCTAssertEqual(tags.artist, "Tears for Fears")
        XCTAssertEqual(tags.album, "The Hurting")
        XCTAssertEqual(tags.trackNumber, 2)

        let cover = try jpeg(side: 40)
        func item(_ key: String, _ value: Data, binary: Bool = false) -> Data { l32(value.count) + l32(binary ? 2 : 0) + Data(key.utf8) + Data([0]) + value }
        let items = item("Title", Data("Change".utf8)) + item("Album Artist", Data("TFF".utf8)) + item("Cover Art (Front)", Data("front.jpg\0".utf8) + cover, binary: true)
        let footer = Data("APETAGEX".utf8) + l32(2000) + l32(items.count + 32) + l32(3) + l32(0) + Data(count: 8)
        // Both at once: the fuller one first, the old one for what is missing.
        tags = try read(audio + items + footer + v1, "both.mp3")
        XCTAssertEqual(tags.title, "Change")
        XCTAssertEqual(tags.albumArtist, "TFF")
        XCTAssertEqual(tags.artist, "Tears for Fears")
        XCTAssertEqual(tags.artwork?.bytes, cover)
        // A footer that lies about its length is not followed.
        _ = readTags(prefix: audio + Data("APETAGEX".utf8) + l32(2000) + l32(0x7FFF_FFFF) + l32(3) + Data(count: 12))
    }

    // MARK: WAV, AIFF, Ogg

    func testWAVAndAIFFNamesAndCoversAreRead() throws {
        let cover = try jpeg(side: 40)
        let id3 = tag(3, text("TIT2", "Troubles") + text("TPE1", "Alicia Keys") + frame("APIC", Data([0]) + Data("image/jpeg".utf8) + Data([0, 3, 0]) + cover))
        func chunk(_ id: String, _ body: Data, _ size: (Int) -> Data) -> Data { Data(id.utf8) + size(body.count) + body + Data(count: body.count % 2) }
        func info(_ id: String, _ text: String) -> Data { chunk(id, Data(text.utf8) + Data([0]), l32) }
        let list = Data("INFO".utf8) + info("INAM", "From The List") + info("IART", "Listed") + info("IPRD", "List Album") + info("ITRK", "7")
        func wav(_ chunks: Data) -> Data { Data("RIFF".utf8) + l32(chunks.count + 4) + Data("WAVE".utf8) + chunks }
        let sound = chunk("fmt ", Data(count: 16), l32) + chunk("data", Data(count: 999), l32)
        var tags = try read(wav(sound + chunk("LIST", list, l32)), "a.wav")
        XCTAssertEqual([tags.title, tags.artist, tags.album], ["From The List", "Listed", "List Album"])
        XCTAssertEqual(tags.trackNumber, 7)
        tags = try read(wav(chunk("LIST", list, l32) + sound + chunk("id3 ", id3, l32)), "b.wav")
        XCTAssertEqual(tags.title, "Troubles", "the fuller tag wins")
        XCTAssertEqual(tags.album, "List Album")
        XCTAssertEqual(tags.artwork?.bytes, cover)

        let aiff = chunk("COMM", Data(count: 18), b32) + chunk("NAME", Data("Named".utf8), b32) + chunk("SSND", Data(count: 301), b32)
        func form(_ chunks: Data) -> Data { Data("FORM".utf8) + b32(chunks.count + 4) + Data("AIFF".utf8) + chunks }
        XCTAssertEqual(try read(form(aiff), "a.aiff").title, "Named")
        tags = try read(form(aiff + chunk("ID3 ", id3, b32)), "b.aiff")
        XCTAssertEqual(tags.title, "Troubles")
        XCTAssertEqual(tags.artwork?.bytes, cover)
        // A length that runs off the end, or is nothing like one.
        _ = readTags(prefix: wav(Data("LIST".utf8) + l32(0x7FFF_FFFF) + list))
        _ = readTags(prefix: form(Data("ID3 ".utf8) + Data(repeating: 0xFF, count: 4) + id3))
    }

    func testOggCommentsAndACoverAcrossManyPagesAreRead() throws {
        let cover = try jpeg(side: 900)
        XCTAssertGreaterThan(cover.count, 70_000, "more than one page holds")
        let block = b32(3) + b32(10) + Data("image/jpeg".utf8) + b32(0) + Data(count: 16) + b32(cover.count) + cover
        let rows = ["TITLE=Superwoman", "ARTIST=Alicia Keys", "ARTIST=Guest", "ALBUM=As I Am", "TRACKNUMBER=3/14", "metadata_block_picture=" + block.base64EncodedString()]
        var comment = l32(4) + Data("test".utf8) + l32(rows.count)
        for row in rows { comment += l32(row.utf8.count) + Data(row.utf8) }
        func pages(_ packets: [Data], serial: Int = 9) -> Data {
            var out = Data()
            for (number, packet) in packets.enumerated() {
                var rest = packet
                var done = false
                while !done {
                    var table: [UInt8] = []
                    var body = Data()
                    while table.count < 255 {
                        let piece = rest.prefix(255)
                        table.append(UInt8(piece.count))
                        body += piece
                        rest = Data(rest.dropFirst(piece.count))
                        if piece.count < 255 { done = true; break }
                    }
                    var head = Data("OggS".utf8)
                    head.append(contentsOf: [0, number == 0 ? 2 : 0] as [UInt8])
                    head.append(Data(count: 8))
                    head.append(l32(serial))
                    head.append(Data(count: 8))
                    head.append(UInt8(table.count))
                    head.append(contentsOf: table)
                    out.append(head)
                    out.append(body)
                }
            }
            return out
        }
        for data in [pages([Data("OpusHead".utf8) + Data(count: 11), Data("OpusTags".utf8) + comment, Data(count: 80)]),
                     pages([Data([1]) + Data("vorbis".utf8) + Data(count: 23), Data([3]) + Data("vorbis".utf8) + comment, Data(count: 80)])] {
            let tags = try read(data, "a.ogg")
            XCTAssertEqual(tags.title, "Superwoman")
            XCTAssertEqual(tags.artist, "Alicia Keys; Guest")
            XCTAssertEqual(tags.album, "As I Am")
            XCTAssertEqual(tags.trackNumber, 3)
            XCTAssertEqual(tags.artwork?.bytes, cover)
            for cut in stride(from: 0, to: data.count, by: 4001) { _ = readTags(prefix: data.prefix(cut)) }
        }
    }

    func testAFLACFileWithAnID3TagOnItsFrontIsStillFLAC() throws {
        let cover = try jpeg(side: 40)
        let disc = tag(3, text("TIT2", "From The ID3") + text("TPE2", "Only Here")) + flac(title: "From The FLAC", pictures: [(3, "image/jpeg", cover)])
        let tags = try read(disc, "a.flac")
        XCTAssertEqual(tags.title, "From The FLAC")
        XCTAssertEqual(tags.albumArtist, "Only Here")
        XCTAssertEqual(tags.artwork?.bytes, cover)
        XCTAssertEqual(sniffFormat(header: disc.prefix(16), filename: "a.flac"), .flac)
        XCTAssertEqual(sniffFormat(header: disc.prefix(16), filename: "a.mp3"), .mp3)
    }

    func testNoBytesMakeTheReaderFall() {
        var seed: UInt64 = 42
        func next() -> UInt8 { seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407; return UInt8(truncatingIfNeeded: seed >> 33) }
        let starts: [Data] = [Data("ID3".utf8) + Data([3, 0, 0x80]), Data("ID3".utf8) + Data([4, 0, 0xC0]), Data("ID3".utf8) + Data([2, 0, 0]), Data("fLaC".utf8),
                              b32(24) + latin("ftypM4A "), Data("RIFF".utf8) + l32(100) + Data("WAVE".utf8), Data("FORM".utf8) + b32(100) + Data("AIFF".utf8), Data("OggS".utf8), Data()]
        for start in starts {
            for length in [0, 1, 5, 12, 40, 200, 1500] {
                for _ in 0..<40 { _ = readTags(prefix: start + Data((0..<length).map { _ in next() })) }
            }
        }
    }

    // MARK: Pictures of other kinds

    func testPicturesOfOtherKindsAreKeptAsJPEG() throws {
        XCTAssertEqual(EmbeddedArtwork.kind(of: Data([0x49, 0x49, 0x2A, 0x00, 1, 1])), "image/tiff")
        XCTAssertEqual(EmbeddedArtwork.kind(of: Data([0, 0, 0, 24]) + Data("ftypheic".utf8)), "image/heic")
        XCTAssertEqual(EmbeddedArtwork.kind(of: Data([0, 0, 0, 24]) + Data("ftypavif".utf8)), "image/avif")
        XCTAssertNil(EmbeddedArtwork.kind(of: Data([0, 0, 0, 24]) + Data("ftypM4A ".utf8)))
        XCTAssertNil(EmbeddedArtwork.kind(of: Data("BMnot a bitmap".utf8)))
        // A two by two bitmap.
        var bitmap = Data("BM".utf8)
        for number in [70, 0, 54, 40, 2, 2] { bitmap.append(l32(number)) }
        bitmap.append(contentsOf: [1, 0, 24, 0] as [UInt8])
        bitmap.append(Data(count: 24))
        bitmap.append(Data(repeating: 0x7F, count: 16))
        let art = try XCTUnwrap(EmbeddedArtwork(mime: "", bytes: bitmap))
        XCTAssertEqual(art.mime, "image/bmp")
        XCTAssertEqual(shrunkCover(art).mime, "image/jpeg")
    }

    // MARK: A second reading

    func testSongsImportedByAnOlderReaderGetTheirNamesAndCovers() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let cover = try jpeg(side: 90)
        let song = root.appendingPathComponent("04.m4a")
        try m4a(covers: [cover]).write(to: song)
        let library = root.appendingPathComponent("library")
        let store = try LibraryStore(root: library)
        // As it was: nothing read from the file.
        let ids = try store.import([
            ImportSource(relativePath: "Keys/04.m4a", modifiedAtMillis: 1, fileURL: song, tags: AudioTags()),
            ImportSource(relativePath: "Keys/mine.m4a", modifiedAtMillis: 2, fileURL: song, tags: AudioTags(title: "My Own Name", artist: "Me")),
        ]).added
        XCTAssertEqual(try store.ownedTracks().map(\.title), ["04", "My Own Name"])
        XCTAssertEqual(try store.hasArtwork(ids[0]), false)
        store.close()
        let index = try SQL(path: library.appendingPathComponent("index.sqlite").path)
        try index.run("UPDATE meta SET value = '2' WHERE key = 'art_reader'")
        index.close()

        let reopened = try LibraryStore(root: library)
        XCTAssertNil(try reopened.hasArtwork(ids[0]))
        XCTAssertEqual(Set(try reopened.artworkBacklog().map(\.id)), Set(ids))
        var changed = 0
        for item in try reopened.artworkBacklog() where try reopened.settle(readTags(file: item.file), for: item.id) { changed += 1 }
        XCTAssertEqual(changed, 2)
        let tracks = try reopened.ownedTracks()
        XCTAssertEqual(tracks[0].title, "Fallin'")
        XCTAssertEqual(tracks[0].artist, "Alicia Keys")
        XCTAssertEqual(tracks[0].album, "Songs In A Minor")
        XCTAssertEqual(tracks[0].trackNumber, 4)
        XCTAssertEqual(tracks[0].disc, 2)
        // A name the tags gave before is left alone.
        XCTAssertEqual(tracks[1].title, "My Own Name")
        XCTAssertEqual(tracks[1].artist, "Me")
        XCTAssertEqual(tracks[1].album, "Songs In A Minor")
        XCTAssertEqual(try reopened.artwork(for: ids[0])?.bytes, cover)
        XCTAssertEqual(try reopened.hasArtwork(ids[0]), true)
        XCTAssertTrue(try reopened.artworkBacklog().isEmpty)
        XCTAssertFalse(try reopened.settle(readTags(file: song), for: ids[0]), "nothing left to change")
        XCTAssertFalse(try reopened.settle(AudioTags(title: "x"), for: try XCTUnwrap(TrackID(rawValue: "stranger"))))
    }

    // MARK: Cover files

    func testACoverFileIsFoundUnderTheNamesPeopleUse() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let picture = try jpeg(side: 24)
        func album(_ name: String, _ files: [String]) throws -> URL {
            let folder = root.appendingPathComponent(name, isDirectory: true)
            for file in files {
                let url = folder.appendingPathComponent(file)
                try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                try picture.write(to: url)
            }
            return folder
        }
        func found(_ name: String, _ files: [String]) throws -> String? { folderCover(in: try album(name, files))?.lastPathComponent }
        XCTAssertEqual(try found("a", ["back.jpg", "Cover.JPEG"]), "Cover.JPEG")
        XCTAssertEqual(try found("b", ["Tears for Fears - Elemental (Front).jpg", "Tears for Fears - Elemental (Back).jpg", "CD.jpg"]), "Tears for Fears - Elemental (Front).jpg")
        XCTAssertEqual(try found("c", ["AlbumArt_{1B2C}_Large.jpg", "AlbumArt_{1B2C}_Small.jpg", "notes.png"]), "AlbumArt_{1B2C}_Large.jpg")
        XCTAssertEqual(try found("The Hurting", ["the hurting.webp", "booklet.png"]), "the hurting.webp")
        XCTAssertNil(try found("d", ["scan1.jpg", "scan2.jpg"]))
        // In a folder of scans, and for one disc of an album, in the album's own folder.
        let scans = try album("Scanned", ["Scans/front.png", "Scans/back.png"])
        XCTAssertNotNil(folderArtwork(in: scans))
        let discs = try album("Two Discs", ["folder.jpg", "CD 1/readme.txt", "Disc2/readme.txt"])
        XCTAssertNotNil(folderArtwork(for: discs.appendingPathComponent("CD 1/01.flac"), within: root))
        XCTAssertNotNil(folderArtwork(for: discs.appendingPathComponent("Disc2/01.flac"), within: discs))
        // Not past what was picked, and not up from a folder that is not a disc.
        XCTAssertNil(folderArtwork(for: discs.appendingPathComponent("CD 1/01.flac"), within: discs.appendingPathComponent("CD 1")))
        let nested = try album("Artist", ["photo.jpg", "Album/readme.txt"])
        XCTAssertNil(folderArtwork(for: nested.appendingPathComponent("Album/01.flac"), within: root))
        for name in ["CD1", "disc 2", "Disk_03", "Side A", "LP 2"] { XCTAssertTrue(isDiscFolder(name), name) }
        for name in ["CD", "Discovery", "Side Effects", "1", "cd sampler 2004"] { XCTAssertFalse(isDiscFolder(name), name) }
    }

    func testAnAlbumOnTheServerTakesTheCoverBesideItsSongs() throws {
        // The same choice as on the phone, made from the names the server lists.
        XCTAssertEqual(folderCoverName(among: ["back.jpg", "Cover.JPEG", "01.flac"], folder: "a"), "Cover.JPEG")
        XCTAssertEqual(folderCoverName(among: ["Tears for Fears - Elemental (Back).jpg", "CD.jpg", "Tears for Fears - Elemental (Front).jpg"], folder: "b"), "Tears for Fears - Elemental (Front).jpg")
        XCTAssertEqual(folderCoverName(among: ["AlbumArt_{1B2C}_Small.jpg", "AlbumArt_{1B2C}_Large.jpg", "notes.png"], folder: "c"), "AlbumArt_{1B2C}_Large.jpg")
        XCTAssertEqual(folderCoverName(among: ["booklet.png", "the hurting.webp"], folder: "The Hurting"), "the hurting.webp")
        XCTAssertEqual(folderCoverName(among: ["only.png", "01.mp3"], folder: "e"), "only.png")
        XCTAssertNil(folderCoverName(among: ["scan1.jpg", "scan2.jpg"], folder: "d"))
        XCTAssertNil(folderCoverName(among: [".cover.jpg", "01.flac"], folder: "f"), "a hidden file is not a cover")

        // The folders to look in: the song's own, then for one disc the album's, never above what was added.
        XCTAssertEqual(coverFolders(forFile: "Music/Elemental/01.flac", within: "Music"), ["Music/Elemental"])
        XCTAssertEqual(coverFolders(forFile: "Music/Two Discs/CD 1/01.flac", within: "Music"), ["Music/Two Discs/CD 1", "Music/Two Discs"])
        XCTAssertEqual(coverFolders(forFile: "Music/Two Discs/CD 1/01.flac", within: "Music/Two Discs/CD 1"), ["Music/Two Discs/CD 1"])
        XCTAssertEqual(coverFolders(forFile: "Music/Artist/Album/01.flac", within: "Music"), ["Music/Artist/Album"], "only a disc folder looks up")
        XCTAssertEqual(coverFolders(forFile: "Disc 2/01.flac", within: ""), ["Disc 2", ""])
        XCTAssertEqual(coverFolders(forFile: "01.flac", within: ""), [""])

        // A listing keeps its pictures apart. They are never offered as something to play.
        let account = CloudAccount(server: URL(string: "https://example.org")!, user: "mira", appPassword: "p")
        let base = "/remote.php/dav/files/mira"
        let listing = Data(("<d:multistatus xmlns:d=\"DAV:\">" + [
            ("\(base)/Music/Elemental/", true), ("\(base)/Music/Elemental/01.flac", false), ("\(base)/Music/Elemental/Folder.JPG", false),
            ("\(base)/Music/Elemental/notes.txt", false), ("\(base)/Music/Elemental/Scans/", true),
            ("\(base)/Music/Elemental/../cover.jpg", false), ("\(base)/Music/Other/cover.jpg", false),
        ].map { href, folder in
            "<d:response><d:href>\(href)</d:href><d:propstat><d:prop><d:resourcetype>\(folder ? "<d:collection/>" : "")</d:resourcetype><d:getcontentlength>10</d:getcontentlength></d:prop></d:propstat></d:response>"
        }.joined() + "</d:multistatus>").utf8)
        let folder = parseCloudFolder(listing, account: account, path: "Music/Elemental")
        XCTAssertEqual(folder.items.map(\.path), ["Music/Elemental/Scans", "Music/Elemental/01.flac"])
        XCTAssertEqual(folder.pictures.map(\.path), ["Music/Elemental/Folder.JPG"])
        XCTAssertEqual(parseCloudListing(listing, account: account, path: "Music/Elemental"), folder.items)
    }

    func testACoverFromTheServerIsKeptOnThePhoneUntilItChanges() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let covers = KeptCovers(directory: root.appendingPathComponent("covers"))
        let jpeg = try XCTUnwrap(EmbeddedArtwork(mime: "", bytes: Data([0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3])))
        let png = try XCTUnwrap(EmbeddedArtwork(mime: "", bytes: Data([0x89, 0x50, 0x4E, 0x47, 4, 5, 6])))
        XCTAssertNil(covers.picture("Music/Elemental"))
        XCTAssertNil(covers.mark("Music/Elemental"))

        covers.keep(jpeg, mark: "cover.jpg 10 1", as: "Music/Elemental")
        XCTAssertEqual(covers.picture("Music/Elemental"), jpeg)
        XCTAssertEqual(covers.mark("Music/Elemental"), "cover.jpg 10 1")
        XCTAssertEqual(KeptCovers(directory: covers.directory).picture("Music/Elemental"), jpeg, "it is still there when the app opens again")
        XCTAssertNil(covers.picture("Music/Other"), "each folder has its own")

        covers.keep(png, mark: "cover.png 12 2", as: "Music/Elemental")
        XCTAssertEqual(covers.picture("Music/Elemental"), png, "a changed picture replaces the one kept")
        XCTAssertEqual(covers.mark("Music/Elemental"), "cover.png 12 2")

        let names = try FileManager.default.contentsOfDirectory(atPath: covers.directory.path)
        XCTAssertEqual(Set(names.map { ($0 as NSString).pathExtension }), ["cover", "mark"])
        XCTAssertTrue(names.allSatisfy { ($0 as NSString).deletingPathExtension.allSatisfy(\.isHexDigit) }, "only hex from the folder's name reaches the file system: \(names)")

        covers.forget("Music/Elemental")
        XCTAssertNil(covers.picture("Music/Elemental"))
        XCTAssertNil(covers.mark("Music/Elemental"))
    }

    // MARK: Songs of one album

    private func song(_ id: String, artist: String, album: String, albumArtist: String = "", folder: String, path: String = "x.mp3") -> Track {
        var track = sampleTrack(id: id, album: album, artist: artist, folder: folder)
        track.albumArtist = albumArtist
        track.relativePath = path
        return track
    }

    func testSongsOfOneAlbumLendEachOtherTheirCover() {
        let a = song("a", artist: "Alicia Keys", album: "Girl on Fire (Deluxe)", folder: "One")
        let b = song("b", artist: "Alicia Keys", album: "Girl On Fire", folder: "Two")
        let c = song("c", artist: "Alicia Keys feat. Maxwell", album: "Girl on Fire", albumArtist: "Alicia Keys", folder: "Three")
        let d = song("d", artist: "Someone", album: "Now 50", folder: "Now")
        let e = song("e", artist: "Someone Else", album: "Now 50", folder: "Now")
        let f = song("f", artist: "Other", album: "Girl On Fire", folder: "Four")
        let g = song("g", artist: "Alicia Keys", album: "Loose files", folder: "Loose files")
        let h = song("h", artist: "Alicia Keys", album: "Loose files", folder: "Loose files")
        let mates = AlbumMates([a, b, c, d, e, f, g, h])
        XCTAssertEqual(Set(mates.others(of: a).map(\.rawValue)), ["b", "c"])
        XCTAssertEqual(mates.others(of: d).map(\.rawValue), ["e"], "a collection holds together by its folder")
        XCTAssertTrue(mates.others(of: f).isEmpty, "the same title by another artist is another album")
        XCTAssertTrue(mates.others(of: g).isEmpty, "loose files are not an album")
        XCTAssertEqual(mates.others(of: a, limit: 1).count, 1)
        XCTAssertTrue(AlbumMates([]).others(of: a).isEmpty)
    }

    func testNamesForALookupComeFromTheTagsOrTheFolders() {
        func names(_ artist: String, _ album: String, _ path: String, albumArtist: String = "") -> String? {
            let folder = (path as NSString).deletingLastPathComponent
            return coverNames(song("a", artist: artist, album: album, albumArtist: albumArtist, folder: folder.isEmpty ? "Loose files" : folder, path: path))
                .map { $0.artist + " | " + $0.album }
        }
        XCTAssertEqual(names("Alicia Keys", "HERE", "x.mp3"), "Alicia Keys | HERE")
        XCTAssertEqual(names("A feat. B", "C", "x.mp3", albumArtist: "A"), "A | C")
        XCTAssertEqual(names("Unknown artist", "The Hurting", "Tears for Fears/The Hurting/01.mp3"), "Tears for Fears | The Hurting")
        XCTAssertEqual(names("Unknown artist", "1983 - The Hurting [FLAC]", "Music/Tears for Fears/1983 - The Hurting [FLAC]/01.flac"), "Tears for Fears | The Hurting")
        XCTAssertEqual(names("Unknown artist", "Tears for Fears - The Hurting", "Tears for Fears - The Hurting/01.mp3"), "Tears for Fears | The Hurting")
        XCTAssertEqual(names("Unknown artist", "CD1", "Tears for Fears/Elemental/CD1/01.mp3"), "Tears for Fears | Elemental")
        XCTAssertEqual(names("Unknown artist", "Hits", "Hits/01 - Tears for Fears - Mad World.mp3"), "Tears for Fears | Hits")
        // No telling whose or which: nothing is asked.
        XCTAssertNil(names("Unknown artist", "The Hurting", "Downloads/The Hurting/01.mp3"))
        XCTAssertNil(names("Unknown artist", "Night", "Night/untagged.mp3"))
        XCTAssertNil(names("Alicia Keys", "Loose files", "x.mp3"))
        XCTAssertNil(names("Unknown artist", "Loose files", "Artist - Song.mp3"))
    }

    func testPlainTitlesLoseYearsAndRipNotes() {
        XCTAssertEqual(plainAlbumTitle("1985 - Songs From The Big Chair"), "Songs From The Big Chair")
        XCTAssertEqual(plainAlbumTitle("(1985) Songs From The Big Chair [FLAC 24-96]"), "Songs From The Big Chair")
        XCTAssertEqual(plainAlbumTitle("Elemental (1993) [Vinyl Rip]"), "Elemental")
        XCTAssertEqual(plainAlbumTitle("As I Am (2007)"), "As I Am")
        XCTAssertEqual(plainAlbumTitle("As I Am [320 kbps]"), "As I Am")
        // Titles that are numbers, or begin with one, stay whole.
        for title in ["1989", "1984", "2001", "1962-1966", "25", "19", "1999 Remixes"] { XCTAssertEqual(plainAlbumTitle(title), title) }
    }

    // MARK: Online matches

    private func reply(_ rows: [(id: String, title: String, by: String, score: Int, kind: String)]) -> Data {
        let groups = rows.map { ["id": $0.id, "title": $0.title, "score": $0.score, "primary-type": $0.kind, "artist-credit": [["name": $0.by, "artist": ["name": $0.by]]]] as [String: Any] }
        return try! JSONSerialization.data(withJSONObject: ["release-groups": groups])
    }

    func testOnlyTheAlbumThatWasAskedForIsTaken() {
        func rank(_ artist: String, _ album: String, _ rows: [(id: String, title: String, by: String, score: Int, kind: String)]) -> [String] {
            rankCoverMatches(reply(rows), artist: artist, album: album)
        }
        // The right one is taken even when the database is less sure of it than of another.
        XCTAssertEqual(rank("Tears for Fears", "The Hurting", [("x", "The Hurting Kind", "Someone", 100, "Album"), ("y", "The Hurting", "Tears for Fears", 78, "Album")]), ["y"])
        // Spelled differently, it is still the one.
        XCTAssertEqual(rank("Tears For Fears", "Tears Roll Down (Greatest Hits 82-92)", [("s", "Laid So Low (Tears Roll Down)", "Tears for Fears", 100, "Single"), ("a", "Tears Roll Down: Greatest Hits 82–92", "Tears for Fears", 100, "Album")]).first, "a")
        XCTAssertEqual(rank("JAY-Z feat. Alicia Keys", "Blueprint 3", [("a", "The Blueprint 3", "Jay‐Z", 90, "Album")]), ["a"])
        XCTAssertEqual(rank("Beyonce", "I Am... Sasha Fierce", [("a", "I Am… Sasha Fierce", "Beyoncé", 85, "Album")]), ["a"])
        XCTAssertEqual(rank("P!nk", "Funhouse", [("a", "Funhouse", "P!nk", 100, "Album")]), ["a"])
        XCTAssertEqual(rank("Simon and Garfunkel", "Bookends", [("a", "Bookends", "Simon & Garfunkel", 100, "Album")]), ["a"])
        // Another album, however sure the database is.
        XCTAssertEqual(rank("Alicia Keys", "Unplugged", [("a", "Unplugged", "Nirvana", 100, "Album")]), [])
        XCTAssertEqual(rank("Queen", "Greatest Hits", [("a", "Greatest Hits II", "Queen", 93, "Album")]), ["a"], "with no better match, the nearest")
        XCTAssertEqual(rank("Queen", "Greatest Hits", [("b", "Greatest Hits II", "Queen", 100, "Album"), ("a", "Greatest Hits", "Queen", 90, "Album")]), ["a", "b"])
        XCTAssertEqual(rank("Alicia Keys", "HERE", [("a", "Here Comes the Sun", "Alicia Keys", 100, "Album")]), [])
        // An album before a single of the same name, and a studio album before a live one.
        XCTAssertEqual(rank("Alicia Keys", "Girl on Fire", [("s", "Girl on Fire", "Alicia Keys", 100, "Single"), ("a", "Girl on Fire", "Alicia Keys", 100, "Album")]), ["a", "s"])
        // A collection by many, and an artist named in their own script.
        XCTAssertEqual(rank("Someone", "Now That's What I Call Music", [("a", "Now That’s What I Call Music", "Various Artists", 100, "Album")]), ["a"])
        XCTAssertEqual(rank("Utada Hikaru", "First Love", [("a", "First Love", "宇多田ヒカル", 100, "Album")]), ["a"])
        XCTAssertEqual(rank("Utada Hikaru", "First Love", [("a", "First Love", "宇多田ヒカル", 60, "Album")]), [])
        // A reply about releases gives the release group each belongs to.
        let releases = Data(#"{"releases":[{"id":"r1","score":100,"title":"The Hurting","artist-credit":[{"name":"Tears for Fears"}],"release-group":{"id":"g1","primary-type":"Album"}},{"id":"r2","score":99,"title":"The Hurting","artist-credit":[{"name":"Tears for Fears"}],"release-group":{"id":"g1","primary-type":"Album"}}]}"#.utf8)
        XCTAssertEqual(rankCoverMatches(releases, artist: "Tears for Fears", album: "The Hurting"), ["g1"])
        XCTAssertEqual(rankCoverMatches(Data("oops".utf8), artist: "A", album: "B"), [])
        XCTAssertEqual(rankCoverMatches(reply([]), artist: "A", album: "B"), [])
        XCTAssertEqual(rank("A", "", [("a", "", "A", 100, "Album")]), [])
    }

    func testTheSecondCatalogueIsAskedWithWordsOnlyAndCheckedTheSame() throws {
        func words(_ artist: String, _ album: String) -> String? {
            catalogueSearchURL(artist: artist, album: album).flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "srsearch" }?.value }
        }
        XCTAssertEqual(words("JAY-Z feat. Alicia Keys", "The Blueprint 3 (Deluxe Edition)"), "haswbstatement:P436 the blueprint 3 jay z")
        // Nothing in a name is a search instruction.
        XCTAssertEqual(words("x\" OR haswbstatement:P31=Q5", "-intitle:secret ~*"), "haswbstatement:P436 intitle secret x or haswbstatement p31 q5")
        XCTAssertNil(words("", "The Hurting"))
        XCTAssertNil(words("Tears for Fears", " "))
        let url = try XCTUnwrap(catalogueSearchURL(artist: "A", album: "B"))
        XCTAssertEqual(url.host, "www.wikidata.org")
        XCTAssertEqual(url.scheme, "https")

        XCTAssertEqual(parseCatalogueSearch(Data(#"{"query":{"search":[{"title":"Q64089"},{"title":"P31"},{"title":"Q1|Q2"},{"title":"Q376611"}]}}"#.utf8)), ["Q64089", "Q376611"])
        XCTAssertEqual(parseCatalogueSearch(Data(#"{"query":{"search":[]}}"#.utf8)), [])
        XCTAssertNil(parseCatalogueSearch(Data("<html>busy</html>".utf8)), "no answer is not an empty one")
        XCTAssertNil(catalogueEntriesURL([]))
        XCTAssertTrue(try XCTUnwrap(catalogueEntriesURL(["Q1", "Q2"])).absoluteString.contains("ids=Q1%7CQ2"))

        let song = "11111111-1111-4111-8111-111111111111", album = "22222222-2222-4222-8222-222222222222", other = "33333333-3333-4333-8333-333333333333"
        func entry(_ id: String, _ label: String, _ about: String, _ group: String, aliases: String = "{}") -> String {
            #""\#(id)":{"labels":{"en":{"language":"en","value":"\#(label)"}},"aliases":\#(aliases),"descriptions":{"en":{"value":"\#(about)"}},"claims":{"P31":[{"mainsnak":{"datavalue":{"value":{"id":"Q482994"}}}}],"P436":[{"mainsnak":{"datavalue":{"value":"\#(group)","type":"string"}}},{"mainsnak":{"snaktype":"novalue"}}]}}"#
        }
        let data = Data(("{\"entities\":{" + [
            entry("Q1", "Girl on Fire", "2012 song by Alicia Keys", song),
            entry("Q2", "Girl on Fire", "2012 studio album by Alicia Keys", album),
            entry("Q3", "Girl on Fire", "2010 album by Somebody", other),
            entry("Q4", "Girl on Fire Tour", "concert tour by Alicia Keys", other),
            entry("Q5", "Other Name", "album by Alicia Keys", "44444444-4444-4444-8444-444444444444", aliases: #"{"en":[{"value":"Girl On Fire"}]}"#),
            #""Q6":{"missing":"","labels":[],"descriptions":[],"aliases":[]}"#,
        ].joined(separator: ",") + "}}").utf8)
        XCTAssertEqual(rankCatalogueMatches(data, order: ["Q1", "Q2", "Q3", "Q4", "Q5", "Q6", "Q9"], artist: "Alicia Keys feat. Nicki Minaj", album: "Girl On Fire (Deluxe)"), [album, "44444444-4444-4444-8444-444444444444", song])
        XCTAssertEqual(rankCatalogueMatches(data, order: ["Q2"], artist: "Nobody", album: "Girl On Fire"), [])
        XCTAssertEqual(rankCatalogueMatches(Data("oops".utf8), order: ["Q2"], artist: "Alicia Keys", album: "Girl On Fire"), [])
        // An id that is not one does not become part of an address.
        let bad = Data(("{\"entities\":{" + entry("Q1", "Girl on Fire", "album by Alicia Keys", "../../etc") + "}}").utf8)
        XCTAssertEqual(rankCatalogueMatches(bad, order: ["Q1"], artist: "Alicia Keys", album: "Girl on Fire"), [])
    }

    func testACoverIsAskedForInEverySizeTheArchiveHas() {
        XCTAssertEqual(coverImageURLs(releaseGroup: "1b022e01-4da6-387b-8658-8678046e4cef").map(\.absoluteString), [
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-500",
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front",
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-1200",
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-250",
        ])
        XCTAssertEqual(coverImageURLs(releaseGroup: "../etc"), [])
        XCTAssertEqual(coverImageURLs(releaseGroup: ""), [])
    }

    // MARK: How long a file plays

    func testLengthIsReadFromEveryKindOfHeader() throws {
        // The demo recordings, against what ffprobe says of them.
        for (name, seconds) in [("drift.m4a", 22.588), ("glass.mp3", 17.297), ("orbit.flac", 20.426)] {
            XCTAssertEqual(try XCTUnwrap(audioDuration(file: Fixture.audio.appendingPathComponent(name))), seconds, accuracy: 0.06, name)
        }
        func chunk(_ id: String, _ body: Data, _ size: (Int) -> Data) -> Data { Data(id.utf8) + size(body.count) + body + Data(count: body.count % 2) }
        // Two seconds of 8 kHz, 16-bit, mono.
        var format = Data([1, 0, 1, 0]) + l32(8000)
        format += l32(16_000) + Data([2, 0, 16, 0])
        let wav = Data("RIFF".utf8) + l32(0) + Data("WAVE".utf8) + chunk("fmt ", format, l32) + chunk("LIST", Data("INFO".utf8), l32) + chunk("data", Data(count: 32_000), l32)
        XCTAssertEqual(try XCTUnwrap(audioDuration(data: wav)), 2, accuracy: 0.001)
        // Three seconds at 44100, whose rate is an eighty-bit float.
        let rate = Data([0x40, 0x0E, 0xAC, 0x44, 0, 0, 0, 0, 0, 0])
        let common = Data([0, 2]) + b32(132_300) + Data([0, 16]) + rate
        let aiff = Data("FORM".utf8) + b32(0) + Data("AIFF".utf8) + chunk("COMM", common, b32) + chunk("SSND", Data(count: 8), b32)
        XCTAssertEqual(try XCTUnwrap(audioDuration(data: aiff)), 3, accuracy: 0.001)
        // An MP3 with no length in it, worked out from 128 kbit/s: 16 000 bytes are a second.
        let frame = Data([0xFF, 0xFB, 0x90, 0x00]) + Data(count: 413)
        var mp3 = Data()
        for _ in 0..<40 { mp3 += frame }
        XCTAssertEqual(try XCTUnwrap(audioDuration(data: mp3)), Double(mp3.count) / 16_000, accuracy: 0.001)
        // The same with a tag in front of it, which is not sound.
        XCTAssertEqual(try XCTUnwrap(audioDuration(data: tag(3, text("TIT2", "Shout") + Data(count: 5000)) + mp3)), Double(mp3.count) / 16_000, accuracy: 0.001)
        // A count of frames in the first one is exact.
        let counted = frame.prefix(36) + Data("Xing".utf8) + b32(1) + b32(1000) + Data(count: 300)
        XCTAssertEqual(try XCTUnwrap(audioDuration(data: counted + mp3)), 1000 * 1152 / 44_100, accuracy: 0.001)
        // An Opus stream: the last page says 96 312 samples, the first says 312 are not heard.
        let opus = Data("OggS".utf8) + Data([0, 2]) + Data(count: 20) + Data([1, 19]) + Data("OpusHead".utf8) + Data([1, 2, 0x38, 0x01]) + Data(count: 7)
        let last = Data("OggS".utf8) + Data([0, 4]) + Data([0x38, 0x78, 0x01, 0, 0, 0, 0, 0]) + Data(count: 12) + Data([1, 4, 1, 2, 3, 4])
        XCTAssertEqual(try XCTUnwrap(audioDuration(data: opus + last)), 2, accuracy: 0.001)

        // Nothing to go on is no answer, and no bytes make it fall.
        XCTAssertNil(audioDuration(data: Data()))
        XCTAssertNil(audioDuration(data: Data("plain text that is not sound at all".utf8)))
        XCTAssertNil(audioDuration(file: Fixture.audio.appendingPathComponent("missing.flac")))
        for data in [wav, aiff, mp3, Data(counted), opus + last, m4a()] {
            for cut in stride(from: 0, to: min(data.count, 2000), by: 13) { _ = audioDuration(data: data.prefix(cut)) }
            var bent = [UInt8](data)
            for index in stride(from: 0, to: min(bent.count, 400), by: 3) {
                let was = bent[index]
                bent[index] = 0xFF
                _ = audioDuration(data: Data(bent))
                bent[index] = was
            }
        }
    }
}
