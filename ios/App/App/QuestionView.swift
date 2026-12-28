import SwiftUI

/// One question or notice, full size. Yes and No look the same: the app has no opinion.
struct QuestionView: View {
    let model: Model
    let card: Model.Card
    @State private var ready = false
    @State private var readAll = false
    @Environment(\.look) private var look

    private var tube: Tube {
        switch card.state {
        case .asking, .notice: .on
        case .sending: .top
        case .sent: .out
        case .over: .empty
        }
    }

    var body: some View {
        Page(tube: tube, top: card.text.count > 160 ? 0.16 : 0.34, lift: 20) {
            VStack(alignment: .leading, spacing: 0) {
                switch card.state {
                case .sent(let answer): Text(said(answer)).headline(); Text("**\(card.from)** has your answer.").help(); recall
                case .over(let why): Text(why.contains("was the answer") ? "Already answered." : "Time is up.").headline(); Text(why).help(); recall
                default:
                    Text(card.state == .notice ? "\(card.from) says" : "\(card.from) asks").onest(17, 600).foregroundStyle(look.dim).padding(.bottom, 10)
                    Text(card.text).headline(size)
                        .background(alignment: .bottom) { GeometryReader { g in Color.clear.preference(key: End.self, value: g.frame(in: .global).maxY) } }
                    if let trouble = card.trouble { Label(trouble, systemImage: "exclamationmark.triangle.fill").onest(16, 600).padding(.top, 14) }
                }
            }.padding(.horizontal, 24).padding(.bottom, 14)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            keys.padding(.horizontal, 24).padding(.bottom, 8).padding(.top, 8)
                .background(alignment: .top) { LinearGradient(colors: [look.sky.opacity(0), look.sky], startPoint: .top, endPoint: .bottom).frame(height: 24).offset(y: -24); look.sky.ignoresSafeArea() }
                .background { GeometryReader { g in Color.clear.preference(key: Top.self, value: g.frame(in: .global).minY) } }
        }
        .onPreferenceChange(End.self) { end = $0; look2() }
        .onPreferenceChange(Top.self) { top = $0; look2() }
        .animation(.easeOut(duration: 0.4), value: card.state)
        .sensoryFeedback(.success, trigger: card.state) { if case .sent = $1 { true } else { false } }
        .task { try? await Task.sleep(for: .seconds(1)); ready = true }       // a tap that was meant for the screen before is no answer
        .accessibilityAddTraits(.isModal)
    }

    @State private var end: CGFloat = 0
    @State private var top: CGFloat = 0
    private struct End: PreferenceKey { static let defaultValue: CGFloat = 0; static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) } }
    private struct Top: PreferenceKey { static let defaultValue: CGFloat = 0; static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) } }
    private func look2() { if end > 0, top > 0, end <= top + 24 { readAll = true } }

    private var size: CGFloat { switch card.text.count { case ..<45: 44; case ..<90: 38; case ..<170: 30; default: 24 } }

    /// The question stays in sight after the answer.
    private var recall: some View { Text(card.text).onest(15, 450, height: 1.4).foregroundStyle(look.dim).lineLimit(4).padding(.top, 14) }

    private func said(_ answer: Server.Answer) -> String {
        switch answer { case .yes: "You said Yes."; case .no: "You said No."; case .choice(let c): "You chose \(c)." }
    }

    @ViewBuilder private var keys: some View {
        switch card.state {
        case .asking, .sending:
            VStack(spacing: 10) {
                TimelineView(.periodic(from: .now, by: 0.5)) { t in
                    let left = max(0, card.until.timeIntervalSince(t.date))
                    VStack(alignment: .leading, spacing: 8) {
                        GeometryReader { g in Capsule().fill(look.ink.opacity(0.18)).overlay(alignment: .leading) { Capsule().fill(look.ink).frame(width: max(5, g.size.width * min(1, left / max(1, card.wait)))) } }.frame(height: 5)
                        HStack {
                            Text(line).onest(14.5, 600)
                            Spacer()
                            Text(left >= 60 ? "\(Int(left) / 60) min left" : "\(Int(left)) s left").onest(14.5, 600).monospacedDigit()
                        }
                    }
                    .accessibilityElement(children: .combine)
                    .onChange(of: left == 0) { if left == 0 { model.timeIsUp(card.id) } }
                }.padding(.bottom, 4)
                if card.choices.isEmpty {
                    HStack(spacing: 10) { key("No", .no); key("Yes", .yes) }
                } else {
                    ForEach(card.choices, id: \.self) { key($0, .choice($0)) }
                    Button("None of these") { press(.no) }.buttonStyle(.plainText).disabled(!ready || card.state != .asking)
                }
            }
        case .notice: Button("OK") { model.dismiss() }.buttonStyle(.main)
        case .sent, .over: Button(model.waiting.isEmpty ? "Done" : "Next question") { model.dismiss() }.buttonStyle(.main)
        }
    }

    private var line: String {
        if case .sending = card.state { return "Sending your answer" }
        if !readAll { return "Scroll to read all of it" }
        return model.waiting.isEmpty ? "Your agent waits for this" : "\(model.waiting.count) more after this"
    }

    /// No is never the harder one: it does not wait until the whole question was seen.
    private func key(_ label: String, _ answer: Server.Answer) -> some View {
        Button { press(answer) } label: { if card.state == .sending(answer) { ProgressView().tint(look.onMain).accessibilityLabel("Sending") } else { Text(label) } }
            .buttonStyle(.main).disabled(!ready || card.state != .asking || (answer != .no && !readAll))
    }
    private func press(_ answer: Server.Answer) { Task { await model.answer(answer) } }
}
