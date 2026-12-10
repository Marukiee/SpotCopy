import Foundation
import PixelPlayerKit

/// The Jam's language (SPOTCOPY-JAM-VOORSTEL.md), with the lines as the agreement writes them.
func jamChecks() {
    func line(_ text: String) -> Data { Data(text.utf8) }
    check(JamMessage.parse(line(#"{"t":"jam_hello","v":1,"name":"Sam's Pixel","who":"Sam","app":"spotcopy-android","invite":"tok123"}"#))
          == .hello(JamHello(v: 1, name: "Sam's Pixel", who: "Sam", app: "spotcopy-android", invite: "tok123")), "jam: a hello with an invite")
    check(JamMessage.parse(line(#"{"t":"jam_hello","v":1,"name":"P","who":"\#(String(repeating: "x", count: 90))","app":"a"}"#))
          == .hello(JamHello(v: 1, name: "P", who: String(repeating: "x", count: 40), app: "a", invite: nil)), "jam: a name is cut to 40")
    check(JamMessage.parse(line(#"{"t":"jam_welcome","v":1,"jam":"abc","host":"Mark","you":"g3","control":false}"#))
          == .welcome(v: 1, jam: "abc", host: "Mark", you: "g3", control: false), "jam: welcome gives the guest id")
    check(JamMessage.parse(line(#"{"t":"bye","why":"full"}"#)) == .bye(why: "full"), "jam: bye says why")
    if case .state(let s) = JamMessage.parse(line(#"{"t":"jam_state","rev":4,"playing":true,"pos":61000,"song":{"id":"7","p":"A/B/c.flac","ti":"Gull","ar":"Kestrel","al":"Bay","d":200000},"control":true,"people":[{"gid":"h","who":"Mark","name":"Mark's Mac","app":"spotcopy-mac"},{"gid":"g3","who":"Sam","name":"Sam's Pixel","app":"spotcopy-android"}]}"#)) {
        check(s.rev == 4 && s.playing && s.positionMs == 61000 && s.song?.ti == "Gull" && s.control && s.people.map(\.gid) == ["h", "g3"], "jam: state with song and people")
    } else { check(false, "jam: state is read") }
    if case .queue(let q) = JamMessage.parse(line(#"{"t":"jam_queue","rev":5,"index":0,"offset":0,"total":2,"items":[{"id":"1","ti":"A"},{"id":"2","ti":"B","by":{"gid":"g3","who":"Sam"}}]}"#)) {
        check(q.items.map(\.track.id) == ["1", "2"] && q.items[0].by == nil && q.items[1].by == JamBy(gid: "g3", who: "Sam"), "jam: queue items carry who added them")
    } else { check(false, "jam: queue is read") }
    if case .add(let id, let match) = JamMessage.parse(line(#"{"t":"jam_add","match":{"ti":"Gull","ar":"Kestrel","al":"Bay","d":200000,"p":"Kestrel/Bay/01 Gull.flac"}}"#)) {
        check(id == nil && match?.ti == "Gull" && match?.p == "Kestrel/Bay/01 Gull.flac", "jam: add by match")
    } else { check(false, "jam: add is read") }
    check(JamMessage.parse(line(#"{"t":"jam_do","do":"remove","at":3,"id":"9"}"#)) == .command(what: "remove", posMs: nil, at: 3, id: "9"), "jam: remove names place and id")
    check(JamMessage.parse(line(#"{"t":"remote_something"}"#)) == .other("remote_something"), "jam: other messages are other")
    let big = Data(#"{"t":"jam_search","req":1,"q":""#.utf8) + Data(repeating: 0x61, count: 70_000) + Data(#""}"#.utf8)
    check(JamMessage.parse(big) == nil, "jam: a line over 64 KB is not read")
    // Writing: what goes out reads back the same.
    let state = JamState(rev: 2, playing: false, positionMs: 5, song: RemoteTrack(id: "s1", path: "/Users/x/Music/A/B/c.flac", title: "T", artist: "Ar", album: "Al", durationMs: 9),
                         control: true, people: [JamPerson(gid: "h", who: "Mark", name: "Mac", app: JamWire.app)])
    check(JamMessage.parse(JamMessage.state(state).dropLast()) == .state(state), "jam: state written and read")
    check(state.song?.p == "A/B/c.flac", "jam: only the last three parts of a path go out")
    let queue = JamQueue(rev: 1, index: 0, offset: 0, total: 1, items: [JamItem(track: state.song!, by: JamBy(gid: "g2", who: "Sam"))])
    check(JamMessage.parse(JamMessage.queue(queue).dropLast()) == .queue(queue), "jam: queue written and read")
    check(JamMessage.parse(JamMessage.cover(id: "x", jpg: Data([1, 2, 3])).dropLast()) == .cover(id: "x", jpg: Data([1, 2, 3])), "jam: a cover goes as base64")
    if let json = try? JSONSerialization.jsonObject(with: JamMessage.hello(name: "Mac", who: "Mark").dropLast()) as? [String: Any] {
        check(json["app"] as? String == "spotcopy-mac" && json["v"] as? Int == 1 && json["invite"] == nil, "jam: the Mac's hello")
    }
    // Lines: whole lines out of pieces, a line over 64 KB dropped as it comes in.
    var buffer = JamLineBuffer()
    var lines = buffer.push(Data("{\"t\":\"ping\"}\n{\"t\":".utf8)) + buffer.push(Data("\"bye\"}\n".utf8))
    check(lines.map { String(decoding: $0, as: UTF8.self) } == [#"{"t":"ping"}"#, #"{"t":"bye"}"#], "jam: lines out of pieces")
    lines = buffer.push(Data(repeating: 0x61, count: 40_000)) + buffer.push(Data(repeating: 0x61, count: 40_000)) + buffer.push(Data("x\n{\"t\":\"ping\"}\n".utf8))
    check(lines.map { String(decoding: $0, as: UTF8.self) } == [#"{"t":"ping"}"#], "jam: a line over 64 KB is dropped, the next one read")
    // Limits per guest.
    var searches = JamBucket(count: 4, window: 1)
    let taken = (0..<6).map { _ in searches.take(now: 100) }
    check(taken == [true, true, true, true, false, false] && searches.take(now: 101.1), "jam: four searches a second")
    check(JamWire.title("Mark") == "Mark's Jam" && JamWire.title("James") == "James' Jam", "jam: the Jam's name")
    check(JamWire.appName("spotcopy-android") == "SpotCopy" && JamWire.appName("spotcopy-mac") == "SpotCopy for Mac" && JamWire.appName("pixelplayer") == "PixelPlayer",
          "jam: the app's name")
    check(jamFold("Håkan Hellström") == "hakan hellstrom", "jam: search without accents")
}
