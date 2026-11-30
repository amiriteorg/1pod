import Foundation
import XCTest
@testable import OnePodCore

final class MusicServerTests: XCTestCase {
    private let account = ServerAccount(server: URL(string: "https://music.example.org/nd")!, user: "ana", token: "26719a1196d2a940705a59634eb18eab", salt: "c19b2d")

    func testOnlyAnHTTPSAddressIsAccepted() {
        XCTAssertEqual(musicServerURL("music.example.org")?.absoluteString, "https://music.example.org")
        XCTAssertEqual(musicServerURL("  https://music.example.org:4533/  ")?.absoluteString, "https://music.example.org:4533")
        // Pasted from the address bar of the server's own player.
        XCTAssertEqual(musicServerURL("https://music.example.org/app/#/album")?.absoluteString, "https://music.example.org")
        XCTAssertEqual(musicServerURL("https://home.example.org/navidrome/app/")?.absoluteString, "https://home.example.org/navidrome")
        XCTAssertEqual(musicServerURL("https://ana:secret@music.example.org/rest")?.absoluteString, "https://music.example.org")
        // The token rides on every request, so it is not sent in the clear.
        XCTAssertNil(musicServerURL("http://music.example.org"))
        XCTAssertNil(musicServerURL("http://192.168.1.20:4533"))
        XCTAssertNil(musicServerURL("ftp://music.example.org"))
        XCTAssertNil(musicServerURL("   "))
        XCTAssertNil(musicServerURL("https://"))
    }

    func testThePasswordIsTurnedIntoATokenAndNotKept() throws {
        // The example from the API's own documentation: password "sesame", salt "c19b2d".
        let made = try XCTUnwrap(ServerAccount(server: account.server, user: " ana ", password: "sesame", salt: "c19b2d"))
        XCTAssertEqual(made.token, "26719a1196d2a940705a59634eb18eab")
        XCTAssertEqual(made.user, "ana")
        let stored = String(decoding: try JSONEncoder().encode(made), as: UTF8.self)
        XCTAssertFalse(stored.contains("sesame"))
        XCTAssertEqual(try JSONDecoder().decode(ServerAccount.self, from: Data(stored.utf8)), made)
        XCTAssertNil(ServerAccount(server: account.server, user: "ana", password: "", salt: "c19b2d"))
        XCTAssertNil(ServerAccount(server: account.server, user: "  ", password: "sesame", salt: "c19b2d"))
        XCTAssertNil(ServerAccount(server: account.server, user: "ana", password: "sesame", salt: "x"))
        XCTAssertNil(ServerAccount(server: account.server, user: "ana", password: "sesame", salt: "c19b2d&u=admin"))
    }

    func testEveryRequestGoesToThatServerWithTheAccountOnIt() throws {
        let url = try XCTUnwrap(serverRequestURL(account, "getAlbum", [("id", "al-1 & 2+3")]))
        XCTAssertEqual(url.scheme, "https")
        XCTAssertEqual(url.host, "music.example.org")
        XCTAssertEqual(url.path, "/nd/rest/getAlbum.view")
        let items = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        let query = Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
        XCTAssertEqual(query, ["u": "ana", "t": account.token, "s": "c19b2d", "v": "1.16.1", "c": "1Pod", "f": "json", "id": "al-1 & 2+3"])
        // What is in an id cannot add a parameter of its own or turn into a space.
        XCTAssertTrue(url.absoluteString.contains("id=al-1%20%26%202%2B3"))
        // A view's name is a plain word. Anything else is not asked for.
        XCTAssertNil(serverRequestURL(account, "../admin"))
        XCTAssertNil(serverRequestURL(account, ""))

        let song = ServerSong(id: "s9", title: "T", artist: "A", album: "B", albumArtist: "", track: 1, disc: 1, seconds: 10, suffix: "flac", byteLength: 5, cover: "al-1")
        let stream = try XCTUnwrap(serverSongURL(account, song: song))
        XCTAssertEqual(stream.path, "/nd/rest/stream.view")
        XCTAssertTrue(stream.absoluteString.contains("id=s9"))
        XCTAssertTrue(stream.absoluteString.contains("format=raw"), "the file as it is, not a re-encoded copy")
        XCTAssertFalse(stream.absoluteString.contains("f=json"))
        let cover = try XCTUnwrap(serverCoverURL(account, cover: "al-1", size: 9000))
        XCTAssertEqual(cover.path, "/nd/rest/getCoverArt.view")
        XCTAssertTrue(cover.absoluteString.contains("size=1500"))
        XCTAssertNil(serverCoverURL(account, cover: ""))
    }

    func testSignInAnswersAreTold() {
        XCTAssertNil(parseServerPing(Data(#"{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome"}}"#.utf8)))
        XCTAssertEqual(parseServerPing(Data(#"{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"#.utf8)), .wrongPassword)
        XCTAssertEqual(parseServerPing(Data(#"{"subsonic-response":{"status":"failed","error":{"code":41,"message":"Token authentication not supported for LDAP users"}}}"#.utf8)), .notAllowed("Token authentication not supported for LDAP users"))
        XCTAssertEqual(parseServerPing(Data(#"{"subsonic-response":{"status":"failed","error":{"code":0,"message":"A generic error"}}}"#.utf8)), .other("A generic error"))
        // A web page, a different service, or nothing at all is not this kind of server.
        XCTAssertEqual(parseServerPing(Data("<html>Welcome to nginx</html>".utf8)), .notThisKindOfServer)
        XCTAssertEqual(parseServerPing(Data(#"{"ocs":{"meta":{"status":"ok"}}}"#.utf8)), .notThisKindOfServer)
        XCTAssertEqual(parseServerPing(Data()), .notThisKindOfServer)
    }

    func testArtistsAlbumsAndSongsAreReadInOrder() throws {
        let artists = Data(#"""
        {"subsonic-response":{"status":"ok","artists":{"ignoredArticles":"The","index":[
          {"name":"A","artist":[{"id":"ar-1","name":"Alicia Keys","albumCount":2,"coverArt":"ar-1"}]},
          {"name":"T","artist":[{"id":7,"name":"Tears for Fears","albumCount":"3"},{"id":"","name":"Nobody"},{"id":"ar-9"}]}
        ]}}}
        """#.utf8)
        XCTAssertEqual(try parseServerArtists(artists).get(), [
            ServerArtist(id: "ar-1", name: "Alicia Keys", albumCount: 2),
            ServerArtist(id: "7", name: "Tears for Fears", albumCount: 3),
            ServerArtist(id: "ar-9", name: "Unknown artist", albumCount: 0),
        ])
        XCTAssertEqual(try parseServerArtists(Data(#"{"subsonic-response":{"status":"ok","artists":{}}}"#.utf8)).get(), [])

        let artist = Data(#"""
        {"subsonic-response":{"status":"ok","artist":{"id":"ar-2","name":"Tears for Fears","album":[
          {"id":"al-3","name":"The Seeds of Love","artist":"Tears for Fears","year":1989,"songCount":8,"coverArt":"al-3"},
          {"id":"al-1","name":"The Hurting","artist":"Tears for Fears","year":1983,"songCount":10},
          {"id":"al-0","name":"Undated","artist":"Tears for Fears","songCount":1},
          {"id":"al-2","name":"Songs from the Big Chair","artist":"Tears for Fears","year":1985,"songCount":8}
        ]}}}
        """#.utf8)
        let albums = try parseServerArtist(artist).get()
        XCTAssertEqual(albums.map(\.name), ["The Hurting", "Songs from the Big Chair", "The Seeds of Love", "Undated"])
        XCTAssertEqual(albums[2].cover, "al-3")
        XCTAssertNil(albums[0].cover)
        XCTAssertNil(albums[3].year)

        let list = Data(#"{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"al-5","name":"ALICIA","artist":"Alicia Keys","year":2020,"songCount":15}]}}}"#.utf8)
        XCTAssertEqual(try parseServerAlbums(list).get().map(\.name), ["ALICIA"])
        XCTAssertEqual(try parseServerAlbums(Data(#"{"subsonic-response":{"status":"ok","albumList2":{}}}"#.utf8)).get(), [])

        let album = Data(#"""
        {"subsonic-response":{"status":"ok","album":{"id":"al-2","name":"Songs from the Big Chair","artist":"Tears for Fears","song":[
          {"id":"s-3","title":"Everybody Wants to Rule the World","artist":"Tears for Fears","album":"Songs from the Big Chair","track":3,"discNumber":1,"duration":251,"suffix":"FLAC","size":31457280,"coverArt":"al-2"},
          {"id":"s-b1","title":"Bonus","artist":"Tears for Fears","album":"Songs from the Big Chair","track":1,"discNumber":2,"duration":"200","suffix":"mp3","size":"5000000"},
          {"id":"s-1","title":" Shout ","artist":"Tears for Fears","album":"Songs from the Big Chair","track":1,"duration":393,"suffix":"flac","size":49000000},
          {"id":"d-1","title":"A folder","isDir":true},
          {"id":"s-x"}
        ]}}}
        """#.utf8)
        let songs = try parseServerAlbum(album).get()
        XCTAssertEqual(songs.map(\.id), ["s-x", "s-1", "s-3", "s-b1"])
        XCTAssertEqual(songs[1].title, "Shout")
        XCTAssertEqual(songs[2].seconds, 251)
        XCTAssertEqual(songs[2].format, .flac)
        XCTAssertEqual(songs[2].byteLength, 31_457_280)
        XCTAssertEqual(songs[3].disc, 2)
        XCTAssertEqual(songs[3].byteLength, 5_000_000)
        XCTAssertEqual(songs[0].title, "Untitled")
        XCTAssertEqual(songs[0].format, .mp3)

        let lists = Data(#"{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":"pl-1","name":"Road trip","songCount":12},{"id":"pl-2"}]}}}"#.utf8)
        XCTAssertEqual(try parseServerPlaylists(lists).get(), [ServerPlaylist(id: "pl-1", name: "Road trip", songCount: 12), ServerPlaylist(id: "pl-2", name: "Untitled", songCount: 0)])
        let one = Data(#"{"subsonic-response":{"status":"ok","playlist":{"id":"pl-1","name":"Road trip","entry":[{"id":"s-9","title":"Second","track":2},{"id":"s-8","title":"First","track":9}]}}}"#.utf8)
        XCTAssertEqual(try parseServerPlaylist(one).get().map(\.title), ["Second", "First"], "a playlist keeps its own order")

        // A refusal, or something else entirely, is a failure and not an empty list.
        let refused = Data(#"{"subsonic-response":{"status":"failed","error":{"code":70,"message":"not found"}}}"#.utf8)
        XCTAssertThrowsError(try parseServerAlbum(refused).get()) { XCTAssertEqual($0 as? ServerFailure, .notFound) }
        XCTAssertThrowsError(try parseServerArtists(Data("oops".utf8)).get()) { XCTAssertEqual($0 as? ServerFailure, .notThisKindOfServer) }
        XCTAssertThrowsError(try parseServerAlbum(Data(#"{"subsonic-response":{"status":"ok"}}"#.utf8)).get())
    }

    func testASongFromTheServerBecomesATrackAndAFiledPath() throws {
        let song = ServerSong(id: "s/../3", title: "Shout: 12\" Version / Edit", artist: "Tears for Fears", album: "..", albumArtist: "", track: 3, disc: 2, seconds: 393, suffix: "flac", byteLength: 49, cover: nil)
        let track = try XCTUnwrap(serverTrack(song))
        XCTAssertTrue(track.id.rawValue.hasPrefix("server-"))
        XCTAssertFalse(track.id.rawValue.contains("/"))
        XCTAssertEqual(track.title, "Shout: 12\" Version / Edit")
        XCTAssertEqual(track.format, .flac)
        XCTAssertEqual(track.collection, .owned)
        // Nothing the server names can climb out of a folder or make one.
        let path = serverLibraryPath(song)
        XCTAssertEqual(path, "Tears for Fears/Untitled/2-03 Shout- 12\" Version - Edit.flac")
        XCTAssertEqual(path.split(separator: "/").count, 3)
        XCTAssertFalse(path.split(separator: "/").contains { $0 == ".." || $0 == "." })
        let odd = ServerSong(id: "9", title: "", artist: "", album: " ", albumArtist: "Various Artists", track: 0, disc: 1, seconds: 0, suffix: "../sh", byteLength: 0, cover: nil)
        XCTAssertEqual(serverLibraryPath(odd), "Various Artists/Untitled/Untitled.sh")
        XCTAssertEqual(serverTrack(odd)?.folder, "Various Artists/Untitled")
        // The same song is the same track every time, and two songs are two tracks.
        XCTAssertEqual(serverTrackID(song), serverTrackID(song))
        XCTAssertNotEqual(serverTrackID(song), serverTrackID(odd))
        let tags = serverTags(song)
        XCTAssertEqual(tags.title, song.title)
        XCTAssertEqual(tags.trackNumber, 3)
        XCTAssertEqual(tags.disc, 2)
        XCTAssertNil(tags.albumArtist)
        XCTAssertNil(serverTags(odd).trackNumber)
    }

    func testTheServerHasItsOwnPagesAndAHomeRowOnceSignedIn() {
        let track = sampleTrack(id: "a")
        func home(_ settings: PlayerSettings) -> [String] {
            menuRows(page: .home(index: 0), tracks: [track], collection: .owned, settings: settings).map(\.title)
        }
        XCTAssertFalse(home(PlayerSettings()).contains("Music server"))
        XCTAssertEqual(Array(home(PlayerSettings(server: true)).prefix(7)), ["Now Playing", "Album Shelf", "Artists", "Songs", "Folders", "Music server", "Import music"])

        var state = NavigationState(surface: .player, page: .importMusic(index: 3), collection: .owned, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .server(.root, index: 0))
        XCTAssertEqual(state.page.title, "Music server")
        let album = ServerPlace(kind: .album, id: "al-2", title: "Songs from the Big Chair")
        XCTAssertEqual(Page.server(album, index: 4).title, "Songs from the Big Chair")
        XCTAssertEqual(Page.server(album, index: 4).index, 4)
        XCTAssertEqual(Page.server(album, index: 4).replacingIndex(1), .server(album, index: 1))
        XCTAssertEqual(album.key, "album/al-2")
        XCTAssertEqual(reduce(state, .menu, tracks: [track]).state.page, .importMusic(index: 3))
        // The setting survives being saved, and an older save without it reads as signed out.
        let saved = try? JSONEncoder().encode(PlayerSettings(server: true))
        XCTAssertEqual(saved.flatMap { try? JSONDecoder().decode(PlayerSettings.self, from: $0) }?.server, true)
        XCTAssertEqual((try? JSONDecoder().decode(PlayerSettings.self, from: Data("{}".utf8)))?.server, false)
    }
}
