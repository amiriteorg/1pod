import XCTest
@testable import OnePodCore

final class MediaLibraryTests: XCTestCase {
    func testCatalogKeepsOnlyOwnedDownloadedDRMFreeMusicAndCountsSkipped() throws {
        let owned1 = MediaLibraryItem(
            persistentID: 0x0123_4567_89AB_CDEF,
            title: "  Shout  ",
            artist: "Tears for Fears",
            album: "Songs from the Big Chair",
            albumArtist: "Tears for Fears",
            disc: 1,
            trackNumber: 1,
            duration: 393.5,
            assetURL: URL(string: "ipod-library://item/item.m4a?id=81985529216486895"),
            dateAddedMillis: 2_000
        )
        let owned2 = MediaLibraryItem(
            persistentID: 42,
            title: "Everybody Wants to Rule the World",
            artist: "Tears for Fears",
            album: "Songs from the Big Chair",
            disc: 0,
            trackNumber: 3,
            duration: 251,
            assetURL: URL(string: "ipod-library://item/item.mp3?id=42"),
            dateAddedMillis: 1_000
        )
        let duplicateOfOwned2 = MediaLibraryItem(
            persistentID: 42,
            title: "Duplicate",
            assetURL: URL(string: "ipod-library://item/item.mp3?id=42"),
            dateAddedMillis: 3_000
        )
        let cloudOnly = MediaLibraryItem(
            persistentID: 100,
            title: "Not Downloaded",
            artist: "Artist",
            album: "Album",
            assetURL: nil,
            isCloudItem: true
        )
        // Even if iOS hands back an assetURL for a FairPlay-protected Apple Music download,
        // hasProtectedAsset must keep it out of 1Pod.
        let appleMusicDRM = MediaLibraryItem(
            persistentID: 101,
            title: "Subscription Track",
            artist: "Artist",
            album: "Album",
            assetURL: URL(string: "ipod-library://item/item.m4p?id=101"),
            hasProtectedAsset: true
        )
        let networkAsset = MediaLibraryItem(
            persistentID: 102,
            title: "Remote URL",
            assetURL: URL(string: "https://example.org/song.m4a")
        )
        let missingURL = MediaLibraryItem(
            persistentID: 103,
            title: "Missing Asset",
            assetURL: nil
        )
        let podcast = MediaLibraryItem(
            persistentID: 200,
            title: "Podcast Episode",
            assetURL: URL(string: "ipod-library://item/item.mp3?id=200"),
            isMusic: false
        )

        let scan = buildMediaLibraryCatalog(items: [
            owned1, owned2, duplicateOfOwned2, cloudOnly, appleMusicDRM, networkAsset, missingURL, podcast,
        ])

        // Oldest-first by dateAddedMillis so Recently Added lists newest additions at the top.
        XCTAssertEqual(scan.tracks.map(\.title), ["Everybody Wants to Rule the World", "Shout"])
        XCTAssertEqual(scan.tracks.map(\.format), [.mp3, .m4a])
        XCTAssertEqual(scan.tracks.map(\.disc), [1, 1])
        XCTAssertEqual(scan.tracks.map(\.folder), ["iTunes library", "iTunes library"])
        XCTAssertEqual(scan.tracks.map(\.collection), [.owned, .owned])
        XCTAssertTrue(scan.tracks.allSatisfy(\.id.isFromMediaLibrary))
        XCTAssertEqual(scan.skippedCloud, 1)
        XCTAssertEqual(scan.skippedProtected, 1)
        XCTAssertEqual(scan.skippedUnavailable, 2)
        XCTAssertEqual(scan.skippedTotal, 4)

        let shoutID = try XCTUnwrap(mediaLibraryTrackID(persistentID: 0x0123_4567_89AB_CDEF))
        XCTAssertEqual(mediaLibraryPersistentID(for: shoutID), 0x0123_4567_89AB_CDEF)
        XCTAssertEqual(scan.durations[shoutID], 393.5)
        XCTAssertEqual(scan.urls[shoutID], owned1.assetURL)
        XCTAssertNil(mediaLibraryTrackID(persistentID: 0))
        XCTAssertNil(mediaLibraryPersistentID(for: TrackID(rawValue: "orbit")!))
    }

    func testCompilationsMissingMetadataAndSmartPlaylists() {
        let comp1 = MediaLibraryItem(
            persistentID: 1,
            title: "Track One",
            artist: "Artist A",
            album: "Night Drive",
            isCompilation: true,
            trackNumber: 1,
            duration: 180,
            assetURL: URL(string: "ipod-library://item/item.m4a?id=1"),
            dateAddedMillis: 100
        )
        let comp2 = MediaLibraryItem(
            persistentID: 2,
            title: "Track Two",
            artist: "Artist B",
            album: "Night Drive",
            isCompilation: true,
            trackNumber: 2,
            duration: -5,
            assetURL: URL(string: "ipod-library://item/item.wav?id=2"),
            dateAddedMillis: 200
        )
        let bare = MediaLibraryItem(
            persistentID: 3,
            title: "   ",
            artist: nil,
            album: "",
            duration: .nan,
            assetURL: URL(string: "ipod-library://item/item.aif?id=3"),
            dateAddedMillis: 300
        )

        let scan = buildMediaLibraryCatalog(items: [comp1, comp2, bare])
        XCTAssertEqual(scan.tracks.count, 3)
        XCTAssertEqual(scan.tracks[0].albumArtist, "Various Artists")
        XCTAssertEqual(scan.tracks[1].albumArtist, "Various Artists")
        XCTAssertEqual(scan.tracks[2].title, "Untitled")
        XCTAssertEqual(scan.tracks[2].artist, "Unknown artist")
        XCTAssertEqual(scan.tracks[2].album, "Untitled")
        XCTAssertNil(scan.durations[scan.tracks[1].id])
        XCTAssertNil(scan.durations[scan.tracks[2].id])

        // Compilations stay together as a single album on Album Shelf.
        let albums = groupAlbums(scan.tracks)
        let soundtrack = albums.first { $0.title == "Night Drive" }
        XCTAssertEqual(soundtrack?.artist, "Various Artists")
        XCTAssertEqual(soundtrack?.tracks.map(\.artist), ["Artist A", "Artist B"])

        // Search and smart playlists work identically on iTunes tracks.
        let index = SongIndex(tracks: scan.tracks)
        XCTAssertEqual(index.search("night drive").count, 2)
        XCTAssertEqual(smartPlaylist(.recentlyAdded, tracks: scan.tracks, history: [:], day: 20_000).map(\.title), ["Untitled", "Track Two", "Track One"])
        XCTAssertEqual(smartPlaylist(.lossless, tracks: scan.tracks, history: [:], day: 20_000).map(\.format), [.wav, .aif])

        var history: PlayHistory = [:]
        setRating(&history, track: scan.tracks[0].id, stars: 5)
        recordPlay(&history, track: scan.tracks[0].id, atMillis: 1_000)
        XCTAssertEqual(smartPlaylist(.topRated, tracks: scan.tracks, history: history, day: 20_000).map(\.id), [scan.tracks[0].id])
        XCTAssertEqual(smartPlaylist(.unplayed, tracks: scan.tracks, history: history, day: 20_000).count, 2)
    }

    func testPlaylistsKeepOrderAndExcludeUnplayableTracks() throws {
        let a = MediaLibraryItem(persistentID: 10, title: "A", assetURL: URL(string: "ipod-library://item/item.m4a?id=10"))
        let b = MediaLibraryItem(persistentID: 20, title: "B", assetURL: URL(string: "ipod-library://item/item.mp3?id=20"))
        let drm = MediaLibraryItem(persistentID: 30, title: "DRM", assetURL: URL(string: "ipod-library://item/item.m4p?id=30"), hasProtectedAsset: true)

        let playlists = [
            MediaLibraryPlaylistInput(persistentID: 500, name: "  Road Trip ", itemPersistentIDs: [20, 30, 10, 20, 999]),
            MediaLibraryPlaylistInput(persistentID: 501, name: "Apple Music Only", itemPersistentIDs: [30]),
            MediaLibraryPlaylistInput(persistentID: 502, name: "   ", itemPersistentIDs: [10]),
            MediaLibraryPlaylistInput(persistentID: 500, name: "Duplicate ID", itemPersistentIDs: [10]),
        ]

        let scan = buildMediaLibraryCatalog(items: [a, b, drm], playlists: playlists)
        XCTAssertEqual(scan.playlists.count, 1)
        let roadTrip = try XCTUnwrap(scan.playlists.first)
        XCTAssertEqual(roadTrip.ref.title, "Road Trip")
        XCTAssertEqual(roadTrip.trackIDs, [
            try XCTUnwrap(mediaLibraryTrackID(persistentID: 20)),
            try XCTUnwrap(mediaLibraryTrackID(persistentID: 10)),
        ])
    }

    func testPlaybackControllerAllowsIPodLibraryForITunesTracksOnlyAndRefusesNetwork() throws {
        let engine = ManualEngine()
        engine.duration = 210
        let controller = PlaybackController(engine: engine)
        let item = MediaLibraryItem(
            persistentID: 77,
            title: "Owned Song",
            artist: "Artist",
            album: "Album",
            duration: 210,
            assetURL: URL(string: "ipod-library://item/item.m4a?id=77")
        )
        let track = try XCTUnwrap(mediaLibraryTrack(from: item))
        let localMediaURL = try XCTUnwrap(item.assetURL)

        try controller.play(track, url: localMediaURL, collection: .owned)
        XCTAssertEqual(engine.loadedURL, localMediaURL)
        XCTAssertTrue(engine.isPlaying)
        controller.seek(to: 45)
        XCTAssertEqual(engine.position, 45)

        // An iTunes library track must never play from the network.
        XCTAssertThrowsError(try controller.play(track, url: URL(string: "https://example.org/a.m4a")!, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }
        XCTAssertThrowsError(try controller.play(track, url: URL(string: "http://example.org/a.m4a")!, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }

        // Ordinary owned UUID tracks cannot use ipod-library:// URLs.
        let ordinary = sampleTrack(id: "uuid-1", title: "Local File")
        XCTAssertThrowsError(try controller.play(ordinary, url: localMediaURL, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }

        // Checkpoint restoration works for ipod-library:// URLs and refuses HTTPS.
        let restoredEngine = ManualEngine()
        restoredEngine.duration = 210
        let restored = PlaybackController(engine: restoredEngine)
        try restored.restore(
            PlaybackCheckpoint(collection: .owned, trackID: track.id, position: 45, wasPlaying: true),
            track: track,
            url: localMediaURL
        )
        XCTAssertEqual(restoredEngine.loadedURL, localMediaURL)
        XCTAssertEqual(restoredEngine.position, 45)
        XCTAssertFalse(restoredEngine.isPlaying)
        XCTAssertEqual(restored.checkpoint?.wasPlaying, true)

        XCTAssertThrowsError(try restored.restore(
            PlaybackCheckpoint(collection: .owned, trackID: track.id, position: 10, wasPlaying: false),
            track: track,
            url: URL(string: "https://example.org/a.m4a")!
        )) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }

        // Clearing resets playback state cleanly on disconnect.
        controller.clear()
        XCTAssertFalse(engine.isPlaying)
        XCTAssertNil(controller.track)
        XCTAssertNil(controller.collection)
        XCTAssertNil(controller.checkpoint)
    }

    func testNavigationAndSettingsForMediaLibrary() throws {
        let track = sampleTrack(id: "a")
        let offRows = menuRows(page: .importMusic(index: 0), tracks: [track], collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(offRows[2].title, "iTunes library")
        XCTAssertEqual(offRows[2].hint, "›")
        XCTAssertEqual(offRows[2].action, .openMediaLibrary)

        let onRows = menuRows(page: .importMusic(index: 0), tracks: [track], collection: .owned, settings: PlayerSettings(mediaLibrary: true))
        XCTAssertEqual(onRows[2].hint, "On")

        var state = NavigationState(surface: .player, page: .importMusic(index: 2), collection: .owned, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .mediaLibrary(index: 0))
        XCTAssertEqual(state.page.title, "iTunes library")
        XCTAssertEqual(Page.mediaLibrary(index: 3).replacingIndex(1), .mediaLibrary(index: 1))
        XCTAssertEqual(reduce(state, .menu, tracks: [track]).state.page, .importMusic(index: 2))

        let ref = MediaLibraryPlaylistRef(id: "1f4", title: "Favorites")
        let page = Page.mediaPlaylist(ref, index: 2)
        XCTAssertEqual(page.title, "Favorites")
        XCTAssertEqual(page.index, 2)
        XCTAssertEqual(page.replacingIndex(0), .mediaPlaylist(ref, index: 0))
        let encodedPage = try JSONEncoder().encode(page)
        XCTAssertEqual(try JSONDecoder().decode(Page.self, from: encodedPage), page)

        // Setting persists and older saves without it default to false.
        let saved = try JSONEncoder().encode(PlayerSettings(mediaLibrary: true))
        XCTAssertEqual(try JSONDecoder().decode(PlayerSettings.self, from: saved).mediaLibrary, true)
        XCTAssertEqual(try JSONDecoder().decode(PlayerSettings.self, from: Data("{}".utf8)).mediaLibrary, false)
    }

    func testStatusNoticesCoverEveryScanOutcome() {
        let track = sampleTrack(id: "itunes-1", title: "One")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track])), "1 song from iTunes library")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track, sampleTrack(id: "itunes-2")])), "2 songs from iTunes library")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], skippedCloud: 3)), "1 song from iTunes library · 3 not downloaded")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], skippedProtected: 4)), "1 song from iTunes library · 4 copy-protected skipped")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], skippedCloud: 2, skippedProtected: 3)), "1 song from iTunes library · 5 cloud or protected skipped")
        XCTAssertTrue(mediaLibraryNotice(MediaLibraryScan(skippedCloud: 5)).contains("Download purchases"))
        XCTAssertTrue(mediaLibraryNotice(MediaLibraryScan(skippedProtected: 5)).contains("DRM-free"))
        XCTAssertTrue(mediaLibraryNotice(MediaLibraryScan(skippedCloud: 2, skippedProtected: 3)).contains("not included"))
        XCTAssertEqual(mediaLibraryNotice(.empty), "No songs in this iPhone's iTunes library.")
    }
}
