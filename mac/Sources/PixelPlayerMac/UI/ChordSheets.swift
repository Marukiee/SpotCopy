import SwiftUI
import PixelPlayerKit

/// Add chords to one song: paste a sheet from Ultimate Guitar (or ChordPro), see it converted beside it, and how
/// well it follows the lyrics, then save.
struct AddChordsSheet: View {
    let song: Song
    @State var text: String
    @State var lyrics: Lyrics?
    let onClose: () -> Void
    /// The text beside the preview: at first only for chords still to be pasted; a sheet opens as its preview, where the
    /// chords are edited (Mark, 2026-12-02: "dat ik gewoon de preview zie").
    @State private var showText: Bool?

    private func modeChip(_ title: String, chosen: Bool, action: @escaping () -> Void) -> some View {
        Text(title)
            .font(.mix(13))
            .foregroundStyle(chosen ? Color.black : Color.primary)
            .padding(.horizontal, 12)
            .frame(height: 30)
            .background(Capsule().fill(chosen ? AnyShapeStyle(Color.white) : AnyShapeStyle(Color.primary.opacity(0.1))))
            .contentShape(Capsule())
            .onTapGesture { withAnimation(Motion.fade) { action() } }
    }

    var body: some View {
        let sheet = ChordText.sheet(from: text)
        let textShown = showText ?? sheet.isEmpty
        let timeline = ChordTimeline.make(sheet: sheet, lyrics: lyrics, duration: Double(song.seconds))
        VStack(alignment: .leading, spacing: 18) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(ChordsModel.shared.sheet(for: song) == nil ? "Add chords" : "Edit chords").font(.mix(22, .bold))
                    Text("\(song.title) \u{2022} \(song.artist)").font(.mix(13)).foregroundStyle(PP.subdued)
                }
                Spacer()
                // The text beside it, for pasting or editing it all at once.
                HStack(spacing: 8) {
                    modeChip("Preview", chosen: !textShown) { showText = false }
                    modeChip("Text", chosen: textShown) { showText = true }
                }
            }
            HStack(alignment: .top, spacing: 16) {
                if textShown {
                    column("Paste the chords from Ultimate Guitar") {
                        TextEditor(text: $text)
                            .font(.system(size: 12, design: .monospaced))
                            .scrollContentBackground(.hidden)
                            .padding(10)
                    }
                }
                column(sheet.isEmpty ? "Preview" : "Click a word to add a chord, click a chord to change it, drag it to move it") {
                    ScrollView {
                        if sheet.isEmpty {
                            Text("Paste a chord sheet on the left.").font(.mix(14)).foregroundStyle(PP.subdued)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(16)
                        } else {
                            ChordSheetEditor(sheet: sheet, size: textShown ? 15 : 17) { edited in text = ChordPro.format(edited) }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(16)
                        }
                    }
                    .scrollIndicators(.never)
                }
            }
            HStack(spacing: 10) {
                // The capo these chords are written for, set here instead of typed into the text (Mark, 2026-12-02: "een
                // plek waar je dat makkelijk kan aanpassen"); it goes into the text, so Save keeps it.
                let capo = sheet.capo
                ChordStepper(label: capo == 0 ? "No capo" : "Capo", value: capo == 0 ? nil : "\(capo)",
                             widest: [("No capo", nil), ("Capo", "11")],
                             minus: { text = ChordText.settingCapo(max(0, capo - 1), in: text) },
                             plus: { text = ChordText.settingCapo(min(11, capo + 1), in: text) })
                    .help("The capo these chords are written for")
                status(sheet: sheet, timeline: timeline)
                Spacer()
                // Chords that were removed can come back from their history instead of being pasted again.
                if ChordsModel.shared.entry(for: song) == nil, !ChordsModel.shared.versions(for: song).isEmpty {
                    Button("Earlier versions") {
                        onClose()
                        DispatchQueue.main.async { ChordsModel.shared.history = song }
                    }
                    .buttonStyle(.plain).font(.mix(14, .bold)).foregroundStyle(PP.subdued).padding(.horizontal, 12)
                }
                Button("Cancel", action: onClose)
                    .buttonStyle(.plain).font(.mix(14, .bold)).foregroundStyle(PP.subdued)
                    .padding(.horizontal, 12)
                Button {
                    ChordsModel.shared.save(sheet, for: song)
                    onClose()
                } label: {
                    Text("Save").font(.mix(14, .bold)).foregroundStyle(.black)
                        .padding(.horizontal, 28).frame(height: 40)
                        .background(Capsule().fill(sheet.isEmpty ? Color.white.opacity(0.4) : .white))
                }
                .buttonStyle(.plain)
                .disabled(sheet.isEmpty)
            }
        }
        .padding(24)
        .frame(width: 860, height: 580)
        .background(PP.menu)
        .task(id: song.id) {
            guard lyrics == nil, !Library.shared.isSample else { return }
            lyrics = await LyricsLoader.lyrics(for: song)
        }
    }

    private func column<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.mix(12, .bold)).foregroundStyle(PP.subdued)
            content()
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color.white.opacity(0.06)))
        }
    }

    /// What the paste gave: how many sung lines it follows, and the capo it found.
    @ViewBuilder private func status(sheet: ChordSheet, timeline: ChordTimeline) -> some View {
        if sheet.isEmpty {
            EmptyView()
        } else {
            let follows = timeline.synced && timeline.matched > 0
            Image(systemName: follows ? "checkmark.circle.fill" : "info.circle.fill")
                .foregroundStyle(follows ? AnyShapeStyle(PP.primary) : AnyShapeStyle(PP.subdued))
            VStack(alignment: .leading, spacing: 1) {
                Text(follows ? "Follows the lyrics: \(timeline.matched) of \(timeline.sung) lines"
                     : timeline.sung > 0 ? "Only \(timeline.matched) of \(timeline.sung) lines found in the lyrics: the chords scroll with the song"
                     : "No synced lyrics: the chords scroll with the song")
                    .font(.mix(13, .bold))
                Text([sheet.chords.count == 1 ? "1 chord" : "\(sheet.chords.count) chords", sheet.capo > 0 ? "capo \(sheet.capo)" : nil, sheet.key.map { "key \($0)" }]
                    .compactMap { $0 }.joined(separator: " \u{2022} "))
                    .font(.mix(12)).foregroundStyle(PP.subdued)
            }
        }
    }
}

/// What a folder of chord files gave: each file, the song it went with, or why it didn't. A sheet that found no song
/// is kept in the library under its own title, and can be linked to a song by hand here.
struct ChordImportSheet: View {
    struct Item: Identifiable {
        let id = UUID()
        let file: String
        var song: String?
        var problem: String?
        /// The file holds chords but no song by its name was found: picking the song by hand helps.
        var choose = false
        /// Where the unlinked sheet was kept.
        var saved: URL?
    }

    @State var items: [Item]
    let onClose: () -> Void
    @State private var picking: UUID?
    @State private var query = ""

    var body: some View {
        let added = items.filter { $0.problem == nil }.count
        VStack(alignment: .leading, spacing: 18) {
            VStack(alignment: .leading, spacing: 3) {
                Text("Import chords").font(.mix(22, .bold))
                Text("\(added) of \(items.count) added to your chords").font(.mix(13)).foregroundStyle(PP.subdued)
            }
            if let picking, let item = items.first(where: { $0.id == picking }) {
                songPicker(for: item)
            } else {
                ScrollView {
                    VStack(spacing: 0) {
                        // Those that need a look first.
                        ForEach(items.sorted { ($0.problem != nil ? 0 : 1) < ($1.problem != nil ? 0 : 1) }) { item in
                            row(item)
                        }
                    }
                }
                .scrollIndicators(.never)
            }
            HStack {
                Spacer()
                Button {
                    if picking != nil { picking = nil } else { onClose() }
                } label: {
                    Text(picking != nil ? "Back" : "Done").font(.mix(14, .bold)).foregroundStyle(.black)
                        .padding(.horizontal, 28).frame(height: 40)
                        .background(Capsule().fill(.white))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(24)
        .frame(width: 640, height: 520)
        .background(PP.menu)
    }

    private func row(_ item: Item) -> some View {
        HStack(spacing: 14) {
            Image(systemName: item.problem == nil ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                .font(.system(size: 18))
                .foregroundStyle(item.problem == nil ? AnyShapeStyle(PP.primary) : AnyShapeStyle(Color(red: 1, green: 0.65, blue: 0.25)))
            VStack(alignment: .leading, spacing: 2) {
                Text(item.file).font(.mix(14, .bold)).lineLimit(1)
                Text(item.problem ?? item.song ?? "").font(.mix(12)).foregroundStyle(PP.subdued).lineLimit(1)
            }
            Spacer()
            if item.choose, item.saved != nil {
                Button { query = ""; picking = item.id } label: {
                    Text("Choose song").font(.mix(13, .bold))
                        .padding(.horizontal, 14).frame(height: 32)
                        .overlay(Capsule().strokeBorder(Color.white.opacity(0.5)))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 12).frame(height: 56)
        .hoverHighlight(radius: 6)
    }

    /// The library's songs, narrowed by what is typed; a click links the sheet to that song.
    private func songPicker(for item: Item) -> some View {
        let words = TextMatch.fold(query).split(separator: " ")
        let songs = Library.shared.songs.filter { song in
            let text = TextMatch.fold(song.title + " " + song.artist)
            return words.allSatisfy { text.contains($0) }
        }.prefix(200)
        return VStack(alignment: .leading, spacing: 10) {
            Text("Which song are the chords of \(item.file) for?").font(.mix(13, .bold))
            TextField("Search your songs", text: $query)
                .textFieldStyle(.plain).font(.mix(14))
                .padding(.horizontal, 14).frame(height: 36)
                .background(Capsule().fill(PP.field))
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(Array(songs)) { song in
                        Button {
                            if let file = item.saved { ChordsModel.shared.link(file, to: song) }
                            if let k = items.firstIndex(where: { $0.id == item.id }) {
                                items[k].problem = nil
                                items[k].song = "\(song.title) \u{2022} \(song.artist)"
                                items[k].choose = false
                            }
                            picking = nil
                        } label: {
                            HStack(spacing: 12) {
                                CoverArt(album: song.album, radius: 4).frame(width: 36, height: 36)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(song.title).font(.mix(14)).lineLimit(1)
                                    Text(song.artist).font(.mix(12)).foregroundStyle(PP.subdued).lineLimit(1)
                                }
                                Spacer()
                            }
                            .padding(.horizontal, 8).frame(height: 48).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .hoverHighlight(radius: 6)
                    }
                }
            }
            .scrollIndicators(.never)
        }
    }
}

/// A made-up page copied from Ultimate Guitar, for the design shots.
enum ChordSamples {
    static let pasted = """
    Blue Hour Chords by Odile Brandt Trio
    Capo: 2nd fret

    [Intro]
    G  D  Em  C

    [Verse 1]
    G                     D
    The streetlights hum a quiet tune
        Em                    C
    The city folds into the blue
       G                    D
    We wait between the day and night
    Em                 C
    Two coffees going cold

    [Verse 2]
    Am                    F
    Your coat still on the chair
        C        G
    The radio is low
        Am   F       G
    And everything is slow

    [Chorus]
    C              G
    Stay a little longer
      Am                F
    Before the lights come on
    C           G             Am           F
    Here in the blue hour, we don't need a song
    """

}

extension View {
    /// Add chords and the import list, over the main window from wherever they are asked for (the song menu, the File
    /// menu, Settings).
    func chordSheets() -> some View {
        self
            .sheet(isPresented: Binding(get: { ChordsModel.shared.adding != nil }, set: { if !$0 { ChordsModel.shared.adding = nil } })) {
                if let song = ChordsModel.shared.adding {
                    AddChordsSheet(song: song, text: ChordsModel.shared.pasteText,
                                   lyrics: Library.shared.isSample ? sampleTimedLyrics : nil) { ChordsModel.shared.adding = nil }
                        .environment(PlayerModel.shared)
                }
            }
            .sheet(isPresented: Binding(get: { ChordsModel.shared.history != nil }, set: { if !$0 { ChordsModel.shared.history = nil } })) {
                if let song = ChordsModel.shared.history {
                    ChordHistorySheet(song: song) { ChordsModel.shared.history = nil }
                        .environment(PlayerModel.shared)
                }
            }
            .alert("Changed on another device", isPresented: Binding(get: { ChordsModel.shared.notice != nil }, set: { if !$0 { ChordsModel.shared.notice = nil } })) {
                Button("OK") { ChordsModel.shared.notice = nil }
            } message: {
                Text(ChordsModel.shared.notice ?? "")
            }
            .sheet(isPresented: Binding(get: { ChordsModel.shared.imported != nil }, set: { if !$0 { ChordsModel.shared.imported = nil } })) {
                if let items = ChordsModel.shared.imported {
                    ChordImportSheet(items: items) { ChordsModel.shared.imported = nil }
                        .environment(PlayerModel.shared)
                }
            }
    }
}

extension ChordsModel {
    /// The open panel for chord files: files or whole folders, text, ChordPro or JSON.
    func askToImport() {
        let panel = NSOpenPanel()
        panel.title = "Import Chords"
        panel.message = "Choose chord files or a folder of them: text copied from Ultimate Guitar, ChordPro, or JSON from an export."
        panel.canChooseFiles = true
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = true
        panel.prompt = "Import"
        NSApp.activate()
        MainWindow.show(open: nil)
        guard panel.runModal() == .OK else { return }
        importFiles(panel.urls)
    }

    /// The open panel for the chords folder.
    func askForFolder() {
        let panel = NSOpenPanel()
        panel.title = "Chords Folder"
        panel.message = "Choose the folder to keep the chords in. A folder Syncthing shares with your phone gives SpotCopy there the same chords."
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.prompt = "Use Folder"
        guard panel.runModal() == .OK, let url = panel.url else { return }
        choose(folder: url)
    }
}

/// The song's chords as they were: every saved, imported, removed or restored version, newest first, the chords of the
/// one picked beside the list, and a button to put it back (what is there now becomes a version first, so nothing is lost).
struct ChordHistorySheet: View {
    let song: Song
    let onClose: () -> Void
    @State private var picked: URL?

    var body: some View {
        let versions = ChordsModel.shared.versions(for: song)
        let current = ChordsModel.shared.entry(for: song)
        let choice = versions.first { $0.file == picked } ?? versions.first
        let shown = choice.flatMap { try? String(contentsOf: $0.file, encoding: .utf8) }.map(ChordPro.parse)
        VStack(alignment: .leading, spacing: 18) {
            VStack(alignment: .leading, spacing: 3) {
                Text("Chord history").font(.mix(22, .bold))
                Text("\(song.title) \u{2022} \(song.artist)").font(.mix(13)).foregroundStyle(PP.subdued)
            }
            HStack(alignment: .top, spacing: 16) {
                VStack(alignment: .leading, spacing: 8) {
                    Text(versions.count == 1 ? "1 older version" : "\(versions.count) older versions").font(.mix(12, .bold)).foregroundStyle(PP.subdued)
                    ScrollView {
                        VStack(spacing: 2) {
                            ForEach(versions, id: \.file) { version in
                                let on = version.file == choice?.file
                                Button { picked = version.file } label: {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(Self.day(version.date)).font(.mix(14, .bold))
                                        Text(Self.time(version.date)).font(.mix(12)).foregroundStyle(PP.subdued)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(.horizontal, 12).frame(height: 52)
                                    .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(on ? Color.white.opacity(0.1) : .clear))
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    .scrollIndicators(.never)
                }
                .frame(width: 220)
                VStack(alignment: .leading, spacing: 8) {
                    Text(current == nil ? "Chords removed: this version comes back as the song\u{2019}s chords" : "This version").font(.mix(12, .bold)).foregroundStyle(PP.subdued)
                    ScrollView {
                        if let shown {
                            ChordLines(timeline: .untimed(shown), current: nil, size: 15).padding(16)
                        }
                    }
                    .scrollIndicators(.never)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color.white.opacity(0.06)))
                }
            }
            HStack(spacing: 10) {
                Text("Every save keeps the version before it, also on your other devices.").font(.mix(12)).foregroundStyle(PP.subdued)
                Spacer()
                Button("Close", action: onClose)
                    .buttonStyle(.plain).font(.mix(14, .bold)).foregroundStyle(PP.subdued).padding(.horizontal, 12)
                Button {
                    if let choice { ChordsModel.shared.restore(choice, for: song) }
                    onClose()
                } label: {
                    Text("Restore").font(.mix(14, .bold)).foregroundStyle(.black)
                        .padding(.horizontal, 28).frame(height: 40)
                        .background(Capsule().fill(choice == nil ? Color.white.opacity(0.4) : .white))
                }
                .buttonStyle(.plain)
                .disabled(choice == nil)
            }
        }
        .padding(24)
        .frame(width: 820, height: 560)
        .background(PP.menu)
    }

    /// "Today", "Yesterday" or "30 Nov 2026".
    static func day(_ date: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return "Today" }
        if calendar.isDateInYesterday(date) { return "Yesterday" }
        return date.formatted(.dateTime.day().month(.abbreviated).year())
    }

    static func time(_ date: Date) -> String { date.formatted(.dateTime.hour().minute().second()) }
}
