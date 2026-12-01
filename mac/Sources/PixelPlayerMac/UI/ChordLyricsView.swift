import SwiftUI
import QuartzCore
import PixelPlayerKit

// Chords over the lyrics' own lines (Mark, 2026-11-30: "zorg dat je nergens een duidelijke overgang ziet"): with synced
// lyrics the lines stay exactly where they are when the chords are switched on. Room opens above each row of words and
// the chords come into it, over the letter they are played on; part names and lines of only chords open between the
// lines. Nothing crossfades. How far the chords are in (`ChordsModel.reveal`, 0 to 1) is set frame by frame by a clock,
// not by a SwiftUI animation, so every view reads a plain number and the line sung now can be held in place each frame.
// The same rules as Android (ChordsUi.kt and More.kt, since a45f020).

/// The sizes of the chords over the lyrics, from the size of the words: in the same proportion as on the phone (chord
/// 15 and room 20 to words of 20.7), where smaller chords read too small on the line sung now (Mark, 2026-11-30). The
/// sheet's own chords use the same size.
enum ChordLyricStyle {
    static func chordSize(_ size: CGFloat) -> CGFloat { (size * 15 / 20.7).rounded() }
    /// The room above each row of words when the chords are in: a little more than the chords are high, so there is air
    /// between a chord and its word (24 on the phone since 2026-12-01, was 20).
    static func room(_ size: CGFloat) -> CGFloat { (size * 24 / 20.7).rounded() }
}

/// Calls a step on every frame of the screen for a while, with how far along it is (0 to 1).
@MainActor
final class FrameClock: NSObject {
    private var link: CADisplayLink?
    private var start: CFTimeInterval = 0
    private var duration: Double = 0
    private var step: ((Double) -> Void)?

    func run(duration: Double, _ step: @escaping (Double) -> Void) {
        stop()
        guard duration > 0, let link = NSScreen.main?.displayLink(target: self, selector: #selector(tick(_:))) else {
            step(1)
            return
        }
        self.duration = duration
        self.step = step
        start = CACurrentMediaTime()
        link.add(to: .main, forMode: .common)
        self.link = link
        step(0)
    }

    func stop() {
        link?.invalidate()
        link = nil
        step = nil
    }

    @objc private func tick(_ link: CADisplayLink) {
        let t = min(1, (CACurrentMediaTime() - start) / duration)
        let step = self.step
        if t >= 1 { stop() }
        step?(t)
    }
}

// MARK: Rows between the lines

/// The room above a lyric line's first row of words, where its chords come in: nothing while the chords are off.
struct ChordRoom: View {
    let size: CGFloat

    var body: some View {
        Color.clear.frame(height: ChordLyricStyle.room(size) * ChordsModel.shared.reveal)
    }
}

/// What only the sheet has, before or after a lyric line: a part's name, a line of only chords, tab, a line the lyrics
/// don't have. It opens from nothing as the chords come in and closes as they go. An intro or a line of only chords
/// lights up in its turn (`lit`), as the line sung now does.
struct ChordExtraRows: View {
    let extras: [ChordLyrics.Extra]
    /// The lyric line they go with, and whether they come after it (the last line) rather than before it.
    let line: Int
    var after = false
    let size: CGFloat
    /// Before the line sung now (or the line itself): faded as the lines already sung.
    let sung: Bool
    /// The time of the row played now, when it is one of these: every row with that time lights up with it (a tab's
    /// lines share one time).
    var litTime: Double? = nil
    /// The longest tab line of the sheet, for the one size all its tab lines share.
    var tabChars = 0

    var body: some View {
        if !extras.isEmpty {
            let k = ChordsModel.shared.reveal
            GrowLayout(progress: k) {
                VStack(alignment: .leading, spacing: size * 0.3) {
                    ForEach(extras.indices, id: \.self) { n in
                        let lit = litTime != nil && extras[n].time == litTime
                        ChordRow(line: extras[n].line, time: extras[n].time, size: size,
                                 state: lit ? .now : sung ? .sung : .coming, playing: lit, tabChars: tabChars)
                            .id(ChordLyrics.RowSpot(line: line, after: after, index: n))
                    }
                }
                .padding(after ? .top : .bottom, size * 0.4)
            }
            .opacity(k * k)
            .allowsHitTesting(k >= 1)
        }
    }
}

// MARK: A lyric line with its chords

/// What a view in a lyric line with chords is: the space measured between words, a piece of a word (the words split
/// where a chord falls inside one), or a chord over a piece.
enum ChordFlowRole: Equatable {
    case space
    case piece(word: Int)
    /// Over the start of piece `piece`, or after its end (`end`); a little further after the line's last word (`last`).
    case chord(piece: Int, end: Bool, last: Bool)
}

struct ChordFlowKey: LayoutValueKey {
    static let defaultValue = ChordFlowRole.space
}

/// A lyric line with its chords over it: the line's words as the lyrics show them (same size, wrapping and place), the
/// room above its second and later rows of words opening as the chords come in (the room above the first row is the
/// `ChordRoom` before it), and the chords in that room. Each chord is a real chord name, so the pointer on it shows how to
/// play it.
struct ChordLyricText: View {
    let text: String
    let chords: [ChordLyrics.Placed]
    let size: CGFloat
    let color: AnyShapeStyle
    let chordStyle: AnyShapeStyle

    var body: some View {
        let k = ChordsModel.shared.reveal
        let flow = ChordFlow.make(text, chords: chords)
        let chordSize = ChordLyricStyle.chordSize(size)
        let room = ChordLyricStyle.room(size)
        ChordLineLayout(room: room * k, full: room, gap: (chordSize * 0.4).rounded()) {
            Text(verbatim: " ")
                .font(.mix(size, .bold))
                .fixedSize()
                .hidden()
                .layoutValue(key: ChordFlowKey.self, value: .space)
            ForEach(flow.pieces.indices, id: \.self) { p in
                Text(verbatim: flow.pieces[p].text)
                    .font(.mix(size, .bold))
                    .foregroundStyle(color)
                    .fixedSize()
                    // The line takes the pointer and clicks, as a plain lyric line does; only the chords take their own.
                    .allowsHitTesting(false)
                    .layoutValue(key: ChordFlowKey.self, value: .piece(word: flow.pieces[p].word))
            }
            if k > 0 {
                ForEach(flow.spots.indices, id: \.self) { s in
                    ChordName(name: flow.spots[s].chord, font: .mix(chordSize, .bold), style: chordStyle)
                        .opacity(k * k)
                        .layoutValue(key: ChordFlowKey.self,
                                     value: .chord(piece: flow.spots[s].piece, end: flow.spots[s].end, last: flow.spots[s].last))
                }
            }
        }
    }
}

/// Lays out a lyric line's words as text wraps (a word goes to the next row when it doesn't fit), with `room` above
/// every row but the first, and its chords in the upper part of the room above their row (`full` is the room when open, so a
/// chord comes down with its words while the room grows). Two chords never overlap: the later one moves right; the words
/// never move for them. The chords take no room of their own.
struct ChordLineLayout: Layout {
    var room: CGFloat
    var full: CGFloat
    var gap: CGFloat

    private struct Arranged {
        var frames: [CGRect] = []
        var rowOf: [Int] = []
        var rowTops: [CGFloat] = []
        var size: CGSize = .zero
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let arranged = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        return CGSize(width: min(arranged.size.width, proposal.width ?? arranged.size.width), height: arranged.size.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        // Wrapped at the width offered, as in sizeThatFits, so the rows are the same.
        let arranged = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        var piece = 0
        var lastRow = -1
        var right = -CGFloat.infinity
        for subview in subviews {
            switch subview[ChordFlowKey.self] {
            case .space:
                subview.place(at: bounds.origin, proposal: .unspecified)
            case .piece:
                let frame = arranged.frames.indices.contains(piece) ? arranged.frames[piece] : .zero
                piece += 1
                subview.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
            case .chord(let over, let end, let last):
                guard arranged.frames.indices.contains(over) else {
                    subview.place(at: bounds.origin, proposal: .unspecified)
                    continue
                }
                let frame = arranged.frames[over]
                let row = arranged.rowOf[over]
                let size = subview.sizeThatFits(.unspecified)
                var x = end ? frame.maxX + (last ? gap : 0) : frame.minX
                if row != lastRow {
                    lastRow = row
                    right = -.infinity
                }
                x = max(x, right + gap)
                right = x + size.width
                // In the upper part of its room, so there is air between a chord and its word.
                let y = arranged.rowTops[row] - full + (full - size.height) * 0.25
                subview.place(at: CGPoint(x: bounds.minX + x, y: bounds.minY + y), anchor: .topLeading, proposal: ProposedViewSize(size))
            }
        }
    }

    private func arrange(width: CGFloat, subviews: Subviews) -> Arranged {
        var space: CGFloat = 0
        var sizes: [CGSize] = []
        var wordOf: [Int] = []
        for subview in subviews {
            switch subview[ChordFlowKey.self] {
            case .space: space = subview.sizeThatFits(.unspecified).width
            case .piece(let word):
                sizes.append(subview.sizeThatFits(.unspecified))
                wordOf.append(word)
            case .chord: break
            }
        }
        var out = Arranged()
        out.frames = Array(repeating: .zero, count: sizes.count)
        out.rowOf = Array(repeating: 0, count: sizes.count)
        guard !sizes.isEmpty else { return out }
        // The words, each the run of its pieces.
        var words: [Range<Int>] = []
        var start = 0
        while start < sizes.count {
            var end = start + 1
            while end < sizes.count, wordOf[end] == wordOf[start] { end += 1 }
            words.append(start..<end)
            start = end
        }
        // Rows: a word goes to the next row when it doesn't fit after the words before it.
        var rows: [[Range<Int>]] = [[]]
        var x: CGFloat = 0
        for word in words {
            let w = word.reduce(CGFloat(0)) { $0 + sizes[$1].width }
            if !rows[rows.count - 1].isEmpty, x + space + w > width {
                rows.append([])
            }
            x = rows[rows.count - 1].isEmpty ? w : x + space + w
            rows[rows.count - 1].append(word)
        }
        var y: CGFloat = 0
        var widest: CGFloat = 0
        for (r, row) in rows.enumerated() {
            if r > 0 { y += room }
            out.rowTops.append(y)
            var x: CGFloat = 0
            var height: CGFloat = 0
            for (n, word) in row.enumerated() {
                if n > 0 { x += space }
                for p in word {
                    out.frames[p] = CGRect(origin: CGPoint(x: x, y: y), size: sizes[p])
                    out.rowOf[p] = r
                    x += sizes[p].width
                    height = max(height, sizes[p].height)
                }
            }
            widest = max(widest, x)
            y += height
        }
        out.size = CGSize(width: widest, height: y)
        return out
    }
}

/// The row the lyrics hold in view: the line sung now, or the extra row played now (an intro, a line of only chords).
struct ChordHeld: Equatable {
    var current: Int?
    var lit: ChordLyrics.RowSpot?

    /// Scrolls it to where the line sung now rests: a little above the middle; before the singing, the top.
    func scroll(_ proxy: ScrollViewProxy) {
        if let lit { proxy.scrollTo(lit, anchor: UnitPoint(x: 0, y: 0.35)) }
        else if let current { proxy.scrollTo(current, anchor: UnitPoint(x: 0, y: 0.35)) }
        else { proxy.scrollTo(-1, anchor: .top) }
    }
}

/// While the chords open or close, keeps the row held before the switch where it is: each frame the lines are scrolled
/// back to it, in the same frame as the rooms grew. When the switch is over, the lines glide to the row held now (which
/// can differ: an intro lights up only with chords on).
struct ChordHold: View {
    let proxy: ScrollViewProxy
    let held: ChordHeld
    /// The row held when no switch was going on, and the one kept during a switch.
    @LocalState private var settled: ChordHeld?
    @LocalState private var pinned: ChordHeld?

    var body: some View {
        Color.clear
            .frame(width: 0, height: 0)
            .onAppear { settled = held }
            .onChange(of: held) { _, now in
                if !ChordsModel.shared.switching { settled = now }
            }
            .onChange(of: ChordsModel.shared.reveal) { _, k in
                if pinned == nil { pinned = settled ?? held }
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) { pinned?.scroll(proxy) }
                if k <= 0 || k >= 1 {
                    pinned = nil
                    settled = held
                    withAnimation(Motion.panel) { held.scroll(proxy) }
                }
            }
    }
}
