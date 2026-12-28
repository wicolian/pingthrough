import AudioToolbox
import SwiftUI

/// What an agent wants from the person, full size: a question, an alarm, or a message.
struct CardView: View {
    let model: Model
    let card: Model.Card
    @State private var ready = false
    @State private var end: CGFloat = 0
    @State private var keys: CGFloat = 0
    @State private var readAll = false
    @State private var busy = false
    @State private var copied: String?
    @Environment(\.colorScheme) private var scheme
    @Environment(\.openURL) private var openURL

    private var look: Look { if case .alarm = card.state { .alarm } else { .of(dark: scheme == .dark) } }
    private var alarm: Bool { look.alarm }
    private var tube: Tube {
        switch card.state {
        case .asking, .sending: .gate
        case .sent(.no), .over: .empty
        case .sent, .taken: .out
        case .notice, .message: .on
        case .alarm: .alarm
        }
    }
    private var asks: Bool { switch card.state { case .asking, .sending, .alarm: true; default: false } }
    private var tall: Bool { tube == .gate }

    var body: some View {
        Page(tube: tube, top: text.0.count + text.1.count > 160 ? 0.2 : 0.36, lift: card.choices.isEmpty ? 0 : 50, tall: tall, climbs: true) {
            VStack(alignment: .leading, spacing: 0) {
                words
                if let trouble = card.trouble { Label(trouble, systemImage: "exclamationmark.triangle.fill").onest(16, 600, height: 1.35).padding(.top, 14) }
            }
            .padding(.horizontal, 24).padding(.bottom, 16).arrives(asks ? 0 : 1)
            .background(alignment: .bottom) { GeometryReader { g in Color.clear.preference(key: End.self, value: g.frame(in: .global).maxY) } }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) { buttons }.padding(.horizontal, 24).padding(.bottom, 8).padding(.top, 8).frame(maxWidth: .infinity)
                .background { look.sky.ignoresSafeArea() }
                .background { GeometryReader { g in Color.clear.preference(key: Keys.self, value: g.frame(in: .global).minY) } }
        }
        .onPreferenceChange(End.self) { end = $0; seen() }
        .onPreferenceChange(Keys.self) { keys = $0; seen() }
        .environment(\.look, look).foregroundStyle(look.ink).tint(look.ink)
        .sensoryFeedback(.success, trigger: card.state) { switch $1 { case .sent, .taken: true; default: false } }
        .task { try? await Task.sleep(for: .seconds(1)); ready = true }       // a tap that was meant for the screen before is no answer
        .task(id: alarm) { while alarm, !Task.isCancelled { AudioServicesPlayAlertSound(1005); try? await Task.sleep(for: .seconds(60)) } }
        .accessibilityAddTraits(.isModal)
    }

    private struct End: PreferenceKey { static let defaultValue: CGFloat = 0; static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) } }
    private struct Keys: PreferenceKey { static let defaultValue: CGFloat = 0; static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) } }
    private func seen() { if end > 0, keys > 0, end <= keys + 24 { readAll = true } }

    // MARK: Words

    /// The question itself is large. What comes after its question mark explains it.
    private var text: (String, String) {
        switch card.state {
        case .alarm(let m), .message(let m): return (m.headline, m.rest)
        default:
            guard let mark = card.text.firstIndex(of: "?"), card.text.index(after: mark) < card.text.endIndex, card.text.distance(from: card.text.startIndex, to: mark) < 90 else { return (card.text, "") }
            return (String(card.text[...mark]), card.text[card.text.index(after: mark)...].trimmingCharacters(in: .whitespaces))
        }
    }
    private var size: CGFloat { switch text.0.count { case ..<48: 42; case ..<90: 36; case ..<170: 29; default: 23 } }

    @ViewBuilder private var words: some View {
        switch card.state {
        case .sent(let answer):
            Text(said(answer)).headline(42); Rich("**\(card.from)** has your answer.").help(); recall
        case .over(let why):
            Text(why.contains("was the answer") ? "Already answered." : why.contains("Someone") ? "It is taken." : "Time is up.").headline(42); Text(why).help(); recall
        case .taken:
            Text("You have it.").headline(42); Rich("It stopped ringing. **\(card.from)** knows that you took it.").help(); recall
        case .asking, .sending:
            TimelineView(.periodic(from: .now, by: 0.5)) { t in
                let left = max(0, card.until.timeIntervalSince(t.date))
                Who(icon: .of(card.from), name: "\(card.from) asks", time: left >= 60 ? "\(Int(left) / 60) min left" : "\(Int(left)) s left")
                    .onChange(of: left == 0) { if left == 0 { model.timeIsUp(card.id) } }
            }
            Text(text.0).headline(size)
            Text(text.1.isEmpty ? "No answer means no." : text.1 + " No answer means no.").help()
        case .notice: Who(icon: .of(card.from), name: "\(card.from) says"); Text(text.0).headline(size); if !text.1.isEmpty { Text(text.1).help() }
        case .message(let m):
            Who(icon: .of(m.sender), name: m.sender, time: Words.ago(m.at)); Text(text.0).headline(size); if !text.1.isEmpty { Text(verbatim: text.1).help() }
            if m.attachment != nil { Text("A file came with it. This app cannot open files yet.").help() }
        case .alarm(let m):
            Who(icon: .of(m.sender), name: m.sender, time: "since \(m.at.formatted(date: .omitted, time: .shortened))"); Text(text.0).headline(size)
            Text(verbatim: (text.1.isEmpty ? "" : text.1 + " ") + "This rings every minute until you take it.").help()
        }
    }

    /// The question stays in sight after the answer.
    private var recall: some View { Text(card.text).onest(15, 450, height: 1.4).foregroundStyle(look.dim).lineLimit(4).padding(.top, 14) }

    private func said(_ answer: Server.Answer) -> String {
        switch answer { case .yes: "You said Yes."; case .no: "You said No."; case .choice(let c): "You chose \(c)." }
    }

    // MARK: Buttons

    @ViewBuilder private var buttons: some View {
        switch card.state {
        case .asking, .sending:
            if !readAll { Text("Scroll to read all of it").onest(14.5, 600).padding(.bottom, 8) }
            if card.choices.isEmpty {
                HStack(spacing: 10) { key("No", .no, .quiet); key(Yes.label(card.text), .yes, .main) }.fixedSize(horizontal: false, vertical: true)
            } else {
                VStack(spacing: 10) { ForEach(card.choices, id: \.self) { key($0, .choice($0), .quiet) } }
                key("None of these", .no, .plainText).padding(.top, 6)
            }
        case .alarm:
            Button("I have it") { busy = true; Task { await model.takeAlarm(); busy = false } }.buttonStyle(.main).disabled(!ready || busy)
            Button("Quiet for an hour") { model.hush() }.buttonStyle(.plainText).disabled(!ready).padding(.top, 6)
        case .message(let m):
            VStack(spacing: 10) {
                ForEach((m.actions ?? []).filter { $0.action != "broadcast" }) { b in
                    Button(copied == b.id ? "Copied" : b.label) { press(b, m) }.buttonStyle(.quiet)
                }
                if let url = Outside.url(m.click) { Button("Open \(url.host() ?? "the page")") { openURL(url) }.buttonStyle(.quiet) }
                Button("OK") { model.dismiss() }.buttonStyle(.main)
            }
        case .notice: Button("OK") { model.dismiss() }.buttonStyle(.main)
        case .sent, .over, .taken: Button(model.waiting.isEmpty ? "Done" : "Next question") { model.dismiss() }.buttonStyle(.main)
        }
    }

    /// No is never the harder one: it does not wait until the whole question was seen.
    private func key(_ label: String, _ answer: Server.Answer, _ style: Capsuled) -> some View {
        Button { Task { await model.answer(answer) } } label: { if card.state == .sending(answer) { ProgressView().tint(style.kind == .main ? look.onMain : look.ink).accessibilityLabel("Sending") } else { Text(label) } }
            .buttonStyle(style).disabled(!ready || card.state != .asking || (answer != .no && !readAll))
    }

    private func press(_ b: Message.Button, _ m: Message) {
        model.tap(b, of: m)
        if b.action == "view", let url = Outside.url(b.url) { openURL(url) }
        if b.action == "copy" { UIPasteboard.general.string = b.value ?? ""; copied = b.id }
    }
}

/// "Pay ₹500 to Airtel?" gets the button "Yes, pay ₹500". Only when the question starts with something to do and stays short.
enum Yes {
    private static let verbs: Set<String> = ["pay", "send", "deploy", "delete", "publish", "sign", "file", "merge", "book", "buy", "cancel", "restart", "post", "submit", "install", "order", "renew", "release", "remove", "transfer", "sell"]
    static func label(_ question: String) -> String {
        guard let mark = question.firstIndex(of: "?") else { return "Yes" }
        let words = question[..<mark].split(separator: " ")
        guard let verb = words.first?.lowercased(), verbs.contains(verb), words.count > 1 else { return "Yes" }
        let rest = words.dropFirst().prefix { !["to", "for", "from", "on", "at", "in", "with", "and", "or", "by", "before", "after"].contains($0.lowercased()) }
        let short = ([verb] + rest.map(String.init)).joined(separator: " ")
        return rest.isEmpty || short.count > 14 ? "Yes" : "Yes, " + short
    }
}
