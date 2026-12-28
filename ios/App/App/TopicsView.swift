import SwiftUI

struct TopicsView: View {
    let model: Model
    @State private var failed = false
    @State private var loaded = false
    @Environment(\.look) private var look

    var body: some View {
        Page(tube: .peek, top: 0.355, lift: 150) {
            VStack(alignment: .leading, spacing: 0) {
                Text("Who may ring this phone?").headline(34)
                if failed { Text("\(model.name) did not answer, so nothing changed.").help() }
            }.padding(.horizontal, 24)
            Sheet {
                ForEach(model.topics) { topic in
                    Row(icon: .of(topic.name), title: topic.name, detail: detail(topic)) {
                        Menu {
                            Picker("Who may ring", selection: Binding(get: { topic.rule }, set: { rule in Task { failed = !(await model.allow(topic, rule)) } })) {
                                ForEach(Topic.Rule.allCases, id: \.self) { Text($0.rawValue) }
                            }
                        } label: {
                            Text(topic.rule.rawValue).onest(14.5, 600).padding(.horizontal, 13).padding(.vertical, 9)
                                .foregroundStyle(topic.rule == .always ? Color(hex: 0x141414) : topic.rule == .silent ? look.sub : look.ink)
                                .background(topic.rule == .always ? Color(hex: 0xffc21a) : look.soft, in: .rect(cornerRadius: 14, style: .continuous))
                                .frame(minHeight: 44).contentShape(.rect)
                        }
                        .accessibilityLabel("\(topic.name): \(topic.rule.rawValue)")
                    }
                }
                if loaded, model.topics.isEmpty { Text("Nobody has written yet. Each sender shows up here after its first message.").onest(16, 450, height: 1.42).foregroundStyle(look.sub).padding(.vertical, 18) }
                Text("An alarm rings at any hour, also for Daytime. The ringing comes from the web app on your Home Screen, because this app cannot ring when it is closed.")
                    .onest(14.5, 450, height: 1.42).foregroundStyle(look.sub).fixedSize(horizontal: false, vertical: true).padding(.vertical, 14)
            }.padding(.top, 26)
        }
        .animation(.easeOut(duration: 0.2), value: model.topics)
        .task { await model.readTopics(); loaded = true }
    }

    private func detail(_ topic: Topic) -> String {
        switch topic.rule {
        case .always: "Even at night"
        case .silent: "Shows here, never rings"
        case .daytime: topic.quietHere().map { "From \($0[1]) to \($0[0])" } ?? "By day"
        }
    }
}
