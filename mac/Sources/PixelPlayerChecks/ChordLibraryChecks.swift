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

    // Versions: saving over, removing and restoring keep what was there; nothing is lost.
    let vault = FileManager.default.temporaryDirectory.appendingPathComponent("chord-versions-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: vault) }
    let kept = ChordLibrary(folder: vault)
    let start = Date(timeIntervalSince1970: 1_764_500_000)
    guard let blue = try? kept.save(ChordPro.parse("[G]First version"), for: song) else { check(false, "a first save"); return }
    check(kept.versions.list(for: blue).isEmpty, "a new file has no versions yet")
    try? kept.write(ChordPro.format(ChordMatch.forSong(ChordPro.parse("[D]Second version"), song)), to: blue, now: start)
    check(kept.versions.list(for: blue).count == 1, "saving over keeps the old text as a version")
    check(kept.versions.list(for: blue).first.flatMap { try? String(contentsOf: $0.file, encoding: .utf8) }?.contains("[G]First version") == true,
          "the version holds the old chords")
    check(kept.versions.list(for: blue).first?.file.deletingLastPathComponent().lastPathComponent == "Odile Brandt Trio, Blue Hour",
          "versions sit in .versies/<file name without .cho>")
    check(kept.versions.list(for: blue).first?.file.path.contains("/.versies/") == true, "in a folder that starts with a dot")
    check(kept.load().count == 1, "the reader of the chords folder passes the versions by")
    try? kept.write((try? String(contentsOf: blue, encoding: .utf8)) ?? "", to: blue, now: start.addingTimeInterval(1))
    check(kept.versions.list(for: blue).count == 1, "saving the same text makes no version")
    if let first = kept.versions.list(for: blue).last { try? kept.restore(first, to: blue, now: start.addingTimeInterval(2)) }
    check((try? String(contentsOf: blue, encoding: .utf8))?.contains("[G]First version") == true, "restoring brings the old chords back")
    check(kept.versions.list(for: blue).count == 2, "and keeps the text from before the restore as a version too")
    try? kept.remove(blue, now: start.addingTimeInterval(3))
    check(!FileManager.default.fileExists(atPath: blue.path) && kept.versions.list(for: blue).count == 3, "removing keeps the last text as a version")
    // Two in one second: both kept, the later one first.
    let same = start.addingTimeInterval(10)
    _ = try? kept.versions.keep("one", of: blue, now: same)
    _ = try? kept.versions.keep("two", of: blue, now: same)
    check(kept.versions.list(for: blue).first.flatMap { try? String(contentsOf: $0.file, encoding: .utf8) } == "two", "two versions in one second: the later one is newest")
    // At most a hundred per song: the oldest go.
    for n in 0..<110 { _ = try? kept.versions.keep("text \(n)", of: blue, now: start.addingTimeInterval(100 + Double(n))) }
    let all = kept.versions.list(for: blue)
    check(all.count == ChordVersions.limit, "at most \(ChordVersions.limit) versions per song")
    check(all.first.flatMap { try? String(contentsOf: $0.file, encoding: .utf8) } == "text 109", "the newest stay")
    check(ChordVersions.name(for: start).hasSuffix(".cho") && ChordVersions.date(of: ChordVersions.name(for: start)) == start, "the name is the date and time, read back the same")
    check(kept.versions.files().map(\.lastPathComponent) == ["Odile Brandt Trio, Blue Hour.cho"], "the files that have versions, also a removed one")

    // Capo and transposition shared between devices: each writes its own file, the newest change per song wins.
    let shared = FileManager.default.temporaryDirectory.appendingPathComponent("chord-play-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: shared) }
    let night = PlayStates.key(artist: "Kestrel Bay", title: "Night Signal")
    check(night == "kestrel bay|night signal", "a song's key is its folded artist and title")
    check(PlayStates.fileName(device: "Maruks MacBook Pro", id: "3f2a9c") == "speelstand-Maruks-MacBook-Pro-3f2a9c.json", "the file is named after the device")
    try? PlayStates.write([night: .init(capo: 2, transpose: 0, changed: 1000)], device: "Mac", id: "aaaaaa", folder: shared)
    try? PlayStates.write([night: .init(capo: 0, transpose: -2, changed: 2000)], device: "Phone", id: "bbbbbb", folder: shared)
    check(PlayStates.read(folder: shared)[night] == .init(capo: 0, transpose: -2, changed: 2000), "the newest change of any device wins")
    try? PlayStates.write([night: .init(capo: 3, transpose: 1, changed: 3000)], device: "Mac", id: "aaaaaa", folder: shared)
    check(PlayStates.read(folder: shared)[night]?.capo == 3, "a newer change on the first device wins again")
    let files = (try? FileManager.default.contentsOfDirectory(atPath: shared.appendingPathComponent(".spotcopy").path)) ?? []
    check(files.count == 2, "one file per device, in .spotcopy")
    check(ChordLibrary(folder: shared).load().isEmpty, "the reader of the chords folder passes them by")
    let simple: [String: PlayStates.State] = ["a|b": .init(capo: 2, transpose: 0, simplify: true, changed: 5), "c|d": .init(capo: nil, transpose: 1, changed: 6)]
    check(PlayStates.decode(PlayStates.encode(simple, device: "X")) == simple, "Simplify is kept per song")
    let older = Data("{\"songs\": {\"a|b\": {\"transpose\": 1, \"changed\": 5}}}".utf8)
    check(PlayStates.decode(older)["a|b"]?.simplify == false, "a file from before has it off")
    let roundTrip = PlayStates.decode(PlayStates.encode(["a|b": .init(capo: nil, transpose: 4, changed: 5)], device: "X"))
    check(roundTrip["a|b"] == .init(capo: nil, transpose: 4, changed: 5), "a song without its own capo keeps none")
    toolMadeChecks()
    previewEditChecks()
}

/// Chords edited in the preview: renamed, taken away, added on a word or inside one, moved, and the words untouched.
private func previewEditChecks() {
    let sheet = ChordPro.parse("{title: Dive}\nWhite skirt and [D]a collared shirt\nIf [A]she takes a swing at me it's [E]gonna hurt\n[E] [D] [A] [E]")
    let first = sheet.lines[0]
    check(first.chordPlaces.map(\.at) == [16] && first.chordPlaces.map(\.chord) == ["D"], "a chord's place is counted in the words")
    check(first.renamingChord(0, to: "Dsus4").chords == ["Dsus4"] && first.renamingChord(0, to: "Dsus4").text == first.text, "renamed, the words stay")
    let removed = first.removingChord(0)
    check(removed.chords.isEmpty && removed.text == first.text && removed.parts.count == 1, "taken away, its words join the words before")
    let added = first.addingChord("G", at: 0)
    check(added.chordPlaces.map(\.at) == [0, 16] && added.text == first.text, "added at the start of the line")
    let inside = first.addingChord("C", at: 8)
    check(inside.chordPlaces.map(\.at) == [8, 16] && inside.chordPlaces.map(\.chord) == ["C", "D"] && inside.text == first.text, "added inside the words, in order")
    check(first.addingChord("Em", at: 16).chords == ["Em"], "added where a chord is, it replaces that one")
    check(first.addingChord("G", at: 99).chordPlaces.last?.at == first.text.count, "past the end, it goes at the end")
    let moved = sheet.movingChord(line: 1, 0, toLine: 1, at: 13)
    check(moved.lines[1].chordPlaces.map(\.at) == [13, 32] && moved.lines[1].text == sheet.lines[1].text, "moved within its line")
    let across = sheet.movingChord(line: 2, 1, toLine: 0, at: 0)
    check(sheet.lines[2].kind == .chords && across.lines[0].chords == ["D", "D"] && across.lines[2].chords == ["E", "A", "E"],
          "moved from a line of chords to a line of words")
    let back = ChordPro.parse(ChordPro.format(inside.chords.isEmpty ? sheet : sheet.changingLine(0) { _ in inside }))
    check(back.lines[0] == inside, "an edited line comes back the same from the text it is saved as")
}

/// Sheets the chord tool made (Generate chords, or its own runs): marked, a real sheet goes first, and approving takes
/// the tool's lines away and keeps the old text.
private func toolMadeChecks() {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("chord-auto-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: folder) }
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let library = ChordLibrary(folder: folder)
    let made = "# automatisch gemaakt\n# zekerheid 84% (twee herkenners eens)\n{title: Dive}\n{artist: Almost Monday}\n\n[C]Take a [G]dive\n"
    let file = folder.appendingPathComponent("Almost Monday, Dive (automatisch).cho")
    try? Data(made.utf8).write(to: file)
    check(ChordLibrary.isAuto(made) && ChordLibrary.isAuto("\u{FEFF}" + made), "the tool's mark is seen, also after a BOM")
    check(!ChordLibrary.isAuto("{title: Dive}\n# automatisch gemaakt"), "only as the first line")
    let entries = library.load()
    check(entries.count == 1 && entries.first?.auto == true && entries.first?.sheet.chords == ["C", "G"], "a made sheet reads as made, with its chords")
    let dive = TrackKey(id: "d", title: "Dive", artist: "Almost Monday", album: "", durationMs: 72_000)
    let own = ChordLibrary.Entry(file: folder.appendingPathComponent("own.cho"), sheet: ChordPro.parse("{title: Dive}\n{artist: Almost Monday}\n[Am]Own"))
    check(ChordMatch.best(for: dive, in: entries + [own])?.file == own.file, "a real sheet goes before one the tool made")
    check(ChordMatch.best(for: dive, in: entries)?.file == file, "on its own the made sheet is the song's")
    try? library.approve(file)
    let text = (try? String(contentsOf: file, encoding: .utf8)) ?? ""
    check(text.hasPrefix("{title: Dive}") && !text.contains("#") && text.contains("[C]Take a [G]dive"), "approving takes the tool's lines away, the rest stays")
    check(library.load().first?.auto == false, "an approved sheet is a real one")
    check(library.versions.list(for: file).count == 1, "what the tool wrote is kept as a version")
    check(ChordLibrary.approved(text) == nil, "a real sheet has nothing to approve")
}
