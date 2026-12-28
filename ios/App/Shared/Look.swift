import SwiftUI

/// The colours of design/screens.css: sky by day, deep blue at night, grey while paused.
struct Look: Equatable {
    var dark = false, paused = false
    var sky, ink, dim, sheet, sub, soft, quiet, main, onMain: Color

    static func of(dark: Bool, paused: Bool = false) -> Look {
        let ink = Color(hex: 0x0b1a2b), yellow = Color(hex: 0xffc21a), black = Color(hex: 0x141414)
        if dark {
            return Look(dark: true, paused: paused, sky: Color(hex: paused ? 0x191d22 : 0x07183a), ink: .white, dim: Color(hex: paused ? 0xc3cad3 : 0xb7c8e2),
                        sheet: Color(hex: paused ? 0x2a3038 : 0x1b335b), sub: Color(hex: paused ? 0xb0b8c2 : 0xa9bad6), soft: Color(hex: paused ? 0x3b434e : 0x2a4470),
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
    func body(content: Content) -> some View {
        let font = UIFont(descriptor: UIFontDescriptor(fontAttributes: [.name: "Onest", UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): [0x77676874: weight]]), size: size)
        content.font(Font(font)).tracking(tracking * size).lineSpacing(height.map { $0 * size - font.lineHeight } ?? 0)
    }
}

extension View {
    func onest(_ size: CGFloat, _ weight: CGFloat = 450, tracking: CGFloat = 0, height: CGFloat? = nil, style: Font.TextStyle = .body) -> some View {
        modifier(Onest(size, weight, tracking: tracking, height: height, style: style))
    }
    /// The one sentence that says what is true now.
    func headline(_ size: CGFloat = 38) -> some View {
        onest(size, 650, tracking: -0.035, height: 1.06, style: .largeTitle).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
    }
    func help() -> some View { modifier(Help()) }
}

private struct Help: ViewModifier {
    @Environment(\.look) private var look
    func body(content: Content) -> some View {
        content.onest(17, 450, height: 1.42).foregroundStyle(look.dim).fixedSize(horizontal: false, vertical: true).padding(.top, 12)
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
    case empty, on, top, out, paused
    func image(dark: Bool) -> UIImage? { UIImage(named: (dark ? (self == .on ? "night" : "night-\(rawValue)") : rawValue) + ".jpg") }
}

struct TubePicture: View {
    let tube: Tube
    @Environment(\.look) private var look
    @Environment(\.accessibilityReduceMotion) private var calm
    var body: some View {
        ZStack {
            if let image = tube.image(dark: look.dark) {
                Image(uiImage: image).resizable().aspectRatio(390 / 480, contentMode: .fit)
                    .id("\(tube.rawValue) \(look.dark)")
                    .transition(calm ? .opacity : .asymmetric(insertion: .opacity.combined(with: .scale(scale: tube == .out ? 0.82 : 1, anchor: .init(x: 0.4, y: 0.6))), removal: .opacity))
            }
        }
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
    @ViewBuilder let content: Content
    @Environment(\.look) private var look

    var body: some View {
        GeometryReader { geo in
            let safe = geo.safeAreaInsets, screen = geo.size.height + safe.top + safe.bottom, high = geo.size.width * 480 / 390
            // On a small phone the loop moves up, so that the words do not cover it.
            let up = lift + min(max(0, high - screen * 0.57), 70)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Color.clear.frame(height: max(0, screen * top - safe.top))
                    Spacer(minLength: 0)
                    content
                }
                .frame(maxWidth: .infinity, minHeight: geo.size.height, alignment: .leading)
                .background(alignment: .top) { TubePicture(tube: tube).frame(width: geo.size.width).offset(y: -safe.top - up) }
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

// MARK: Lists

struct Tile: View {
    let symbol: String
    var kind = Kind.soft
    enum Kind { case soft, message, yellow }
    @Environment(\.look) private var look
    var body: some View {
        Group {
            if symbol.count == 1 { Text(symbol).onest(19, 650) } else { Image(systemName: symbol).font(.system(size: 18, weight: .semibold)) }
        }
        .dynamicTypeSize(.large)
        .foregroundStyle(kind == .message ? .white : kind == .yellow ? Color(hex: 0x141414) : look.ink)
        .frame(width: 42, height: 42)
        .background(kind == .message ? Color(hex: 0x2f7cf6) : kind == .yellow ? Color(hex: 0xffc21a) : look.soft, in: .rect(cornerRadius: 12, style: .continuous))
        .accessibilityHidden(true)
    }
}

struct Row: View {
    let symbol: String
    var kind = Tile.Kind.soft
    let title: String, detail: String
    var time: String?
    var opens = false
    @Environment(\.look) private var look
    var body: some View {
        HStack(spacing: 13) {
            Tile(symbol: symbol, kind: kind)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).onest(16.5, 600, tracking: -0.01).foregroundStyle(look.ink)
                Text(detail).onest(14.5, 450).foregroundStyle(look.sub)
            }
            .multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
            if let time { Text(time).onest(14, 450).monospacedDigit().foregroundStyle(look.sub) }
            if opens { Image(systemName: "chevron.right").font(.system(size: 14, weight: .semibold)).foregroundStyle(look.sub) }
        }
        .padding(.vertical, 10).frame(minHeight: 66).contentShape(.rect)
        .accessibilityElement(children: .combine)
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
