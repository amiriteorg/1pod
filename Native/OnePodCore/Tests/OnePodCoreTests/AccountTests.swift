import Foundation
import XCTest
@testable import OnePodCore

/// Signing in to Jellyfin, Plex and Audiobookshelf, and reading what they answer. The replies are
/// cut down from ones the projects' own demo servers and a local Plex gave.
final class AccountTests: XCTestCase {
    private let server = URL(string: "https://media.example.org/jf")!

    private func query(_ request: ServerRequest?) -> [String: String] {
        let items = request.flatMap { URLComponents(url: $0.url, resolvingAgainstBaseURL: false)?.queryItems } ?? []
        return Dictionary(items.map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { first, _ in first })
    }

    func testAnAccountKeptBeforeThereWereOtherKindsIsASubsonicOne() throws {
        let old = Data(#"{"server":"https:\/\/music.example.org","user":"sam","token":"abc","salt":"s1"}"#.utf8)
        let account = try JSONDecoder().decode(ServerAccount.self, from: old)
        XCTAssertEqual(account.kind, .subsonic)
        XCTAssertNil(account.userID)
        XCTAssertNil(account.addresses)
        let request = try XCTUnwrap(serverRequest(account, .artists))
        XCTAssertEqual(request.method, "GET")
        XCTAssertTrue(request.url.path.hasPrefix("/rest/getArtists"), request.url.path)
        XCTAssertNil(serverRequest(account, .signOut), "there is no key to hand back")
        let plex = ServerAccount(kind: .plex, server: server, user: "Attic", token: "t", salt: "", userID: "m1", device: "d", addresses: [server])
        XCTAssertEqual(try JSONDecoder().decode(ServerAccount.self, from: JSONEncoder().encode(plex)), plex)
    }

    // MARK: Jellyfin

    func testJellyfinIsToldFromOtherServersAndSignsIn() throws {
        XCTAssertEqual(musicServerURL("jelly.example.org/web/index.html"), URL(string: "https://jelly.example.org"))
        XCTAssertEqual(jellyfinCheckURL(server: server)?.absoluteString, "https://media.example.org/jf/System/Info/Public")
        XCTAssertTrue(isJellyfin(Data(#"{"ServerName":"Den","Version":"10.10.3","ProductName":"Jellyfin Server","Id":"a1"}"#.utf8), status: 200))
        XCTAssertFalse(isJellyfin(Data(#"{"ProductName":"Emby Server","Id":"a1"}"#.utf8), status: 200))
        XCTAssertFalse(isJellyfin(Data("<html>".utf8), status: 200))
        XCTAssertFalse(isJellyfin(Data(#"{"ProductName":"Jellyfin Server","Id":"a1"}"#.utf8), status: 503))

        XCTAssertNil(jellyfinSignInRequest(server: server, user: "  ", password: "x", device: "d1"))
        let request = try XCTUnwrap(jellyfinSignInRequest(server: server, user: " sam ", password: "p\"w", device: "d1"))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.url.absoluteString, "https://media.example.org/jf/Users/AuthenticateByName")
        XCTAssertFalse(request.url.absoluteString.contains("p%22w"))
        XCTAssertFalse(request.headers["Authorization"]?.contains("Token") ?? true)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.body)) as? [String: String])
        XCTAssertEqual(body, ["Username": "sam", "Pw": "p\"w"])

        let reply = Data(#"{"User":{"Name":"sam","Id":"u1"},"AccessToken":"k9","ServerId":"a1"}"#.utf8)
        let account = try parseJellyfinSignIn(reply, status: 200, server: server, device: "d1").get()
        XCTAssertEqual(account, ServerAccount(kind: .jellyfin, server: server, user: "sam", token: "k9", salt: "", userID: "u1", device: "d1"))
        XCTAssertEqual(parseJellyfinSignIn(Data(), status: 401, server: server, device: "d1"), .failure(.wrongPassword))
        XCTAssertEqual(parseJellyfinSignIn(Data("<html>".utf8), status: 200, server: server, device: "d1"), .failure(.notThisKindOfServer))
    }

    func testJellyfinAsksForItsOwnPagesAndReadsThem() throws {
        let account = ServerAccount(kind: .jellyfin, server: server, user: "sam", token: "k9", salt: "", userID: "u1", device: "d1")
        let albums = try XCTUnwrap(serverRequest(account, .albums("newest", size: 50, offset: 100)))
        XCTAssertEqual(albums.url.path, "/jf/Items")
        XCTAssertEqual(query(albums)["startIndex"], "100")
        XCTAssertEqual(query(albums)["sortBy"], "DateCreated")
        XCTAssertTrue(albums.headers["Authorization"]?.hasSuffix("Token=\"k9\"") ?? false)
        XCTAssertFalse(albums.url.absoluteString.contains("k9"))
        XCTAssertNil(serverRequest(account, .stations))
        XCTAssertNil(serverRequest(account, .album("../Users")), "an id is only ever an id")
        XCTAssertEqual(serverRequest(account, .played("s1"))?.method, "POST")
        XCTAssertEqual(serverRequest(account, .signOut)?.url.path, "/jf/Sessions/Logout")
        XCTAssertEqual(query(serverRequest(account, .search("a+b")))["searchTerm"], "a+b")
        XCTAssertTrue(serverRequest(account, .search("a+b"))?.url.absoluteString.contains("a%2Bb") ?? false)

        let page = Data(#"""
        {"Items":[
         {"Name":"Second","Id":"s2","Type":"Audio","IndexNumber":2,"ParentIndexNumber":1,"RunTimeTicks":2145600000,"Album":"Tides","AlbumId":"al1","AlbumPrimaryImageTag":"x","AlbumArtist":"Ada","Artists":["Ada"],"Container":"mov,mp4,m4a","MediaSources":[{"Container":"flac","Size":123}],"Genres":["Ambient"]},
         {"Name":"First","Id":"s1","Type":"Audio","IndexNumber":1,"ParentIndexNumber":1,"RunTimeTicks":600000000,"Album":"Tides","AlbumId":"al1","AlbumArtist":"Ada","Artists":["Ben"],"Container":"mov,mp4,m4a"},
         {"Name":"A film","Id":"v1","Type":"Movie"}],"StartIndex":0}
        """#.utf8)
        let songs = try readServerAlbum(.jellyfin, page).get()
        XCTAssertEqual(songs.map(\.title), ["First", "Second"])
        XCTAssertEqual(songs[1].seconds, 214)
        XCTAssertEqual(songs[1].suffix, "flac")
        XCTAssertEqual(songs[0].suffix, "m4a")
        XCTAssertEqual(songs[1].cover, "al1")
        XCTAssertEqual(songs[0].artist, "Ben")
        XCTAssertEqual(songs[1].byteLength, 123)
        XCTAssertEqual(try readServerAlbums(.jellyfin, page).get().map(\.id), ["al1"], "the albums of the songs heard last, each once")
        XCTAssertEqual(readServerAlbums(.jellyfin, Data(), status: 401), .failure(.notAllowed("Sign in again.")))

        let sound = try XCTUnwrap(serverSongURL(account, song: songs[1]))
        XCTAssertEqual(sound.path, "/jf/Audio/s2/stream")
        XCTAssertTrue(sound.absoluteString.contains("static=true"))
        XCTAssertEqual(serverCoverURL(account, cover: "al1")?.path, "/jf/Items/al1/Images/Primary")
        XCTAssertNil(serverCoverURL(account, cover: "../secret"))
    }

    // MARK: Plex

    func testPlexSignsInOnItsOwnPageAndListsServers() throws {
        let start = try XCTUnwrap(PlexService.start(device: "d1"))
        XCTAssertEqual(start.method, "POST")
        XCTAssertEqual(start.url.absoluteString, "https://plex.tv/api/v2/pins?strong=true")
        XCTAssertNil(start.headers["X-Plex-Token"])
        let pin = try XCTUnwrap(parsePlexPin(Data(#"{"id":3188573443,"code":"abc123","authToken":null,"expiresIn":1800}"#.utf8)))
        XCTAssertEqual(pin, PlexPin(id: 3_188_573_443, code: "abc123", token: nil))
        XCTAssertEqual(PlexService.page(code: "abc123", device: "d1")?.host, "app.plex.tv")
        XCTAssertNil(PlexService.page(code: "a&b", device: "d1"))
        XCTAssertEqual(parsePlexPin(Data(#"{"id":1,"code":"c","authToken":"tok"}"#.utf8))?.token, "tok")
        XCTAssertEqual(parsePlexPin(Data(#"{"id":1,"code":"c","authToken":""}"#.utf8))?.token, nil)

        let servers = parsePlexServers(Data(#"""
        [{"name":"Friend","provides":"server","clientIdentifier":"m2","accessToken":"t2","owned":false,"connections":[{"uri":"https://f.plex.direct:32400","local":false,"relay":false}]},
         {"name":"Attic","provides":"server","clientIdentifier":"m1","accessToken":"t1","owned":true,"connections":[
           {"uri":"https://relay.plex.direct:8443","local":false,"relay":true},
           {"uri":"https://outside.plex.direct:32400","local":false,"relay":false},
           {"uri":"http://192.168.1.4:32400","local":true,"relay":false},
           {"uri":"https://home.plex.direct:32400","local":true,"relay":false}]},
         {"name":"TV","provides":"player","clientIdentifier":"p1","accessToken":"t3","owned":true,"connections":[]}]
        """#.utf8))
        XCTAssertEqual(servers.map(\.name), ["Attic", "Friend"])
        XCTAssertEqual(servers[0].addresses.map { $0.host ?? "" }, ["home.plex.direct", "outside.plex.direct", "relay.plex.direct"])
        XCTAssertEqual(servers[0].account(device: "d1")?.server.host, "home.plex.direct")
        XCTAssertTrue(isPlexServer(Data(#"{"MediaContainer":{"machineIdentifier":"m1"}}"#.utf8), status: 200, id: "m1"))
        XCTAssertFalse(isPlexServer(Data(#"{"MediaContainer":{"machineIdentifier":"m9"}}"#.utf8), status: 200, id: "m1"))
    }

    func testPlexIsReadAndItsFilesStayOnTheServer() throws {
        let account = ServerAccount(kind: .plex, server: URL(string: "https://home.plex.direct:32400")!, user: "Attic", token: "t1", salt: "", userID: "m1", device: "d1")
        XCTAssertEqual(serverRequest(account, .artists)?.headers["X-Plex-Token"], "t1")
        XCTAssertFalse(serverRequest(account, .artists)?.url.absoluteString.contains("t1") ?? true)
        let page = Data(#"""
        {"MediaContainer":{"size":2,"Metadata":[
         {"ratingKey":"12","type":"track","title":"Two","index":2,"parentIndex":1,"parentTitle":"Tides","grandparentTitle":"Ada","duration":61000,"parentThumb":"/library/metadata/10/thumb/1","Media":[{"container":"mp3","Part":[{"key":"/library/parts/2/1/file.mp3","size":99,"container":"mp3"}]}]},
         {"ratingKey":"11","type":"track","title":"One","index":1,"parentIndex":1,"parentTitle":"Tides","grandparentTitle":"Various Artists","originalTitle":"Ben","duration":2000,"Media":[{"container":"mp4","Part":[{"key":"/library/parts/1/1/file","size":98}]}]},
         {"ratingKey":"13","type":"track","title":"Elsewhere","Media":[{"Part":[{"key":"//evil.example/x.mp3"}]}]}]}}
        """#.utf8)
        let songs = try readServerAlbum(.plex, page).get()
        XCTAssertEqual(songs.map(\.title), ["One", "Two"], "a file on another host is left out")
        XCTAssertEqual(songs[0].artist, "Ben")
        XCTAssertEqual(songs[0].suffix, "m4a")
        XCTAssertEqual(songs[1].seconds, 61)
        let url = try XCTUnwrap(serverSongURL(account, song: songs[1]))
        XCTAssertEqual(url.host, "home.plex.direct")
        XCTAssertEqual(url.path, "/library/parts/2/1/file.mp3")
        XCTAssertNil(serverCoverURL(account, cover: "https://evil.example/a.jpg"))
        let found = try readServerSearch(.plex, Data(#"{"MediaContainer":{"Hub":[{"type":"artist","Metadata":[{"ratingKey":"1","type":"artist","title":"Ada"}]},{"type":"album","Metadata":[{"ratingKey":"10","type":"album","title":"Tides","parentTitle":"Ada","year":2004}]},{"type":"movie"}]}}"#.utf8)).get()
        XCTAssertEqual(found.artists.map(\.name), ["Ada"])
        XCTAssertEqual(found.albums.first?.year, 2004)
    }

    // MARK: Audiobookshelf

    func testAudiobookshelfSignsInAndRenewsItsKey() throws {
        XCTAssertEqual(shelfServerURL("books.example.org/audiobookshelf/library/123"), URL(string: "https://books.example.org/audiobookshelf"))
        XCTAssertEqual(shelfServerURL("https://books.example.org/"), URL(string: "https://books.example.org"))
        let base = URL(string: "https://books.example.org/abs")!
        let request = try XCTUnwrap(shelfSignInRequest(server: base, user: "sam", password: "pw"))
        XCTAssertEqual(request.url.absoluteString, "https://books.example.org/abs/login")
        XCTAssertEqual(request.headers["x-return-tokens"], "true")
        let reply = Data(#"{"user":{"id":"u","username":"sam","token":"old","accessToken":"a1","refreshToken":"r1"},"Source":"docker"}"#.utf8)
        let account = try parseShelfSignIn(reply, status: 200, server: base).get()
        XCTAssertEqual(account, ShelfAccount(server: base, user: "sam", token: "a1", refresh: "r1"))
        XCTAssertEqual(try parseShelfSignIn(Data(#"{"user":{"username":"sam","token":"old"}}"#.utf8), status: 200, server: base).get().token, "old", "a server from before there were two keys")
        XCTAssertEqual(parseShelfSignIn(Data(), status: 401, server: base), .failure(.wrongPassword))
        XCTAssertEqual(parseShelfSignIn(Data("<html>".utf8), status: 200, server: base), .failure(.notThisKindOfServer))
        let renew = try XCTUnwrap(shelfRefreshRequest(account))
        XCTAssertEqual(renew.headers["x-refresh-token"], "r1")
        XCTAssertNil(renew.headers["Authorization"])
        XCTAssertNil(shelfRefreshRequest(ShelfAccount(server: base, user: "sam", token: "old")))
        XCTAssertEqual(shelfRequest(account, .signOut)?.headers["x-refresh-token"], "r1")
        XCTAssertNil(shelfRequest(account, .book("../../login")))
    }

    func testAudiobookshelfLibrariesBooksAndFiles() throws {
        let libraries = Data(#"{"libraries":[{"id":"p1","name":"Shows","mediaType":"podcast"},{"id":"b1","name":"Books","mediaType":"book"}]}"#.utf8)
        XCTAssertEqual(parseShelfLibraries(libraries)?.map(\.title), ["Books", "Shows"])
        XCTAssertEqual(parseShelfLibraries(libraries)?.map(\.kind), [.books, .shows])
        XCTAssertNil(parseShelfLibraries(Data("no".utf8)))

        let items = Data(#"""
        {"results":[
         {"id":"i1","mediaType":"book","media":{"metadata":{"title":"The Tide","authorName":"Ada Reef"},"coverPath":"/c.jpg","duration":7300.5,"size":2048,"numAudioFiles":2}},
         {"id":"i2","mediaType":"book","media":{"metadata":{"title":"Only to read"},"numAudioFiles":0}},
         {"id":"i3","mediaType":"book","isMissing":true,"media":{"metadata":{"title":"Gone"},"numAudioFiles":1}},
         {"id":"i4","mediaType":"podcast","media":{"metadata":{"title":"A Show","author":"Ben","feedUrl":"http://feeds.example.org/a.xml"}}}],"total":9}
        """#.utf8)
        let page = try XCTUnwrap(parseShelfItems(items))
        XCTAssertEqual(page.items.map(\.id), ["i1", "i4"])
        XCTAssertEqual(page.read, 4)
        XCTAssertEqual(page.total, 9)
        XCTAssertEqual(page.items[1].feed, "https://feeds.example.org/a.xml")

        let book = try XCTUnwrap(parseShelfBook(Data(#"""
        {"id":"i1","mediaType":"book","media":{"metadata":{"title":"The Tide","authorName":"Ada Reef"},"duration":300,
         "audioFiles":[{"index":2,"ino":"72","metadata":{"filename":"02.mp3","size":20},"duration":200},{"index":1,"ino":"71","metadata":{"filename":"01.mp3","size":10},"duration":100,"metaTags":{"tagTitle":"Tag"}},{"index":3,"ino":"73","exclude":true,"metadata":{"filename":"03.mp3"}}],
         "chapters":[{"title":"Ebb","start":0},{"title":"Flood","start":100}]}}
        """#.utf8)))
        XCTAssertEqual(book.files.map(\.id), ["71", "72"])
        XCTAssertEqual(book.files.map(\.title), ["Ebb", "Flood"])
        let account = ShelfAccount(server: URL(string: "https://books.example.org/abs")!, user: "sam", token: "a1")
        XCTAssertEqual(shelfFileURL(account, book: "i1", file: book.files[0])?.path, "/abs/api/items/i1/file/71/download")
        let path = shelfLibraryPath(book.item, book.files[1])
        XCTAssertTrue(path.hasPrefix("Audiobooks/Ada Reef/The Tide/"), path)
        XCTAssertTrue(path.hasSuffix(".mp3"), path)
        XCTAssertEqual(shelfTags(book.item, book.files[1]).trackNumber, 2)
        XCTAssertEqual(shelfTags(book.item, book.files[1]).album, "The Tide")
    }

    func testThePlaceInABookIsKeptInStepBothWays() throws {
        let a = TrackID(rawValue: "a")!, b = TrackID(rawValue: "b")!
        let link = ShelfLink(book: "i1", tracks: [a, b], seconds: [100, 200])
        let mine = AudiobookBookmark(trackID: b, position: 50, duration: 200, updatedAtMillis: 2000)
        XCTAssertEqual(link.progress(mine), ShelfProgress(position: 150, finished: false, updatedMillis: 2000))
        XCTAssertNil(link.progress(AudiobookBookmark(trackID: TrackID(rawValue: "z")!, position: 1, duration: 2, updatedAtMillis: 1)))
        let there = link.bookmark(ShelfProgress(position: 130, finished: false, updatedMillis: 3000))
        XCTAssertEqual(there?.trackID, b)
        XCTAssertEqual(there?.position, 30)
        XCTAssertEqual(link.bookmark(ShelfProgress(position: 999, finished: false, updatedMillis: 1))?.position, 200, "never past the end")

        XCTAssertEqual(shelfMove(link, here: nil, there: nil), .nothing)
        XCTAssertEqual(shelfMove(link, here: mine, there: nil), .send(ShelfProgress(position: 150, finished: false, updatedMillis: 2000)))
        XCTAssertEqual(shelfMove(link, here: mine, there: ShelfProgress(position: 152, finished: false, updatedMillis: 9000)), .nothing)
        XCTAssertEqual(shelfMove(link, here: mine, there: ShelfProgress(position: 20, finished: false, updatedMillis: 1000)), .send(ShelfProgress(position: 150, finished: false, updatedMillis: 2000)))
        guard case .take(let taken) = shelfMove(link, here: mine, there: ShelfProgress(position: 20, finished: false, updatedMillis: 3000)) else { return XCTFail("the later place wins") }
        XCTAssertEqual(taken.trackID, a)
        guard case .take(let done) = shelfMove(link, here: mine, there: ShelfProgress(position: 300, finished: true, updatedMillis: 3000)) else { return XCTFail("finished elsewhere") }
        XCTAssertTrue(done.finished)

        let huge = try XCTUnwrap(parseShelfBook(Data(#"{"id":"i1","mediaType":"book","media":{"numAudioFiles":1,"audioFiles":[{"ino":"7","duration":1e300,"metadata":{"filename":"1.mp3"}}]}}"#.utf8)))
        XCTAssertEqual(huge.files[0].seconds, 36_000_000)

        let account = ShelfAccount(server: URL(string: "https://books.example.org")!, user: "sam", token: "a1")
        let keep = try XCTUnwrap(shelfRequest(account, .keep("i1", ShelfProgress(position: 150, finished: false, updatedMillis: 1), duration: 300)))
        XCTAssertEqual(keep.method, "PATCH")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(keep.body)) as? [String: Any])
        XCTAssertEqual(body["currentTime"] as? Double, 150)
        XCTAssertEqual(body["progress"] as? Double, 0.5)
        XCTAssertEqual(body["isFinished"] as? Bool, false)
        XCTAssertNil(shelfRequest(account, .keep("i1", ShelfProgress(position: 1, finished: false, updatedMillis: 1), duration: 0)))
        XCTAssertEqual(parseShelfProgress(Data(#"{"currentTime":12.5,"isFinished":false,"lastUpdate":1700000000000}"#.utf8)), ShelfProgress(position: 12.5, finished: false, updatedMillis: 1_700_000_000_000))
        XCTAssertNil(parseShelfProgress(Data("Not Found".utf8)))
    }

    /// The server's clock is not the phone's, so what it says of its own place is held against
    /// what it said before, not against the phone's.
    func testAServerWhoseClockIsWrongStillGetsTheLaterPlace() {
        let a = TrackID(rawValue: "a")!
        func mine(_ position: TimeInterval, at millis: Int64) -> AudiobookBookmark { AudiobookBookmark(trackID: a, position: position, duration: 100, updatedAtMillis: millis) }
        func there(_ position: TimeInterval, at millis: Int64) -> ShelfProgress { ShelfProgress(position: position, finished: false, updatedMillis: millis) }
        let ahead = ShelfLink(book: "i1", tracks: [a], seconds: [100], syncedMillis: 1000, serverMillis: 90_000)
        XCTAssertEqual(shelfMove(ahead, here: mine(50, at: 2000), there: there(20, at: 90_000)), .send(ShelfProgress(position: 50, finished: false, updatedMillis: 2000)), "nobody moved it there since")
        let behind = ShelfLink(book: "i1", tracks: [a], seconds: [100], syncedMillis: 80_000, serverMillis: 1000)
        guard case .take(let taken) = shelfMove(behind, here: mine(20, at: 80_000), there: there(50, at: 2000)) else { return XCTFail("only the server's moved") }
        XCTAssertEqual(taken.position, 50)
        XCTAssertEqual(shelfMove(behind, here: mine(20, at: 95_000), there: there(50, at: 2000)), .send(ShelfProgress(position: 20, finished: false, updatedMillis: 95_000)), "both moved: the later one")
    }

    func testALinkSavedBeforeStillOpens() throws {
        let saved = Data(#"{"book":"i1","tracks":[{"rawValue":"a"}],"seconds":[100],"syncedMillis":5}"#.utf8)
        XCTAssertEqual(try JSONDecoder().decode(ShelfLink.self, from: saved), ShelfLink(book: "i1", tracks: [TrackID(rawValue: "a")!], seconds: [100], syncedMillis: 5))
    }

    func testBooksAreKeptInStepAgainWhenTheSameAccountSignsInAgain() throws {
        let sam = ShelfAccount(server: URL(string: "https://books.example.org")!, user: "sam", token: "a1")
        var kept = ShelfLinks(of: sam)
        XCTAssertTrue(kept.books.isEmpty)
        kept.books["k"] = ShelfLink(book: "i1", tracks: [TrackID(rawValue: "a")!], seconds: [100])
        let saved = try JSONEncoder().encode(kept)
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains("example.org"), "signed out, it does not say where or who")
        let read = try JSONDecoder().decode(ShelfLinks.self, from: saved)
        var again = sam
        again.token = "b2"
        XCTAssertEqual(ShelfLinks(of: again, kept: read), kept)
        XCTAssertTrue(ShelfLinks(of: ShelfAccount(server: sam.server, user: "ben", token: "c"), kept: read).books.isEmpty)
        XCTAssertTrue(ShelfLinks(of: ShelfAccount(server: URL(string: "https://other.example.org")!, user: "sam", token: "c"), kept: read).books.isEmpty)
    }
}
