import SwiftUI
import PixelPlayerKit

/// A chord name that shows how to play it while the pointer is on it: a diagram of the neck, with arrows to go through
/// the other ways to play it. The way picked is remembered per chord.
struct ChordName: View {
    let name: String
    let font: Font
    let style: AnyShapeStyle
    /// Only the row of the song's chords opens for a scripted picture.
    var debugOpen = false
    @LocalState private var over = false
    @LocalState private var overCard = false
    @LocalState private var shown = false
    @LocalState private var counted = false

    var body: some View {
        Text(name)
            .font(font)
            .foregroundStyle(style)
            // Another name (Simplify, Transpose, Capo) fades into this one.
            .contentTransition(.opacity)
            .fixedSize()
            .contentShape(Rectangle())
            .onHover { inside in
                guard !Debug.active else { return }
                over = inside
                settle()
            }
            // A click opens the card at once, rather than going to the line the chord is on.
            .onTapGesture {
                guard !Debug.active else { return }
                shown = true
            }
            // Counted while open, so the lyrics hold still under the card; uncounted however it goes away.
            .onChange(of: shown) { _, open in count(open) }
            .onDisappear { count(false); shown = false }
            .popover(isPresented: $shown, arrowEdge: .bottom) {
                ChordCard(name: name)
                    .onHover { inside in overCard = inside; settle() }
                    // Solid, as Spotify's menus: the lyrics behind it shouldn't show through the diagram.
                    .presentationBackground(PP.menu)
            }
            // A scripted run opens the card of one chord in the row of the song's chords: `chordcard:<name>`.
            .onChange(of: ChordsModel.shared.debugCard) { _, card in
                if debugOpen { shown = card == name }
            }
    }

    private func count(_ open: Bool) {
        guard open != counted else { return }
        counted = open
        ChordsModel.shared.openCards = max(0, ChordsModel.shared.openCards + (open ? 1 : -1))
    }

    /// Opens a moment after the pointer arrives, closes a moment after it has left both the name and the card, so the
    /// pointer can travel from one to the other.
    private func settle() {
        let wanted = over || overCard
        DispatchQueue.main.asyncAfter(deadline: .now() + (wanted ? 0.25 : 0.3)) {
            if (over || overCard) == wanted, shown != wanted { shown = wanted }
        }
    }
}

/// The card: the chord's name, its diagram, and which of its ways this is, with arrows.
struct ChordCard: View {
    let name: String

    var body: some View {
        let shapes = ChordShapes.voicings(for: name)
        let index = min(ChordsModel.shared.variant(for: name), max(0, shapes.count - 1))
        VStack(spacing: 10) {
            Text(name).font(.mix(18, .bold))
            if shapes.isEmpty {
                Text("No diagram for this chord").font(.mix(12)).foregroundStyle(PP.subdued).frame(width: 150, height: 150)
            } else {
                ChordDiagram(voicing: shapes[index]).frame(width: 132, height: 156)
                HStack(spacing: 6) {
                    arrow("chevron.left", disabled: index == 0) { ChordsModel.shared.setVariant(index - 1, for: name) }
                    Text("\(index + 1) of \(shapes.count)").font(.mix(12, .bold)).monospacedDigit().foregroundStyle(PP.subdued)
                        .frame(minWidth: 52)
                    arrow("chevron.right", disabled: index >= shapes.count - 1) { ChordsModel.shared.setVariant(index + 1, for: name) }
                }
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 16)
    }

    private func arrow(_ symbol: String, disabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 12, weight: .bold))
                .frame(width: 30, height: 30).contentShape(Circle())
        }
        .buttonStyle(.plain)
        .hoverHighlight(radius: 15)
        .disabled(disabled)
        .opacity(disabled ? 0.3 : 1)
    }
}

/// Six strings and five frets, low E on the left: dots where the fingers go, a bar for a barre, x over a string that is
/// not played and o over an open one. Up the neck the starting fret stands beside it.
struct ChordDiagram: View {
    let voicing: Voicing

    var body: some View {
        Canvas { context, size in
            let start = voicing.startFret
            let left: CGFloat = 22, right: CGFloat = 10, top: CGFloat = 22, bottom: CGFloat = 6
            let width = size.width - left - right, height = size.height - top - bottom
            let gap = width / 5, row = height / 5
            let line = GraphicsContext.Shading.color(.primary.opacity(0.55))
            // Strings and frets.
            for s in 0..<6 {
                var path = Path()
                path.move(to: CGPoint(x: left + CGFloat(s) * gap, y: top))
                path.addLine(to: CGPoint(x: left + CGFloat(s) * gap, y: top + height))
                context.stroke(path, with: line, lineWidth: 1)
            }
            for f in 0...5 {
                var path = Path()
                path.move(to: CGPoint(x: left, y: top + CGFloat(f) * row))
                path.addLine(to: CGPoint(x: left + width, y: top + CGFloat(f) * row))
                context.stroke(path, with: line, lineWidth: f == 0 && start == 1 ? 4 : 1)
            }
            if start > 1 {
                let label = context.resolve(Text("\(start)").font(.mix(11, .bold)).foregroundStyle(.secondary))
                context.draw(label, at: CGPoint(x: left - 12, y: top + row / 2))
            }
            let dot = row * 0.62
            // The barre, then the single fingers.
            if let barre = voicing.barre {
                let y = top + (CGFloat(barre.fret - start) + 0.5) * row
                let rect = CGRect(x: left + CGFloat(barre.from) * gap - dot / 2, y: y - dot / 2, width: CGFloat(barre.to - barre.from) * gap + dot, height: dot)
                context.fill(Path(roundedRect: rect, cornerRadius: dot / 2), with: .color(PP.primary))
            }
            for (s, fret) in voicing.frets.enumerated() {
                let x = left + CGFloat(s) * gap
                guard let fret else {
                    let mark = context.resolve(Text("\u{00D7}").font(.system(size: 13, weight: .semibold)).foregroundStyle(.secondary))
                    context.draw(mark, at: CGPoint(x: x, y: top - 11))
                    continue
                }
                if fret == 0 {
                    context.stroke(Path(ellipseIn: CGRect(x: x - 4.5, y: top - 15.5, width: 9, height: 9)), with: .color(.primary.opacity(0.8)), lineWidth: 1.5)
                    continue
                }
                if let barre = voicing.barre, fret == barre.fret, (barre.from...barre.to).contains(s) { continue }
                let y = top + (CGFloat(fret - start) + 0.5) * row
                context.fill(Path(ellipseIn: CGRect(x: x - dot / 2, y: y - dot / 2, width: dot, height: dot)), with: .color(PP.primary))
            }
        }
    }
}
