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
        XCTAssertEqual(offRows[4].title, "iTunes library")
        XCTAssertEqual(offRows[4].hint, "›")
        XCTAssertEqual(offRows[4].action, .openMediaLibrary)

        let onRows = menuRows(page: .importMusic(index: 0), tracks: [track], collection: .owned, settings: PlayerSettings(mediaLibrary: true))
        XCTAssertEqual(onRows[4].hint, "On")

        let cloudRows = menuRows(page: .importMusic(index: 0), tracks: [track], collection: .owned, settings: PlayerSettings(mediaLibrary: true, appleMusicCloud: true))
        XCTAssertEqual(cloudRows[4].hint, "Cloud")

        var state = NavigationState(surface: .player, page: .importMusic(index: 4), collection: .owned, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .mediaLibrary(index: 0))
        XCTAssertEqual(state.page.title, "iTunes library")
        XCTAssertEqual(Page.mediaLibrary(index: 3).replacingIndex(1), .mediaLibrary(index: 1))
        XCTAssertEqual(reduce(state, .menu, tracks: [track]).state.page, .importMusic(index: 4))

        let ref = MediaLibraryPlaylistRef(id: "1f4", title: "Favorites")
        let page = Page.mediaPlaylist(ref, index: 2)
        XCTAssertEqual(page.title, "Favorites")
        XCTAssertEqual(page.index, 2)
        XCTAssertEqual(page.replacingIndex(0), .mediaPlaylist(ref, index: 0))
        let encodedPage = try JSONEncoder().encode(page)
        XCTAssertEqual(try JSONDecoder().decode(Page.self, from: encodedPage), page)

        // Settings persist and older saves without them keep safe defaults.
        let saved = try JSONEncoder().encode(PlayerSettings(mediaLibrary: true, appleMusicCloud: true, audiobookSpeed: .x1_5))
        let reloaded = try JSONDecoder().decode(PlayerSettings.self, from: saved)
        XCTAssertEqual(reloaded.mediaLibrary, true)
        XCTAssertEqual(reloaded.appleMusicCloud, true)
        XCTAssertEqual(reloaded.audiobookSpeed, .x1_5)

        let legacy = try JSONDecoder().decode(PlayerSettings.self, from: Data("{}".utf8))
        XCTAssertEqual(legacy.mediaLibrary, false)
        XCTAssertEqual(legacy.appleMusicCloud, false)
        XCTAssertEqual(legacy.audiobookSpeed, .x1_0)
    }

    func testOptInCloudAndAppleMusicPlaybackAndAudiobooks() throws {
        let localSong = MediaLibraryItem(
            persistentID: 10,
            title: "Downloaded",
            artist: "Artist",
            album: "Album",
            duration: 200,
            assetURL: URL(string: "ipod-library://item/item.m4a?id=10"),
            dateAddedMillis: 1_000
        )
        let cloudSong = MediaLibraryItem(
            persistentID: 20,
            title: "In iCloud",
            artist: "Artist",
            album: "Album",
            duration: 180,
            assetURL: nil,
            isCloudItem: true,
            dateAddedMillis: 2_000
        )
        let drmSong = MediaLibraryItem(
            persistentID: 30,
            title: "Apple Music Track",
            artist: "Artist",
            album: "Album",
            duration: 240,
            assetURL: URL(string: "ipod-library://item/item.m4p?id=30"),
            hasProtectedAsset: true,
            dateAddedMillis: 3_000
        )
        let localBook = MediaLibraryItem(
            persistentID: 40,
            title: "Local Chaptered Book",
            artist: "Author",
            album: "Local Chaptered Book",
            duration: 7200,
            assetURL: URL(string: "ipod-library://item/item.m4b?id=40"),
            isMusic: false,
            isAudiobook: true,
            dateAddedMillis: 4_000
        )
        let cloudBook = MediaLibraryItem(
            persistentID: 50,
            title: "Cloud Book",
            artist: "Author",
            album: "Cloud Book",
            duration: 5400,
            assetURL: nil,
            isCloudItem: true,
            isMusic: false,
            isAudiobook: true,
            dateAddedMillis: 5_000
        )

        let playlists = [
            MediaLibraryPlaylistInput(persistentID: 900, name: "Mixed", itemPersistentIDs: [10, 20, 30]),
        ]

        // Default offline mode skips cloud & DRM songs and cloud audiobooks, keeping only local DRM-free items.
        let offline = buildMediaLibraryCatalog(
            items: [localSong, cloudSong, drmSong, localBook, cloudBook],
            playlists: playlists,
            includeCloudAndProtected: false
        )
        XCTAssertEqual(offline.tracks.map(\.title), ["Downloaded"])
        XCTAssertEqual(offline.audiobooks.map(\.title), ["Local Chaptered Book"])
        XCTAssertEqual(offline.audiobooks.first?.id.isMediaAudiobook, true)
        XCTAssertEqual(offline.audiobooks.first?.isAudiobook, true)
        XCTAssertEqual(offline.cloudIncluded, 0)
        XCTAssertEqual(offline.undownloadedCount, 2)
        XCTAssertEqual(offline.skippedCloud, 2)
        XCTAssertEqual(offline.skippedProtected, 1)
        XCTAssertEqual(offline.playlists.first?.trackIDs.count, 1)

        // Opt-in Cloud & Apple Music includes undownloaded iCloud and Apple Music / DRM items.
        let cloud = buildMediaLibraryCatalog(
            items: [localSong, cloudSong, drmSong, localBook, cloudBook],
            playlists: playlists,
            includeCloudAndProtected: true
        )
        XCTAssertEqual(cloud.tracks.map(\.title), ["Downloaded", "In iCloud", "Apple Music Track"])
        XCTAssertEqual(cloud.audiobooks.map(\.title), ["Local Chaptered Book", "Cloud Book"])
        XCTAssertEqual(cloud.cloudIncluded, 3)
        XCTAssertEqual(cloud.undownloadedCount, 2)
        XCTAssertEqual(cloud.skippedCloud, 0)
        XCTAssertEqual(cloud.skippedProtected, 0)
        XCTAssertEqual(cloud.playlists.first?.trackIDs.count, 3)

        let cloudTrack = cloud.tracks[1]
        XCTAssertTrue(cloudTrack.id.isFromAppleMusic)
        XCTAssertTrue(cloudTrack.id.isFromMediaLibrary)
        XCTAssertFalse(cloudTrack.id.isFromLocalMediaLibrary)
        XCTAssertEqual(mediaLibraryPersistentID(for: cloudTrack.id), 20)
        let cloudURL = try XCTUnwrap(cloud.urls[cloudTrack.id])
        XCTAssertEqual(cloudURL.absoluteString, "apple-music://item/14")
        XCTAssertEqual(appleMusicPersistentID(from: cloudURL), 20)

        let cloudBookTrack = cloud.audiobooks[1]
        XCTAssertTrue(cloudBookTrack.id.isFromAppleMusic)
        XCTAssertTrue(cloudBookTrack.id.isMediaAudiobook)
        XCTAssertTrue(cloudBookTrack.isAudiobook)
        XCTAssertEqual(mediaLibraryPersistentID(for: cloudBookTrack.id), 50)

        // PlaybackController permits apple-music:// only for apple- IDs and refuses HTTPS for them.
        let engine = ManualEngine()
        engine.duration = 180
        let controller = PlaybackController(engine: engine)
        try controller.play(cloudTrack, url: cloudURL, collection: .owned)
        XCTAssertEqual(engine.loadedURL, cloudURL)
        XCTAssertTrue(engine.isPlaying)

        XCTAssertThrowsError(try controller.play(cloudTrack, url: URL(string: "https://example.org/song.m4a")!, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }
        XCTAssertThrowsError(try controller.play(cloud.tracks[0], url: cloudURL, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }
        XCTAssertThrowsError(try controller.play(sampleTrack(id: "uuid-local"), url: cloudURL, collection: .owned)) { error in
            XCTAssertEqual(error as? PlaybackRefusal, .notLocal)
        }

        // syncExternalTrack updates controller state when MPMusicPlayerController advances natively.
        controller.syncExternalTrack(cloud.tracks[2], collection: .owned)
        XCTAssertEqual(controller.track?.id, cloud.tracks[2].id)
        XCTAssertEqual(controller.checkpoint?.trackID, cloud.tracks[2].id)
    }

    func testStatusNoticesCoverEveryScanOutcome() {
        let track = sampleTrack(id: "itunes-1", title: "One")
        let book = sampleTrack(id: "itunes-book-1", title: "Book")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track])), "1 song from iTunes library")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track, sampleTrack(id: "itunes-2")])), "2 songs from iTunes library")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], audiobooks: [book])), "1 song, 1 audiobook from iTunes library")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], skippedCloud: 3)), "1 song from iTunes library · 3 not downloaded")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], skippedProtected: 4)), "1 song from iTunes library · 4 copy-protected skipped")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], skippedCloud: 2, skippedProtected: 3)), "1 song from iTunes library · 5 cloud or protected skipped")
        XCTAssertEqual(mediaLibraryNotice(MediaLibraryScan(tracks: [track], cloudIncluded: 1), cloudEnabled: true), "1 song from iTunes library · 1 cloud/Apple Music")
        XCTAssertTrue(mediaLibraryNotice(MediaLibraryScan(skippedCloud: 5)).contains("Cloud & Apple Music"))
        XCTAssertTrue(mediaLibraryNotice(MediaLibraryScan(skippedProtected: 5)).contains("Cloud & Apple Music"))
        XCTAssertTrue(mediaLibraryNotice(MediaLibraryScan(skippedCloud: 2, skippedProtected: 3)).contains("Cloud & Apple Music"))
        XCTAssertEqual(mediaLibraryNotice(.empty), "No songs in this iPhone's iTunes library.")
    }
}
