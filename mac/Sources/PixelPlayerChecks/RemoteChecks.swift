import Foundation
@testable import PixelPlayerKit

/// The remote player protocol (spec section 6): path tails, line framing and the messages the Mac sends and reads.
func remoteChecks() {
    check(RemoteProtocol.pathTail("/Users/me/Music/Glass Coast/Harbour Nights/01 Neon Pier.flac") == "Glass Coast/Harbour Nights/01 Neon Pier.flac",
          "path tail keeps the last three parts")
    check(RemoteProtocol.pathTail("C:\\Music\\Artist\\Album\\song.mp3") == "Artist/Album/song.mp3", "path tail turns backslashes into slashes")
    check(RemoteProtocol.pathTail("Album//song.mp3") == "Album/song.mp3", "path tail drops empty parts")
    check(RemoteProtocol.pathTail("https://server/rest/stream?id=1") == "", "path tail is empty for a URL")
    check(RemoteProtocol.pathTail("   ") == "", "path tail is empty for a blank path")
    check(RemoteProtocol.pathTail(nil) == "" && RemoteProtocol.pathTail("") == "", "path tail is empty without a path")

    let buffer = LineBuffer()
    check(buffer.append(Data("{\"t\":\"sta".utf8)).isEmpty, "half a line waits")
    check(buffer.append(Data("te\"}\n\n{\"t\":\"bye\"}\n".utf8)) == ["{\"t\":\"state\"}", "{\"t\":\"bye\"}"], "lines split across chunks come out whole, blank lines skipped")
    let big = Data(repeating: 0x61, count: 4 * 1024 * 1024 + 10) + Data("\n{\"t\":\"ping\"}\n".utf8)
    check(LineBuffer().append(big) == ["{\"t\":\"ping\"}"], "a line over 4 MiB is dropped")

    let state = RemoteMessage.parse("{\"t\":\"state\",\"qid\":1795604735776,\"id\":\"so3\",\"foreign\":false,\"pos\":5178,\"dur\":214000,\"play\":true,\"playing\":true,\"vol\":50,\"steps\":15}")
    check(state == .state(RemoteState(qid: 1795604735776, id: "so3", foreign: false, positionMs: 5178, durationMs: 214000, playWhenReady: true, playing: true, volume: 50)),
          "a state is read")
    if case .state(let s) = RemoteMessage.parse("{\"t\":\"state\",\"qid\":2,\"id\":null}") { check(s.id == nil, "a state with id null has no id") } else { check(false, "a state with id null is read") }
    check(RemoteMessage.parse("{\"t\":\"queued\",\"qid\":2,\"missing\":[\"a\"],\"found\":3}") == .queued(qid: 2, missing: ["a"], found: 3), "queued is read")
    check(RemoteMessage.parse("not json") == nil && RemoteMessage.parse("{\"x\":1}") == nil, "unreadable lines are ignored")
    if case .state(let s) = RemoteMessage.parse("{\"t\":\"state\",\"qid\":1,\"id\":\"a\",\"pos\":9223372036854775807,\"dur\":-9223372036854775807,\"vol\":1000}") {
        check(s.positionMs == Int(Int32.max) && s.durationMs == -Int(Int32.max) && s.volume == 100, "absurd numbers from a phone are kept in bounds")
        check(s.positionMs + 40 > 0, "a bounded position can still be moved on")
    } else { check(false, "a state with absurd numbers is read") }

    let queue = RemoteMessage.queue(qid: 7, items: [RemoteTrack(id: "local:A/B/c.flac", path: "A/B/c.flac", title: "C", artist: "A", album: "B", durationMs: 1000)],
                                    index: 0, positionMs: 1500, play: true, repeatMode: 2)
    check(queue.last == 0x0A, "messages end with a newline")
    if let json = try? JSONSerialization.jsonObject(with: queue.dropLast()) as? [String: Any], let items = json["items"] as? [[String: Any]] {
        check(json["t"] as? String == "queue" && json["qid"] as? Int == 7 && json["pos"] as? Int == 1500 && json["repeat"] as? Int == 2, "queue fields")
        check(items.first?["p"] as? String == "A/B/c.flac" && items.first?["d"] as? Int == 1000, "queue items carry tail and duration")
    } else { check(false, "queue is JSON") }
    check(RemoteMessage.volume(130).contains(Data("\"v\":100".utf8)), "volume is capped at 100")

    // The phone's own music (PixelPlayer mod.55): what it plays by itself, a window on its queue, and commands for it.
    check(RemoteMessage.parse(#"{"t":"hello","v":1,"name":"Phone","role":"player","caps":["own"]}"#) == .hello(name: "Phone", role: "player", caps: ["own"]),
          "own: a hello says the phone can show its own music")
    check(RemoteMessage.parse(#"{"t":"hello","v":1,"name":"Old","role":"player"}"#) == .hello(name: "Old", role: "player", caps: []), "own: an older phone says nothing of it")
    if case .state(let s) = RemoteMessage.parse(#"{"t":"state","qid":0,"play":true,"playing":true,"pos":63000,"dur":180000,"own":{"rev":18,"index":2,"song":{"id":"12345","p":"Kestrel Bay/Harbour Days/Gull Song.flac","ti":"Gull Song","ar":"Kestrel Bay","al":"Harbour Days","d":180000}}}"#) {
        check(s.own?.rev == 18 && s.own?.index == 2 && s.own?.song?.ti == "Gull Song" && s.own?.song?.p == "Kestrel Bay/Harbour Days/Gull Song.flac" && s.own?.song?.d == 180000,
              "own: a state says what the phone plays by itself")
    } else { check(false, "own: a state with its own song is read") }
    if case .state(let s) = RemoteMessage.parse(#"{"t":"state","qid":4,"id":"a"}"#) { check(s.own == nil, "own: none while the controller's queue plays") }
    if case .ownQueue(let q) = RemoteMessage.parse(#"{"t":"own_queue","rev":18,"index":3,"offset":2,"total":6,"items":[{"id":"a","ti":"A"},{"id":"b","ti":"B"},{"id":"c","ti":"C"},{"ti":"no id"},{"id":7,"ti":"D"}]}"#) {
        check(q.rev == 18 && q.index == 3 && q.offset == 2 && q.total == 6 && q.items.map(\.id) == ["a", "b", "c", "7"], "own: a queue window, a song without id left out")
        check(q.ahead.map(\.index) == [4, 5] && q.ahead.map(\.track.id) == ["c", "7"], "own: the songs after the one that plays, with their places")
    } else { check(false, "own: own_queue is read") }
    if let json = try? JSONSerialization.jsonObject(with: RemoteMessage.own("move", id: "12345", index: 4, to: 2).dropLast()) as? [String: Any] {
        check(json["t"] as? String == "own" && json["do"] as? String == "move" && json["id"] as? String == "12345" && json["index"] as? Int == 4 && json["to"] as? Int == 2,
              "own: a move names the song, its place and where it goes")
    } else { check(false, "own: a command is JSON") }
    if let json = try? JSONSerialization.jsonObject(with: RemoteMessage.own("clear").dropLast()) as? [String: Any] {
        check(json.keys.sorted() == ["do", "t"], "own: clear needs no song")
    }
    if let json = try? JSONSerialization.jsonObject(with: RemoteMessage.hello(name: "Mac", session: false).dropLast()) as? [String: Any] {
        check(json["session"] as? Bool == false && json["queue"] == nil, "own: only looking takes the phone over with nothing")
    }

    // The phone's Navidrome login in its hello (Mark, 2026-12-10: fill it in once): address and user only, checked.
    if case .hello(_, _, _, let hint) = RemoteMessage.parse(#"{"t":"hello","v":1,"name":"Phone","role":"player","server":{"url":"HTTPS://Music.Example.com/","user":"listener","home":"http://navidrome.example:4533","cover":"https://music.example.com","password":"x"}}"#) {
        check(hint == RemoteServerHint(url: "https://music.example.com", user: "listener", home: "http://navidrome.example:4533", cover: "https://music.example.com"),
              "server: a hello carries the phone's login, cleaned up, without anything else")
    } else { check(false, "server: a hello with a login is read") }
    // Exactly what PixelPlayer mod.57 sends (Android writes "/" as "\\/"), full, without home and cover, and without server.
    let sentA = #"{"t":"hello","v":1,"name":"Xperia 1 VI","role":"player","caps":["own"],"server":{"url":"https:\/\/music.example.com","user":"listener","home":"http:\/\/192.168.1.10:4533","cover":"https:\/\/covers.example.com"}}"#
    let sentB = #"{"t":"hello","v":1,"name":"Xperia 1 VI","role":"player","caps":["own"],"server":{"url":"https:\/\/music.example.com","user":"listener"}}"#
    let sentC = #"{"t":"hello","v":1,"name":"Xperia 1 VI","role":"player","caps":["own"]}"#
    check(RemoteMessage.parse(sentA) == .hello(name: "Xperia 1 VI", role: "player", caps: ["own"],
                                               server: RemoteServerHint(url: "https://music.example.com", user: "listener",
                                                                        home: "http://192.168.1.10:4533", cover: "https://covers.example.com")),
          "server: PixelPlayer's full hello is read with all four")
    check(RemoteMessage.parse(sentB) == .hello(name: "Xperia 1 VI", role: "player", caps: ["own"],
                                               server: RemoteServerHint(url: "https://music.example.com", user: "listener")),
          "server: PixelPlayer's hello without home and cover gives only the address and user")
    check(RemoteMessage.parse(sentC) == .hello(name: "Xperia 1 VI", role: "player", caps: ["own"], server: nil),
          "server: PixelPlayer's hello without server is the hello it always was")
    func hint(_ server: String) -> RemoteServerHint? {
        if case .hello(_, _, _, let hint) = RemoteMessage.parse(#"{"t":"hello","name":"P","role":"player","server":"# + server + "}") { return hint }
        return nil
    }
    check(hint(#"{"url":"http://listener:pw@music.example.com","user":"listener"}"#) == nil, "server: an address with a login in it is refused")
    check(hint(#"{"url":"http://music.example.com/?u=a","user":"listener"}"#) == nil && hint(#"{"url":"http://music.example.com/#x","user":"listener"}"#) == nil,
          "server: an address with a query or fragment is refused")
    check(hint(#"{"url":"ftp://music.example.com","user":"listener"}"#) == nil && hint(#"{"url":"music.example.com","user":"listener"}"#) == nil,
          "server: only http and https addresses")
    check(hint(#"{"url":"http://music.example.com","user":"listener"}"#)?.url == "http://music.example.com", "server: a plain login is read")
    check(hint(#"{"url":"http://music.example.com","user":"a\nb"}"#) == nil && hint(#"{"url":"http://music.example.com"}"#) == nil,
          "server: a user name with a line break, or none, is refused")
    check(hint(#"{"url":"http://music.example.com/"# + String(repeating: "a", count: 300) + #"","user":"listener"}"#) == nil, "server: an endless address is refused")
    check(hint(#"{"url":"http://music.example.com","user":"listener","cover":"http://music.example.com"}"#)?.cover == nil, "server: a cover address over http is dropped")

    // A saved token logs in without the password: the same salt every time, and no password in the URL.
    var config = SubsonicConfig(server: URL(string: "http://music.local:4533")!, user: "listener", password: "")
    config.savedAuth = .make(password: "secret")
    let url = SubsonicClient(config: config).streamURL(id: "so-1").absoluteString
    check(url.contains("s=\(config.savedAuth!.salt)") && url.contains("t=\(SubsonicClient.token(password: "secret", salt: config.savedAuth!.salt))"),
          "a saved token logs in with its own salt")
    check(SubsonicClient(config: config).streamURL(id: "so-1").absoluteString == url, "a saved token gives the same address each time")

    // A saved token only goes back to the server and user it was made for.
    let owner = SubsonicConfig.SavedAuth.owner
    check(owner("http://music.local:4533", "listener") == "http://music.local:4533|listener", "token owner: server and user")
    check(owner("music.local:4533", "listener") == owner("http://music.local:4533/", " listener "), "token owner: no scheme is http, slash and spaces ignored")
    check(owner("HTTP://Music.Local:4533", "listener") == owner("http://music.local:4533", "listener"), "token owner: scheme and host in any case")
    check(owner("http://music.local:80", "listener") == owner("http://music.local", "listener"), "token owner: the default port is the same server")
    check(owner("http://192.168.1.20:4533", "listener") != owner("https://music.example.org", "listener"), "token owner: house address and domain are two servers")
    check(owner("http://music.local:4533", "listener") != owner("http://music.local:4534", "listener"), "token owner: another port is another server")
    check(owner("http://music.local:4533", "listener") != owner("https://music.local:4533", "listener"), "token owner: https is another server")
    check(owner("http://music.local:4533", "listener") != owner("http://music.local:4533", "other"), "token owner: another user")
    check(owner("", "listener") == nil && owner("http://music.local", "") == nil, "token owner: none without server or user")

    // Kept per server and user, in a settings file of its own here, never the app's.
    let suite = "pixelplayer.checks.logins"
    if let defaults = UserDefaults(suiteName: suite) {
        defaults.removePersistentDomain(forName: suite)
        // The single token of an earlier version moves to the server and user saved with it.
        defaults.set("music.local:4533", forKey: "navidrome.server")
        defaults.set("listener", forKey: "navidrome.user")
        defaults.set("abc123", forKey: "navidrome.salt")
        defaults.set("tok", forKey: "navidrome.token")
        let logins = SavedLogins(defaults: defaults)
        check(logins.auth(server: "http://music.local:4533/", user: "listener") == SubsonicConfig.SavedAuth(salt: "abc123", token: "tok"),
              "saved logins: the old token stays for its own server")
        check(defaults.string(forKey: "navidrome.salt") == nil && defaults.string(forKey: "navidrome.token") == nil, "saved logins: the old keys are gone")
        check(logins.auth(server: "https://music.example.org", user: "listener") == nil, "saved logins: no token for another server")
        check(logins.auth(server: "music.local:4533", user: "other") == nil, "saved logins: no token for another user")
        logins.store(SubsonicConfig.SavedAuth(salt: "s2", token: "t2"), server: "https://music.example.org", user: "listener")
        check(logins.auth(server: "https://music.example.org", user: "listener")?.token == "t2"
              && logins.auth(server: "music.local:4533", user: "listener")?.token == "tok", "saved logins: house address and domain each keep their own")
        logins.store(SubsonicConfig.SavedAuth(salt: "s3", token: "t3"), server: "music.local:4533", user: "listener")
        check(logins.auth(server: "music.local:4533", user: "listener")?.token == "t3", "saved logins: a new password replaces the token")
        defaults.removePersistentDomain(forName: suite)
    } else { check(false, "saved logins: a settings file for the check") }
}
