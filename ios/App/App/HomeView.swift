import SwiftUI

struct HomeView: View {
    let model: Model
    @State private var testing = false
    @Environment(\.look) private var look

    private var tube: Tube {
        if model.paused { return .paused }
        return model.reach == .no || model.reach == .removed ? .empty : .on
    }

    var body: some View {
        Page(tube: tube, top: model.recent.count > 2 ? 0.42 : 0.5, lift: 34) {
            VStack(alignment: .leading, spacing: 0) {
                Text(headline).headline(34).contentTransition(.opacity)
                if let help { Rich(help).help() }
                buttons.padding(.top, 18)
            }.padding(.horizontal, 24)
            Sheet { list }.padding(.top, 22)
        }
        .overlay(alignment: .topTrailing) {
            Button { model.pages.append(.more) } label: { Image(systemName: "slider.horizontal.3").font(.system(size: 20, weight: .semibold)).frame(width: 48, height: 48).contentShape(.rect) }
                .padding(.trailing, 14).accessibilityLabel("More")
        }
        .animation(.easeOut(duration: 0.4), value: model.reach)
    }

    private var headline: String {
        if model.paused { return "Paused. Nothing leaves this phone." }
        switch model.reach {
        case .removed: return "This link was removed."
        case .no: return "\(model.name) is not answering."
        default: return model.textsArrive ? "All quiet. Codes go to \(model.name)." : "All quiet. \(model.name) is ready."
        }
    }

    private var help: String? {
        if model.paused { return nil }
        switch model.reach {
        case .removed: return "\(model.name) does not know this phone any more. Run **pingthrough add iphone** there for a new link."
        case .no: return "If you use Tailscale, check that it is on. This phone keeps trying."
        default: return nil
        }
    }

    @ViewBuilder private var buttons: some View {
        if model.paused { Button("Turn on") { model.pause(false) }.buttonStyle(.main) }
        else if model.reach == .removed { Button("Connect again") { model.disconnect() }.buttonStyle(.main) }
        else {
            // Side by side, or one above the other when the text is large.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { pair.fixedSize(horizontal: false, vertical: true) }
                VStack(spacing: 10) { pair }
            }
        }
    }

    @ViewBuilder private var pair: some View {
        if model.reach == .no {
            Button("Try again") { Task { await model.refresh() } }.buttonStyle(.main)
            Button("Pause") { model.pause(true) }.buttonStyle(.quiet)
        } else {
            if model.textsArrive { Button("Pause") { model.pause(true) }.buttonStyle(.main) }
            else { Button("Set up texts") { model.pages.append(.texts) }.buttonStyle(.main) }
            Button(testing ? "Sending" : "Send a test") { testing = true; Task { try? await model.test(); testing = false } }.buttonStyle(.quiet).disabled(testing)
        }
    }

    @ViewBuilder private var list: some View {
        if !UserDefaults.standard.bool(forKey: "imported"), model.reach != .removed {
            Button { model.pages.append(.accounts) } label: { Row(icon: .symbol("qrcode", .yellow), title: "Add your authenticator", detail: "From screenshots of its QR codes", opens: true) }.buttonStyle(.plain)
        }
        TimelineView(.everyMinute) { _ in
            VStack(alignment: .leading, spacing: 0) {
                ForEach(model.recent.prefix(30)) { line($0) }
                if model.recent.isEmpty, model.reach != .removed {
                    Text("Codes and messages from your agents show up here.").onest(16, 450, height: 1.42).foregroundStyle(look.sub).padding(.vertical, 18)
                }
            }
        }
    }

    @ViewBuilder private func line(_ line: Model.Line) -> some View {
        let time = Words.ago(line.at)
        switch line.what {
        case .entry(let e): Row(icon: Words.icon(e), title: Words.title(e), detail: Words.detail(e, server: model.name), time: time).accessibilityElement(children: .combine)
        case .message(let m): Button { model.show(m) } label: { Row(icon: .of(m.sender), title: m.sender, detail: m.headline, time: time) }.buttonStyle(.plain)
        case .ended(let e) where e.answer == nil: Button { model.show(e) } label: { Row(icon: .of(e.from), title: e.from, detail: e.text, time: time) }.buttonStyle(.plain)
        case .ended(let e): Row(icon: .of(e.from), title: Words.question(e.text), detail: Words.answer(e, device: model.now.device), time: time).accessibilityElement(children: .combine)
        }
    }
}

enum Words {
    static func ago(_ at: Date) -> String {
        let s = Int(Date().timeIntervalSince(at))
        return s < 60 ? "now" : s < 3600 ? "\(s / 60) min" : s < 86400 ? "\(s / 3600) h" : "\(s / 86400) d"
    }
    /// Plain symbols: these are not messages from one app.
    static func icon(_ e: Entry) -> Icon {
        switch (e.kind, e.result) {
        case (_, .failed): .symbol("exclamationmark")
        case (_, .paused): .symbol("pause.fill")
        case (_, .heldBack): .symbol("lock")
        case (.test, _): .symbol("paperplane")
        case (.accounts, _): .symbol("qrcode")
        default: .symbol("bubble.left")
        }
    }
    static func title(_ e: Entry) -> String {
        switch e.kind {
        case .test: "Test code"
        case .accounts: e.count == 1 ? "1 authenticator account" : "\(e.count) authenticator accounts"
        case .text: e.result == .heldBack ? "Bank or ID message" : "Text message"
        }
    }
    static func detail(_ e: Entry, server: String) -> String {
        switch e.result {
        case .kept: e.kind == .accounts ? "Copied to \(server)" : "Went to \(server)"
        case .duplicate: "Was there already"
        case .heldBack: "\(server) dropped it"
        case .noCode: "No code in it, so not kept"
        case .empty: "It was empty"
        case .failed: "Did not arrive"
        case .paused: "Stayed on this phone"
        }
    }
    /// Only the question, without what explains it.
    static func question(_ text: String) -> String { text.firstIndex(of: "?").map { String(text[...$0]) } ?? text }
    static func answer(_ e: Server.Ended, device: String) -> String {
        if e.by.isEmpty { return "\(e.from) got no answer" }
        let what = ["yes": "Yes", "no": "No"][e.answer ?? ""] ?? e.choice ?? ""
        return e.by == device ? (e.answer == "choice" ? "You chose \(what)" : "You said \(what)") : "\(what), from \(e.by)"
    }
}
