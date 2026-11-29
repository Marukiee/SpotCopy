import Foundation
@testable import PixelPlayerKit

/// The chords library: saved and read back, found again after renaming the file or changing the tags a little, and
/// files from an export folder read in. Only made-up sheets, in a temporary folder.
func chordLibraryChecks() {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("chord-checks-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: folder) }
    let library = ChordLibrary(folder: folder)
    let song = TrackKey(id: "1", title: "Blue Hour", artist: "Odile Brandt Trio", album: "Blue Hour Sessions", durationMs: 288_000)
    let sheet = ChordPro.parse("{capo: 2}\n[G]The streetlights hum a [D]quiet tune")
    guard let file = try? library.save(sheet, for: song) else { check(false, "a sheet is saved"); return }
    check(file.lastPathComponent == "Odile Brandt Trio, Blue Hour.cho", "the file is named after artist and title")
    let saved = library.load()
    check(saved.count == 1 && saved.first?.sheet.title == "Blue Hour" && saved.first?.sheet.album == "Blue Hour Sessions" && saved.first?.sheet.duration == 288,
          "title, album and length are written in the file")
    check(saved.first?.sheet.capo == 2 && saved.first?.sheet.chords == ["G", "D"], "the chords and capo come back")

    // Renamed by hand, or by Syncthing on the other side: still found.
    let renamed = folder.appendingPathComponent("whatever.cho")
    try? FileManager.default.moveItem(at: file, to: renamed)
    let entries = library.load()
    check(ChordMatch.sheet(for: song, in: entries)?.file.lastPathComponent == "whatever.cho", "a renamed file is still found by what is inside")

    // The song's tags changed a little.
    func found(_ title: String, _ artist: String, album: String = "Blue Hour Sessions") -> Bool {
        ChordMatch.sheet(for: TrackKey(id: "x", title: title, artist: artist, album: album, durationMs: 288_000), in: entries) != nil
    }
    check(found("blue hour", "odile brandt trio"), "case does not matter")
    check(found("Blue Hour (Remastered 2023)", "Odile Brandt Trio"), "a remaster in brackets does not matter")
    check(found("Blue Hour feat. Someone", "Odile Brandt Trio"), "feat. does not matter")
    check(found("Blue Houur", "Odile Brandt Trio"), "a typo in the title does not matter")
    check(found("Blue Hour", "Odile Brandt"), "the artist without Trio still matches")
    check(found("Blue Hour", "Odile Brandt Trio", album: "Live at Night"), "another album still finds it")
    check(!found("Blue Hour", "Kestrel Bay"), "another artist with the same title does not")
    check(!found("Night Signal", "Odile Brandt Trio"), "another title of the same artist does not")

    // Two sheets of the same name: the one of the same album wins.
    let live = ChordLibrary.Entry(file: folder.appendingPathComponent("live.cho"),
                                  sheet: ChordSheet(title: "Blue Hour", artist: "Odile Brandt Trio", album: "Live at Night", duration: 301, lines: sheet.lines))
    let both = entries + [live]
    check(ChordMatch.sheet(for: TrackKey(id: "y", title: "Blue Hour", artist: "Odile Brandt Trio", album: "Live at Night", durationMs: 301_000), in: both)?.file == live.file,
          "the sheet of the same album wins")
    check(ChordMatch.sheet(for: song, in: both)?.file.lastPathComponent == "whatever.cho", "and the studio song keeps its own")

    // Import: the song an exported file goes with.
    let songs = [song, TrackKey(id: "2", title: "Night Signal", artist: "Kestrel Bay", album: "Midnight Arcade", durationMs: 212_000)]
    check(ChordMatch.song(title: "Night Signal (Chords)", artist: "Kestrel Bay", in: songs)?.id == "2", "(Chords) in brackets does not stand in the way")
    check(ChordImport.clean("Night Signal (Chords)") == "Night Signal" && ChordImport.clean("Night Signal Chords") == "Night Signal", "Chords is taken off a title")
    check(ChordMatch.song(title: "Night Signal", artist: "Kestrel Bay", in: songs)?.id == "2", "an exported sheet finds its song")

    let named = ChordImport.read(name: "Kestrel Bay - Night Signal.txt", text: "[Verse]\nAm      F\nNight signal calling")
    check(named.first?.title == "Night Signal" && named.first?.artist == "Kestrel Bay", "title and artist from the file name")
    let headed = ChordImport.read(name: "export 12.txt", text: "Blue Hour Chords by Odile Brandt Trio\n\nG    D\nThe streetlights hum")
    check(headed.first?.title == "Blue Hour" && headed.first?.artist == "Odile Brandt Trio", "title and artist from the head of a copied page")
    let json = """
    [{"song_name": "Blue Hour", "artist_name": "Odile Brandt Trio", "capo": 2, "tab_view": {"wiki_tab": {"content": "[tab][ch]G[/ch]   [ch]D[/ch]\\nThe streetlights hum[/tab]"}}},
     {"title": "Night Signal (Chords)", "artist": "Kestrel Bay", "content": "[Am]Night [F]signal"}]
    """
    let list = ChordImport.read(name: "my tabs.json", text: json)
    check(list.count == 2, "a JSON list holds several sheets")
    check(list.first?.title == "Blue Hour" && list.first?.sheet.capo == 2 && list.first?.sheet.chords == ["G", "D"], "UG's JSON with its markup")
    check(list.last?.title == "Night Signal" && list.last?.sheet.chords == ["Am", "F"], "a plain JSON object with ChordPro")
    let links = ChordImport.read(name: "tabs.json", text: "[{\"artist\": \"Kestrel Bay\", \"song\": \"Night Signal\", \"url\": \"https://example.com/tab/1\"}]")
    check(links.count == 1 && links.first?.onlyLink == true && links.first?.title == "Night Signal", "a saved-tabs list without chords is recognised as only links")

    // A big import: hundreds of files into a library of a thousand songs, quickly, each with its song.
    let many = FileManager.default.temporaryDirectory.appendingPathComponent("chord-import-\(UUID().uuidString)")
    let into = ChordLibrary(folder: many.appendingPathComponent("library"))
    defer { try? FileManager.default.removeItem(at: many) }
    try? FileManager.default.createDirectory(at: many, withIntermediateDirectories: true)
    var thousand = (0..<1000).map { TrackKey(id: "\($0)", title: "Made Up Song \($0)", artist: "Band \($0 % 40)", album: "Album \($0 % 90)", durationMs: 200_000 + $0) }
    thousand.append(song)
    for n in 0..<300 {
        let text = "Made Up Song \(n * 3) Chords by Band \((n * 3) % 40)\n\n[Verse]\nG        D\nA line of made up words \(n)\n"
        try? Data(text.utf8).write(to: many.appendingPathComponent("tab \(n).txt"))
    }
    let started = Date()
    let outcomes = ChordImport.run([many], into: into, songs: thousand)
    let took = Date().timeIntervalSince(started)
    check(outcomes.count == 300 && outcomes.allSatisfy { $0.problem == nil }, "300 exported sheets all find their song")
    check(into.load().count == 300, "and are all in the library")
    check(took < 5, "a big import takes seconds, not minutes (took \(String(format: "%.2f", took)) s)")
    print("big import: 300 files into 1001 songs in \(String(format: "%.2f", took)) s")
}
