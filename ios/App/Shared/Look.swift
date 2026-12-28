import SwiftUI

/// The colours of design/screens.css: sky by day, deep blue at night, grey while paused.
struct Look: Equatable {
    var dark = false, paused = false, alarm = false
    var sky, ink, dim, sheet, sub, soft, quiet, main, onMain: Color

    /// The only red screen. It is the same by day and at night.
    static let alarm = Look(alarm: true, sky: Color(hex: 0xee4a2f), ink: Color(hex: 0x160503), dim: Color(hex: 0x2b0f0a), sheet: .white, sub: Color(hex: 0x5b6876), soft: Color(hex: 0xeef2f6),
                            quiet: .white.opacity(0.3), main: Color(hex: 0x160503), onMain: .white)

    static func of(dark: Bool, paused: Bool = false) -> Look {
        let ink = Color(hex: 0x0b1a2b), yellow = Color(hex: 0xffc21a), black = Color(hex: 0x141414)
        if dark {
            return Look(dark: true, paused: paused, sky: Color(hex: paused ? 0x2c3239 : 0x091b3c), ink: .white, dim: Color(hex: paused ? 0xc3cad3 : 0xb7c8e2),
                        sheet: Color(hex: paused ? 0x3d444d : 0x1b335b), sub: Color(hex: paused ? 0xc3cad3 : 0xa9bad6), soft: Color(hex: paused ? 0x525b66 : 0x2a4470),
                        quiet: .white.opacity(0.12), main: yellow, onMain: black)
        }
        return Look(paused: paused, sky: Color(hex: paused ? 0xbdc7ce : 0x8ac6e2), ink: ink, dim: Color(hex: 0x29435e), sheet: .white, sub: Color(hex: 0x5b6876),
                    soft: Color(hex: 0xeef2f6), quiet: .white.opacity(0.55), main: paused ? yellow : ink, onMain: paused ? black : .white)
    }
}

extension Color {
    init(hex: UInt32) { self.init(.sRGB, red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255) }
}

extension EnvironmentValues { @Entry var look = Look.of(dark: false) }

/// Gives everything inside the right colours for day or night.
struct Dressed: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    var paused = false
    func body(content: Content) -> some View {
        let look = Look.of(dark: scheme == .dark, paused: paused)
        content.environment(\.look, look).foregroundStyle(look.ink).tint(look.ink).background(look.sky.ignoresSafeArea())
    }
}

// MARK: Type

/// Onest is one variable font, so every weight is exact. Sizes follow the person's text size.
private struct Onest: ViewModifier {
    @ScaledMetric private var size: CGFloat
    let weight: CGFloat, tracking: CGFloat, height: CGFloat?
    init(_ size: CGFloat, _ weight: CGFloat, tracking: CGFloat, height: CGFloat?, style: Font.TextStyle) {
        _size = ScaledMetric(wrappedValue: size, relativeTo: style); self.weight = weight; self.tracking = tracking; self.height = height
    }
    static func font(_ size: CGFloat, _ weight: CGFloat) -> UIFont {
        UIFont(descriptor: UIFontDescriptor(fontAttributes: [.name: "Onest", UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): [0x77676874: weight]]), size: size)
    }
    @ViewBuilder func body(content: Content) -> some View {
        let font = Onest.font(size, weight)
        let text = content.font(Font(font)).tracking(tracking * size)
        // Before iOS 26 lines cannot come closer than the font says, only further apart.
        if let height, #available(iOS 26, *) { text.lineHeight(.exact(points: height * size)) } else { text.lineSpacing(max(0, (height ?? 0) * size - font.lineHeight)) }
    }
}

extension View {
    func onest(_ size: CGFloat, _ weight: CGFloat = 450, tracking: CGFloat = 0, height: CGFloat? = nil, style: Font.TextStyle = .body) -> some View {
        modifier(Onest(size, weight, tracking: tracking, height: height, style: style))
    }
    /// The one sentence that says what is true now.
    func headline(_ size: CGFloat = 38) -> some View {
        onest(size, 650, tracking: -0.035, height: 1.06, style: .largeTitle).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)      // it is large already, and a long word must still fit on a line
    }
    func help() -> some View { modifier(Help()) }
}

private struct Help: ViewModifier {
    @Environment(\.look) private var look
    func body(content: Content) -> some View {
        content.onest(17, 450, height: 1.42).foregroundStyle(look.dim).fixedSize(horizontal: false, vertical: true).padding(.top, 14)
    }
}

/// Text with **bold** words. A variable font has no bold of its own that SwiftUI could find.
struct Rich: View {
    let text: String
    @ScaledMetric private var size: CGFloat
    init(_ text: String, size: CGFloat = 17) { self.text = text; _size = ScaledMetric(wrappedValue: size, relativeTo: .body) }
    var body: some View {
        var words = (try? AttributedString(markdown: text)) ?? AttributedString(text)
        for run in words.runs where run.inlinePresentationIntent?.contains(.stronglyEmphasized) == true {
            words[run.range].font = Font(Onest.font(size, 650)); words[run.range].inlinePresentationIntent = nil
        }
        return Text(words)
    }
}

// MARK: Buttons

struct Capsuled: ButtonStyle {
    enum Kind { case main, quiet, plain }
    var kind = Kind.main
    @Environment(\.look) private var look
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var calm
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .onest(kind == .plain ? 16 : 18, kind == .plain ? 600 : 650, tracking: -0.01)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 18).padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: kind == .plain ? 48 : 60)
            .foregroundStyle(kind == .main ? look.onMain : look.ink)
            .background { if kind != .plain { RoundedRectangle(cornerRadius: 30, style: .continuous).fill(kind == .main ? look.main : look.quiet) } }
            .contentShape(.rect(cornerRadius: 30))
            .opacity(enabled ? (configuration.isPressed ? 0.75 : 1) : 0.45)
            .scaleEffect(configuration.isPressed && !calm ? 0.98 : 1)
            .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == Capsuled {
    static var main: Capsuled { Capsuled() }
    static var quiet: Capsuled { Capsuled(kind: .quiet) }
    static var plainText: Capsuled { Capsuled(kind: .plain) }
}

// MARK: The tube

/// Where the capsule is. The pictures are renders of one tube: see design/README.md.
enum Tube: String {
    case empty, on, top, out, paused, gate, many, `in`, peek, alarm
    /// On its way: the motion frames, once or again and again.
    case moving, busy

    func image(dark: Bool) -> UIImage? {
        let night = dark && self != .alarm, name = self == .moving || self == .busy ? "on" : rawValue
        if night, name == "on" { return UIImage(named: "on-night.jpg") }      // design/pictures/night.jpg has grain; this is the same view, rendered clean
        return UIImage(named: "pictures/" + (night ? name + "-night" : name) + ".jpg")
    }

    static let time = 0.7
    @MainActor static func frames(dark: Bool) -> [UIImage] {
        if let have = loaded[dark] { return have }
        let all = (0..<24).compactMap { i in UIImage(named: String(format: "motion/%@-%02d.webp", dark ? "night" : "day", i)) }
        loaded = [dark: all]
        return all
    }
    @MainActor private static var loaded: [Bool: [UIImage]] = [:]
}

struct TubePicture: View {
    let tube: Tube
    @Environment(\.look) private var look
    @Environment(\.accessibilityReduceMotion) private var calm
    @State private var since = Date()
    var body: some View {
        ZStack {
            Group {
                if tube == .moving || tube == .busy, !calm {
                    let frames = Tube.frames(dark: look.dark)
                    TimelineView(.animation) { t in
                        let pace = tube == .busy ? 1.3 : Tube.time, gone = max(0, t.date.timeIntervalSince(since)) / pace
                        let x = tube == .busy ? gone.truncatingRemainder(dividingBy: 1) : min(1, gone), eased = 1 - pow(1 - x, 2)
                        if !frames.isEmpty { Image(uiImage: frames[min(frames.count - 1, Int(eased * Double(frames.count)))]).resizable().scaledToFill() }
                    }
                    .onAppear { since = Date() }
                } else if let image = tube.image(dark: look.dark) {
                    Image(uiImage: image).resizable().scaledToFill()
                }
            }
            .id("\(tube.rawValue) \(look.dark)")
            .transition(.opacity)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity).clipped()
        .mask(LinearGradient(stops: [.init(color: .black, location: 0.78), .init(color: .clear, location: 1)], startPoint: .top, endPoint: .bottom))
        .accessibilityHidden(true)
    }
}

/// A picture on top, the words and buttons at the bottom. With very large text the whole page scrolls.
struct Page<Content: View>: View {
    let tube: Tube
    /// How far the words may climb over the picture, as a part of the screen height.
    var top: CGFloat = 0.3
    var lift: CGFloat = 0
    /// The question screen shows a taller part of the picture.
    var tall = false
    /// Words and picture move up together when that saves the person from scrolling.
    var climbs = false
    @ViewBuilder let content: Content
    @Environment(\.look) private var look
    @State private var words: CGFloat = 0
    @Environment(\.dynamicTypeSize) private var type

    var body: some View {
        GeometryReader { geo in
            let safe = geo.safeAreaInsets, screen = geo.size.height + safe.top + safe.bottom, high = geo.size.width * (tall ? 600 : 480) / 390
            // On a small phone the loop moves up, so that the words do not cover it.
            let start = max(0, screen * top - safe.top), climb = !climbs || words == 0 ? 0 : min(max(0, start + words - geo.size.height), start * 0.6)      // enough room for a question without scrolling
            let up = lift + min(max(0, high - screen * (tall ? 0.71 : 0.57)), 70) + climb
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Color.clear.frame(height: start - climb)
                    Spacer(minLength: 0)
                    VStack(alignment: .leading, spacing: 0) { content }.onGeometryChange(for: CGFloat.self) { $0.size.height } action: { words = $0 }
                }
                .frame(maxWidth: .infinity, minHeight: geo.size.height, alignment: .leading)
                .background(alignment: .top) { TubePicture(tube: tube).frame(width: geo.size.width, height: high).offset(y: -safe.top - up).opacity(climbs && type.isAccessibilitySize ? 0.3 : 1).animation(.easeOut(duration: 0.45), value: tube) }
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollIndicators(.hidden)
            .scrollClipDisabled()
        }
        .background(look.sky.ignoresSafeArea())
    }
}

extension View {
    /// The margins of the design: 24 at the sides, 42 to the edge of the glass.
    func words() -> some View { padding(.horizontal, 24).padding(.bottom, 8) }
}

/// New words fade in where the old ones were. The old ones go at once: two texts over each other cannot be read.
private struct Arrives: ViewModifier {
    @State private var here = false
    @Environment(\.accessibilityReduceMotion) private var calm
    func body(content: Content) -> some View {
        content.opacity(here ? 1 : 0).offset(y: here || calm ? 0 : 14).onAppear { withAnimation(.easeOut(duration: 0.4)) { here = true } }
    }
}

extension View {
    func arrives(_ stage: some Hashable) -> some View { modifier(Arrives()).id(stage) }
}

// MARK: Lists

/// A company's own icon, never changed, or a plain symbol. Never an imitation of a brand: see design/logos/README.md.
enum Icon: Equatable {
    case logo(String), symbol(String, Paint = .soft), letter(String)
    enum Paint { case soft, green, purple, black, yellow }

    /// For the name of a sender. Only whole words count: "claude-code" is Claude, "claudette" is not.
    static func of(_ name: String) -> Icon {
        let words = Set(name.lowercased().split { !$0.isLetter && !$0.isNumber }.map(String.init))
        if let logo = ["claude", "github", "gmail"].first(where: words.contains) { return .logo(logo) }
        for (symbol, paint, hints) in [("internaldrive", Paint.green, ["backup", "backups", "disk", "database", "db", "storage"]), ("bell", .purple, ["door", "doorbell", "bell", "home"]),
                                       ("globe", .black, ["shop", "site", "web", "website", "uptime", "server", "status", "example"]), ("hammer", .green, ["build", "ci", "deploy", "tests"])]
        where !words.isDisjoint(with: hints) { return .symbol(symbol, paint) }
        return .symbol("bubble.left.and.text.bubble.right", .soft)
    }
    static func account(_ name: String) -> Icon { if case .logo(let l) = of(name) { .logo(l) } else { .letter(String(name.prefix(1)).uppercased()) } }
}

struct Tile: View {
    let icon: Icon
    var size: CGFloat = 42
    @Environment(\.look) private var look
    var body: some View {
        ZStack {
            switch icon {
            case .logo(let name):
                if let image = UIImage(named: name + ".png") { Image(uiImage: image).resizable().overlay { shape.strokeBorder(.black.opacity(0.07), lineWidth: 1) } }
            case .symbol(let name, let paint): Image(systemName: name).font(.system(size: size * 0.44, weight: .semibold)).foregroundStyle(front(paint)).frame(width: size, height: size).background(back(paint))
            case .letter(let letter): Text(letter).onest(size * 0.45, 650).foregroundStyle(front(.yellow)).frame(width: size, height: size).background(back(.yellow))
            }
        }
        .dynamicTypeSize(.large).frame(width: size, height: size).clipShape(shape).accessibilityHidden(true)
    }
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: size * 0.29, style: .continuous) }
    private func back(_ paint: Icon.Paint) -> Color {
        switch paint { case .soft: look.soft; case .green: Color(hex: 0x12875f); case .purple: Color(hex: 0x6b5be0); case .black: Color(hex: 0x160503); case .yellow: Color(hex: 0xffc21a) }
    }
    private func front(_ paint: Icon.Paint) -> Color { paint == .soft ? look.ink : paint == .yellow ? Color(hex: 0x141414) : .white }
}

struct Row<End: View>: View {
    let icon: Icon
    let title: String, detail: String
    @ViewBuilder let end: End
    @Environment(\.look) private var look
    @Environment(\.dynamicTypeSize) private var type
    var body: some View {
        HStack(spacing: 13) {
            Tile(icon: icon)
            Beside(spacing: 13) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).onest(16.5, 600, tracking: -0.01).foregroundStyle(look.ink)
                    Text(detail).onest(14.5, 450).foregroundStyle(look.sub)
                }
                .lineLimit(type.isAccessibilitySize ? nil : 2).multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                end
            }
        }
        .padding(.vertical, 10).frame(minHeight: 66).contentShape(.rect)
    }
}

/// Next to each other, or with very large text under each other.
struct Beside<Content: View>: View {
    var spacing: CGFloat = 10
    @ViewBuilder let content: Content
    @Environment(\.dynamicTypeSize) private var type
    var body: some View { (type.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: spacing))) { content } }
}

extension Row where End == RowEnd {
    init(icon: Icon, title: String, detail: String, time: String? = nil, opens: Bool = false) { self.init(icon: icon, title: title, detail: detail) { RowEnd(time: time, opens: opens) } }
}

struct RowEnd: View {
    let time: String?, opens: Bool
    @Environment(\.look) private var look
    @Environment(\.dynamicTypeSize) private var type
    var body: some View {
        if let time { Text(time).onest(14, 450).monospacedDigit().foregroundStyle(look.sub) }
        if opens, !type.isAccessibilitySize { Image(systemName: "chevron.right").font(.system(size: 14, weight: .semibold)).foregroundStyle(look.sub).accessibilityHidden(true) }
    }
}

/// Who speaks, above the big sentence.
struct Who: View {
    let icon: Icon, name: String
    var time = ""
    @Environment(\.look) private var look
    var body: some View {
        HStack(spacing: 10) {
            Tile(icon: icon, size: 32)
            Beside {
                Text(name).onest(16, 600).frame(maxWidth: .infinity, alignment: .leading)
                if !time.isEmpty { Text(time).onest(15, 500).monospacedDigit().foregroundStyle(look.dim) }
            }
        }.padding(.bottom, 12).accessibilityElement(children: .combine)
    }
}

/// The white sheet of the home screen. It runs on under the edge of the screen.
struct Sheet<Content: View>: View {
    @ViewBuilder let content: Content
    @Environment(\.look) private var look
    var body: some View {
        VStack(alignment: .leading, spacing: 0) { content }
            .padding(EdgeInsets(top: 8, leading: 22, bottom: 8, trailing: 22))
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(alignment: .top) { UnevenRoundedRectangle(topLeadingRadius: 32, topTrailingRadius: 32, style: .continuous).fill(look.sheet).padding(.bottom, -900) }
    }
}
