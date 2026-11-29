import SwiftUI
import PixelPlayerKit

/// Add chords to one song: paste a sheet from Ultimate Guitar (or ChordPro), see it converted beside it, and how
/// well it follows the lyrics, then save.
struct AddChordsSheet: View {
    let song: Song
    @State var text: String
    let lyrics: Lyrics?
    let onClose: () -> Void

    var body: some View {
        let sheet = ChordText.sheet(from: text)
        let timeline = ChordTimeline.make(sheet: sheet, lyrics: lyrics, duration: Double(song.seconds))
        VStack(alignment: .leading, spacing: 18) {
            VStack(alignment: .leading, spacing: 3) {
                Text("Add chords").font(.mix(22, .bold))
                Text("\(song.title) \u{2022} \(song.artist)").font(.mix(13)).foregroundStyle(PP.subdued)
            }
            HStack(alignment: .top, spacing: 16) {
                column("Paste the chords from Ultimate Guitar") {
                    TextEditor(text: $text)
                        .font(.system(size: 12, design: .monospaced))
                        .scrollContentBackground(.hidden)
                        .padding(10)
                }
                column("Preview") {
                    ScrollView {
                        if sheet.isEmpty {
                            Text("Paste a chord sheet on the left.").font(.mix(14)).foregroundStyle(PP.subdued)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(16)
                        } else {
                            ChordLines(timeline: .untimed(sheet), current: nil, size: 15)
                                .padding(16)
                        }
                    }
                    .scrollIndicators(.never)
                }
            }
            HStack(spacing: 10) {
                status(sheet: sheet, timeline: timeline)
                Spacer()
                Button("Cancel", action: onClose)
                    .buttonStyle(.plain).font(.mix(14, .bold)).foregroundStyle(PP.subdued)
                    .padding(.horizontal, 12)
                Button(action: onClose) {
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
                Text(follows ? "Follows the lyrics: \(timeline.matched) of \(timeline.sung) lines" : "No synced lyrics: the chords scroll with the song")
                    .font(.mix(13, .bold))
                Text([sheet.chords.count == 1 ? "1 chord" : "\(sheet.chords.count) chords", sheet.capo > 0 ? "capo \(sheet.capo)" : nil, sheet.key.map { "key \($0)" }]
                    .compactMap { $0 }.joined(separator: " \u{2022} "))
                    .font(.mix(12)).foregroundStyle(PP.subdued)
            }
        }
    }
}

/// What a folder of chord files gave: each file, the song it went with, or why it didn't.
struct ChordImportSheet: View {
    struct Item: Identifiable {
        let id = UUID()
        let file: String
        let song: String?
        let problem: String?
        /// The file holds chords but no song by its name was found: picking the song by hand helps.
        var choose = false
    }

    let items: [Item]
    let onClose: () -> Void

    var body: some View {
        let added = items.filter { $0.problem == nil }.count
        VStack(alignment: .leading, spacing: 18) {
            VStack(alignment: .leading, spacing: 3) {
                Text("Import chords").font(.mix(22, .bold))
                Text("\(added) of \(items.count) files added to your chords").font(.mix(13)).foregroundStyle(PP.subdued)
            }
            ScrollView {
                VStack(spacing: 0) {
                    // Those that need a look first.
                    ForEach(items.sorted { ($0.problem != nil ? 0 : 1) < ($1.problem != nil ? 0 : 1) }) { item in
                        row(item)
                    }
                }
            }
            .scrollIndicators(.never)
            HStack {
                Spacer()
                Button(action: onClose) {
                    Text("Done").font(.mix(14, .bold)).foregroundStyle(.black)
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
            if item.choose {
                Button {} label: {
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
}

/// Made-up sheets for the design shots: a page copied from Ultimate Guitar, and what a folder import reports.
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

    static let imported: [ChordImportSheet.Item] = [
        .init(file: "Blue Hour.txt", song: "Blue Hour \u{2022} Odile Brandt Trio", problem: nil),
        .init(file: "Night Signal (Chords).txt", song: "Night Signal \u{2022} Kestrel Bay", problem: nil),
        .init(file: "Paper Boats.txt", song: nil, problem: "No song called \u{201C}Paper Boats\u{201D} by Juniper Vale in your library", choose: true),
        .init(file: "Low Sun.json", song: "Low Sun \u{2022} Ferro & June", problem: nil),
        .init(file: "Harbour Lights tab.txt", song: nil, problem: "Only tablature, no chords"),
        .init(file: "Wildflower Morning.txt", song: "Wildflower Morning \u{2022} Juniper Vale", problem: nil),
        .init(file: "Copper Moon.txt", song: "Copper Moon \u{2022} Ruby Ash", problem: nil),
    ]
}
