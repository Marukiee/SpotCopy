import SwiftUI
import PixelPlayerKit

/// The preview of Edit chords, where the chords are edited as they stand (Mark, 2026-12-02: "dat ik vanuit daar de chords
/// kan editen"): a click on a word puts a chord there (on the letter clicked), a click on a chord renames or removes it,
/// and a chord dragged onto another word moves there. The words never change; every edit goes into the text, so Save
/// keeps it.
struct ChordSheetEditor: View {
    let sheet: ChordSheet
    let size: CGFloat
    let apply: (ChordSheet) -> Void

    /// The chord being named: a new one at a place, or one already there.
    @State private var editing: Target?
    @State private var dragging: Held?
    @State private var dragAt: CGPoint = .zero
    /// Where each word stands, to find the word a chord is dropped on.
    @State private var words: [WordKey: CGRect] = [:]

    struct Target: Equatable {
        var line: Int
        var at: Int
        /// The chord already there (its place among the line's chords), or nil for a new one.
        var n: Int?
    }

    struct Held: Equatable {
        var line: Int
        var n: Int
        var name: String
    }

    struct WordKey: Hashable {
        var line: Int
        var start: Int
        var length: Int
    }

    private var chordSize: CGFloat { ChordLyricStyle.chordSize(size) }
    static let space = "chordeditor"

    var body: some View {
        VStack(alignment: .leading, spacing: size * 0.55) {
            ForEach(sheet.lines.indices, id: \.self) { i in
                let line = sheet.lines[i]
                switch line.kind {
                case .words: wordsLine(line, i)
                case .chords: chordsLine(line, i)
                default: ChordRow(line: line, size: size, state: .now, tabChars: ChordLyrics.tabChars(.untimed(sheet)))
                }
            }
        }
        .coordinateSpace(name: Self.space)
        // The chord being dragged, under the pointer.
        .overlay(alignment: .topLeading) {
            if let dragging {
                Text(dragging.name).font(.mix(chordSize, .bold)).foregroundStyle(PP.primary).fixedSize()
                    .padding(.horizontal, 6).padding(.vertical, 2)
                    .background(Capsule().fill(Color(hex: 0x3E3E3E)))
                    .position(dragAt)
                    .allowsHitTesting(false)
            }
        }
    }

    // MARK: Lines

    private func wordsLine(_ line: ChordSheet.Line, _ index: Int) -> some View {
        let words = EditWords.split(line)
        let hasChords = !line.chords.isEmpty
        let target = dropTarget
        return FlowLayout(spacing: size * 0.26, lineSpacing: size * 0.12) {
            ForEach(words.indices, id: \.self) { w in
                let word = words[w]
                let key = WordKey(line: index, start: word.start, length: word.length)
                WordView(word: word, size: size, chordSize: chordSize, showChordRow: hasChords || editing?.line == index,
                         lit: target?.line == index && target?.word == key,
                         chordView: { piece, chord in chordView(chord.name, line: index, n: chord.n, at: piece.start) },
                         onTap: { fraction in
                             let at = word.length == 0 ? word.start : word.start + min(word.length - 1, max(0, Int(fraction * Double(word.length))))
                             // A click on the place of a chord edits that chord.
                             let there = line.chordPlaces.firstIndex { $0.at == at }
                             editing = Target(line: index, at: at, n: there)
                         })
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { self.words[key] = $0 }
                    .popover(isPresented: popoverBinding(line: index, range: word.start..<max(word.start + 1, word.start + word.length), newOnly: true),
                             arrowEdge: .top) { namer }
            }
        }
    }

    private func chordsLine(_ line: ChordSheet.Line, _ index: Int) -> some View {
        let places = line.chordPlaces
        let mark = line.repeatMark
        return FlowLayout(spacing: chordSize * 0.9, lineSpacing: 4) {
            ForEach(places.indices, id: \.self) { n in
                chordView(places[n].chord, line: index, n: n, at: places[n].at)
            }
            if let mark {
                Text(mark).font(.mix((chordSize * 0.72).rounded(), .bold)).foregroundStyle(.tertiary).padding(.top, chordSize * 0.2)
            }
        }
    }

    // MARK: A chord

    private func chordView(_ name: String, line: Int, n: Int, at: Int) -> some View {
        ChordChip(name: name, font: .mix(chordSize, .bold), held: dragging?.line == line && dragging?.n == n,
                  editing: editing == Target(line: line, at: at, n: n))
            .onTapGesture { editing = Target(line: line, at: at, n: n) }
            .gesture(
                DragGesture(minimumDistance: 4, coordinateSpace: .named(Self.space))
                    .onChanged { value in
                        if dragging == nil { dragging = Held(line: line, n: n, name: name) }
                        dragAt = value.location
                    }
                    .onEnded { _ in drop() }
            )
            .popover(isPresented: Binding(get: { editing == Target(line: line, at: at, n: n) }, set: { if !$0 { editing = nil } }),
                     arrowEdge: .top) { namer }
            .help("Click to change, drag to move")
    }

    /// Where a dragged chord would land: the word under the pointer (its chord room above it counts), and the letter.
    private var dropTarget: (line: Int, word: WordKey, at: Int)? {
        guard dragging != nil else { return nil }
        for (key, frame) in words where frame.insetBy(dx: -3, dy: -2).contains(dragAt) {
            let fraction = frame.width > 0 ? (dragAt.x - frame.minX) / frame.width : 0
            let at = key.start + min(max(0, key.length - 1), max(0, Int(fraction * Double(key.length))))
            return (key.line, key, at)
        }
        return nil
    }

    private func drop() {
        defer { dragging = nil }
        guard let held = dragging, let target = dropTarget else { return }
        apply(sheet.movingChord(line: held.line, held.n, toLine: target.line, at: target.at))
    }

    /// The popover of a new chord hangs on its word; one already there hangs on its chord.
    private func popoverBinding(line: Int, range: Range<Int>, newOnly: Bool) -> Binding<Bool> {
        Binding(get: {
            guard let editing, editing.line == line, editing.n == nil else { return false }
            return range.contains(editing.at)
        }, set: { if !$0 { editing = nil } })
    }

    // MARK: Naming

    @ViewBuilder private var namer: some View {
        if let editing {
            let current = editing.n.flatMap { n in sheet.lines[editing.line].chordPlaces.indices.contains(n) ? sheet.lines[editing.line].chordPlaces[n].chord : nil }
            ChordNamer(current: current, used: usedChords, onDone: { name in
                guard let name else { self.editing = nil; return }
                if let n = editing.n {
                    apply(sheet.changingLine(editing.line) { name.isEmpty ? $0.removingChord(n) : $0.renamingChord(n, to: name) })
                } else if !name.isEmpty {
                    apply(sheet.changingLine(editing.line) { $0.addingChord(name, at: editing.at) })
                }
                self.editing = nil
            })
        }
    }

    /// The sheet's chords, in the order they first come, for one click.
    private var usedChords: [String] {
        var seen = Set<String>()
        return sheet.lines.flatMap(\.chords).filter { seen.insert($0).inserted }
    }
}

/// A word of a line in the editor, in its pieces (cut where a chord stands inside it), with the chord row over it.
private struct WordView<Chord: View>: View {
    let word: EditWords.Word
    let size: CGFloat
    let chordSize: CGFloat
    let showChordRow: Bool
    let lit: Bool
    let chordView: (EditWords.Piece, (n: Int, name: String)) -> Chord
    let onTap: (Double) -> Void
    @LocalState private var hovering = false

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            ForEach(word.pieces.indices, id: \.self) { p in
                let piece = word.pieces[p]
                VStack(alignment: .leading, spacing: 0) {
                    if showChordRow {
                        Group {
                            if let chord = piece.chord {
                                chordView(piece, chord).padding(.trailing, chordSize * 0.4)
                            } else {
                                Text(" ").font(.mix(chordSize, .bold)).fixedSize()
                            }
                        }
                        .frame(height: ChordEditorMetrics.chordRow(chordSize), alignment: .bottomLeading)
                        .padding(.bottom, 3 * size / 20.7)
                    }
                    Text(piece.text.isEmpty ? " " : piece.text)
                        .font(.mix(size, .bold))
                        .foregroundStyle(.primary)
                        .fixedSize()
                }
            }
        }
        // Under the pointer (and as a place to drop a chord) the word is lit, as Spotify lights a row.
        .background(alignment: .bottom) {
            RoundedRectangle(cornerRadius: 4, style: .continuous)
                .fill(Color.primary.opacity(lit ? 0.18 : hovering ? 0.08 : 0))
                .frame(height: size * 1.35)
                .padding(.horizontal, -3)
        }
        .contentShape(Rectangle())
        .onHover { hovering = $0 && !Debug.active }
        .gesture(SpatialTapGesture().onEnded { value in
            onTap(value.location.x / max(1, widthForTap))
        })
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { widthForTap = $0 }
        .help("Click to put a chord here")
    }

    @LocalState private var widthForTap: CGFloat = 1
}

/// A chord in the editor: its name, lit under the pointer and while it is being named; faint while it is dragged.
private struct ChordChip: View {
    let name: String
    let font: Font
    let held: Bool
    let editing: Bool
    @LocalState private var hovering = false

    var body: some View {
        Text(name)
            .font(font)
            .foregroundStyle(editing || hovering ? AnyShapeStyle(PP.primary) : AnyShapeStyle(.primary))
            .fixedSize()
            .padding(.horizontal, 3)
            .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill(Color.primary.opacity(editing ? 0.14 : hovering ? 0.08 : 0)))
            .padding(.horizontal, -3)
            .opacity(held ? 0.3 : 1)
            .contentShape(Rectangle())
            .onHover { hovering = $0 && !Debug.active }
    }
}

/// Naming a chord: type it (Return keeps it), or pick one the sheet already has; Remove takes it away.
private struct ChordNamer: View {
    let current: String?
    let used: [String]
    let onDone: (String?) -> Void
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            TextField(current == nil ? "Add a chord" : "Chord", text: $text)
                .textFieldStyle(.plain)
                .font(.mix(15, .bold))
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color.white.opacity(0.08)))
                .focused($focused)
                .onSubmit { onDone(Self.clean(text)) }
            if !used.isEmpty {
                ChipRow(spacing: 6) {
                    ForEach(used.prefix(12), id: \.self) { chord in
                        Text(chord).font(.mix(13, .bold)).fixedSize()
                            .foregroundStyle(chord == current ? Color.black : Color.primary)
                            .padding(.horizontal, 10).frame(height: 26)
                            .background(Capsule().fill(chord == current ? AnyShapeStyle(Color.white) : AnyShapeStyle(Color.white.opacity(0.1))))
                            .contentShape(Capsule())
                            .onTapGesture { onDone(chord) }
                    }
                }
            }
            if current != nil {
                Button { onDone("") } label: {
                    Label("Remove chord", systemImage: "trash").font(.mix(13, .bold)).foregroundStyle(PP.subdued)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(14)
        .frame(width: 260)
        .onAppear {
            text = current ?? ""
            DispatchQueue.main.async { focused = true }
        }
    }

    /// What was typed as a chord name: no brackets or spaces.
    static func clean(_ text: String) -> String {
        String(text.filter { !"[] \t".contains($0) })
    }
}

enum ChordEditorMetrics {
    /// One line of chords in their letter: the room over each word of a line.
    @MainActor static func chordRow(_ chordSize: CGFloat) -> CGFloat {
        let font: CTFont = FontStore.shared.font(size: chordSize, weight: .bold) ?? (NSFont.systemFont(ofSize: chordSize, weight: .bold) as CTFont)
        return ceil(CTFontGetAscent(font) + CTFontGetDescent(font) + CTFontGetLeading(font))
    }
}

/// A line's words with where each starts in the text, cut where a chord stands inside a word, each chord with its place
/// among the line's chords. A chord over a space goes with the next word; two chords before the same letter: the first
/// stands alone (as the preview shows them).
enum EditWords {
    struct Piece {
        var text: String
        var start: Int
        var chord: (n: Int, name: String)?
    }

    struct Word {
        var start: Int
        var pieces: [Piece]
        var length: Int { pieces.reduce(0) { $0 + $1.text.count } }
    }

    static func split(_ line: ChordSheet.Line) -> [Word] {
        let characters = Array(line.text)
        let places = line.chordPlaces
        var next = 0
        var pending: [(n: Int, name: String)] = []
        var words: [Word] = []
        var word: Word?
        func flush() { if let done = word { words.append(done); word = nil } }
        for i in characters.indices {
            while next < places.count, places[next].at <= i { pending.append((next, places[next].chord)); next += 1 }
            if characters[i] == " " { flush(); continue }
            if let chord = pending.last {
                if pending.count > 1 {
                    flush()
                    for alone in pending.dropLast() { words.append(Word(start: i, pieces: [Piece(text: "", start: i, chord: alone)])) }
                }
                pending = []
                if word == nil { word = Word(start: i, pieces: []) }
                word?.pieces.append(Piece(text: String(characters[i]), start: i, chord: chord))
            } else if word == nil {
                word = Word(start: i, pieces: [Piece(text: String(characters[i]), start: i, chord: nil)])
            } else {
                if var current = word {
                    current.pieces[current.pieces.count - 1].text.append(characters[i])
                    word = current
                }
            }
        }
        flush()
        while next < places.count { pending.append((next, places[next].chord)); next += 1 }
        for alone in pending { words.append(Word(start: characters.count, pieces: [Piece(text: "", start: characters.count, chord: alone)])) }
        return words
    }
}
