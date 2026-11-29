import XCTest
@testable import OnePodCore

final class LibraryStoreTests: XCTestCase {
    func testImportsRealMP3AndFLACAndKeepsBytesAcrossRestart() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let report = try store.import([
            source("Rips/glass.mp3", file: "glass.mp3", modified: 1000),
            source("Rips/orbit.flac", file: "orbit.flac", modified: 2000),
        ])
        XCTAssertEqual(report.added.count, 2)
        XCTAssertEqual(importNotice(report), "2 added")
        let tracks = try store.ownedTracks()
        XCTAssertEqual(Set(tracks.map(\.format)), [.mp3, .flac])
        XCTAssertEqual(tracks.map(\.title).sorted(), ["glass", "orbit"])
        XCTAssertTrue(tracks.allSatisfy { $0.collection == .owned && $0.available })
        XCTAssertFalse(tracks.contains { DemoCatalog.records.map(\.id).contains($0.id.rawValue) })
        for track in tracks {
            let stored = try Data(contentsOf: store.fileURL(for: track.id))
            let originalName = track.format == .mp3 ? "glass.mp3" : "orbit.flac"
            let original = try Data(contentsOf: Fixture.audio.appendingPathComponent(originalName))
            XCTAssertEqual(stored, original)
        }
        let ids = Set(tracks.map(\.id))
        try store.saveCheckpoint(PlaybackCheckpoint(collection: .owned, trackID: tracks[0].id, position: 4.5, wasPlaying: true))
        store.close()
        let reopened = try LibraryStore(root: root)
        XCTAssertEqual(Set(try reopened.ownedTracks().map(\.id)), ids)
        let checkpoint = try reopened.loadCheckpoint()
        XCTAssertEqual(checkpoint?.trackID, tracks[0].id)
        XCTAssertEqual(checkpoint?.position, 4.5)
        XCTAssertEqual(checkpoint?.wasPlaying, true)
        XCTAssertEqual(try reopened.loadCollection(), .owned)
        let demo = DemoCatalog.tracks(audioDirectory: Fixture.audio)
        XCTAssertEqual(demo.map(\.id.rawValue), ["orbit", "glass", "drift"])
        XCTAssertTrue(demo.allSatisfy { $0.collection == .demo && $0.available })
    }

    func testDuplicateImportReportsTheSameID() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("glass.mp3", file: "glass.mp3", modified: 50)
        let first = try store.import([file])
        let second = try store.import([file])
        XCTAssertEqual(first.added, second.duplicates)
        XCTAssertEqual(try store.ownedTracks().count, 1)
        let renamedTime = ImportSource(relativePath: "glass.mp3", modifiedAtMillis: 99, fileURL: file.fileURL)
        let third = try store.import([renamedTime])
        XCTAssertEqual(third.added.count, 1)
        XCTAssertEqual(try store.ownedTracks().count, 2)
        XCTAssertNotEqual(third.added[0], first.added[0])
    }

    func testInterruptedImportRecoversOrDisappears() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("orbit.flac", file: "orbit.flac", modified: 7)
        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterPartial)) { error in
            XCTAssertEqual(error as? LibraryError, .interrupted)
        }
        try store.recover()
        XCTAssertEqual(try store.ownedTracks().count, 0)
        let incoming = try FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent("incoming").path)
        XCTAssertTrue(incoming.isEmpty)

        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterInsert)) { error in
            XCTAssertEqual(error as? LibraryError, .interrupted)
        }
        try store.recover()
        let tracks = try store.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertTrue(tracks[0].available)
        let stored = try Data(contentsOf: store.fileURL(for: tracks[0].id))
        XCTAssertEqual(stored, try Data(contentsOf: file.fileURL))
        try store.recover()
        XCTAssertEqual(try store.ownedTracks().map(\.id), tracks.map(\.id))

        let again = try store.import([file])
        XCTAssertEqual(again.duplicates, [tracks[0].id])
    }

    func testPromoteCrashStillFinishesOnRecover() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("glass.mp3", file: "glass.mp3", modified: 8)
        XCTAssertThrowsError(try store.importSources([file], crashAt: .afterPromote))
        try store.recover()
        let tracks = try store.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: tracks[0].id)), try Data(contentsOf: file.fileURL))
    }

    func testStorageFullKeepsTheCommittedFileAndNamesTheFailure() throws {
        let root = try Fixture.makeRoot()
        let staging = FailAfter(base: POSIXFileStaging(root: root), failAt: 2)
        let store = try LibraryStore(root: root, files: staging, mintID: LibraryStoreTests.mint)
        let report = try store.import([
            source("glass.mp3", file: "glass.mp3", modified: 1),
            source("orbit.flac", file: "orbit.flac", modified: 2),
        ])
        XCTAssertEqual(report.added.count, 1)
        XCTAssertEqual(report.failures.map(\.filename), ["orbit.flac"])
        XCTAssertEqual(report.failures.map(\.reason), [.noSpace])
        XCTAssertTrue(importNotice(report).contains("storage full for orbit.flac"))
        let tracks = try store.ownedTracks()
        XCTAssertEqual(tracks.count, 1)
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: tracks[0].id)).count, 277985)
    }

    func testMissingOwnedFileKeepsTheIDButIsNotPlayable() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let file = source("glass.mp3", file: "glass.mp3", modified: 3)
        let id = try XCTUnwrap(store.import([file]).added.first)
        let url = try store.fileURL(for: id)
        try FileManager.default.removeItem(at: url)
        store.close()
        let reopened = try LibraryStore(root: root)
        let track = try XCTUnwrap(reopened.ownedTracks().first)
        XCTAssertEqual(track.id, id)
        XCTAssertFalse(track.available)
        XCTAssertThrowsError(try reopened.fileURL(for: id))
    }

    func testUnsupportedFileAndFolderListing() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let text = root.appendingPathComponent("notes.txt")
        try Data("nope".utf8).write(to: text)
        let report = try store.import([ImportSource(relativePath: "notes.txt", modifiedAtMillis: 1, fileURL: text)])
        XCTAssertEqual(report.failures.map(\.reason), [.unsupportedType])
        XCTAssertTrue(try store.ownedTracks().isEmpty)

        let folder = root.appendingPathComponent("Album", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data(contentsOf: Fixture.audio.appendingPathComponent("glass.mp3")).write(to: folder.appendingPathComponent("glass.mp3"))
        try Data("x".utf8).write(to: folder.appendingPathComponent(".hidden.mp3"))
        let link = folder.appendingPathComponent("linked.mp3")
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: folder.appendingPathComponent("glass.mp3"))
        let nested = folder.appendingPathComponent("nested", isDirectory: true)
        try FileManager.default.createDirectory(at: nested, withIntermediateDirectories: true)
        try Data(contentsOf: Fixture.audio.appendingPathComponent("orbit.flac")).write(to: nested.appendingPathComponent("orbit.flac"))
        let listed = audioFiles(in: folder).map { libraryRelativePath(root: folder, file: $0) }
        XCTAssertEqual(listed, ["Album/glass.mp3", "Album/nested/orbit.flac"])

        let staged = try stageCopy(of: folder.appendingPathComponent("glass.mp3"), into: root.appendingPathComponent("tmp"))
        XCTAssertEqual(try Data(contentsOf: staged), try Data(contentsOf: folder.appendingPathComponent("glass.mp3")))
        XCTAssertTrue(FileManager.default.fileExists(atPath: folder.appendingPathComponent("glass.mp3").path))
    }

    func testWebStorageKeysStayPut() throws {
        let source = try String(contentsOf: Fixture.root.appendingPathComponent("Source/player.js"))
        XCTAssertTrue(source.contains("indexedDB.open('newp3-files'"))
        XCTAssertTrue(source.contains("localStorage.getItem('newp3.'"))
        let project = try String(contentsOf: Fixture.root.appendingPathComponent("iOS/1Pod.xcodeproj/project.pbxproj"))
        XCTAssertTrue(project.contains("org.newp3.player"))
        let ios = Fixture.root.appendingPathComponent("iOS/1Pod")
        guard let enumerator = FileManager.default.enumerator(at: ios, includingPropertiesForKeys: nil) else {
            return XCTFail("missing iOS sources")
        }
        for case let url as URL in enumerator where url.pathExtension == "swift" {
            let text = try String(contentsOf: url)
            XCTAssertFalse(text.contains("WKWebView"), url.lastPathComponent)
            XCTAssertFalse(text.contains("import WebKit"), url.lastPathComponent)
        }
    }

    private static func mint() -> TrackID {
        TrackID(rawValue: "id-\(UUID().uuidString.lowercased())")!
    }
}

private func source(_ path: String, file: String, modified: Int64) -> ImportSource {
    ImportSource(
        relativePath: path,
        modifiedAtMillis: modified,
        fileURL: Fixture.audio.appendingPathComponent(file)
    )
}

private final class FailAfter: FileStaging {
    let base: POSIXFileStaging
    let failAt: Int
    private var writes = 0

    init(base: POSIXFileStaging, failAt: Int) {
        self.base = base
        self.failAt = failAt
    }

    func writePartial(from source: URL, name: String) throws -> Int64 {
        writes += 1
        if writes == failAt { throw POSIXError(.ENOSPC) }
        return try base.writePartial(from: source, name: name)
    }

    func promotePartial(name: String, to finalName: String) throws {
        try base.promotePartial(name: name, to: finalName)
    }

    func remove(_ relative: String) throws { try base.remove(relative) }
    func exists(_ relative: String) -> Bool { base.exists(relative) }
    func byteCount(_ relative: String) -> Int64? { base.byteCount(relative) }
}
