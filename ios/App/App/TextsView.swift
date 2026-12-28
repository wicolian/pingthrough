import SwiftUI

/// iOS lets no app read texts. This says so, and shows the one automation that hands them over.
struct TextsView: View {
    let model: Model
    @Environment(\.look) private var look
    var body: some View {
        Page(tube: .top) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 13) {
                    Tile(icon: .symbol("bubble.left")).environment(\.look, .of(dark: false))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("GitHub").onest(16.5, 600, tracking: -0.01)
                        Text("482 913 is your sign-in code.").onest(14.5, 450).foregroundStyle(Color(hex: 0x5b6876))
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    Text("now").onest(14, 450).foregroundStyle(Color(hex: 0x5b6876))
                }
                .foregroundStyle(Color(hex: 0x0b1a2b)).padding(.horizontal, 16).padding(.vertical, 14).background(.white, in: .rect(cornerRadius: 24, style: .continuous))
                .compositingGroup().shadow(color: Color(hex: 0x123355).opacity(0.3), radius: 17, y: 16).padding(.bottom, 26).accessibilityHidden(true)
                Text("Let new texts through.").headline()
                Text("iPhone lets no app read your texts. Apple’s Shortcuts app can hand each new one over, also when the phone is locked.").help()
                Button("Show me how") { model.pages.append(.steps) }.buttonStyle(.main).padding(.top, 24)
                Button("Later") { model.pages = [] }.buttonStyle(.plainText).padding(.top, 6)
            }.words()
        }
        .navigationBarBackButtonHidden()
        .overlay(alignment: .topLeading) { Marks(done: 4) }
    }
}

struct StepsView: View {
    @Environment(\.look) private var look
    @Environment(\.openURL) private var openURL

    private var steps: [(String, String)] {
        if #available(iOS 27, *) {
            return [("Make a new shortcut", "In Shortcuts tap **+**, then **Edit**, then **Automation**, and choose **Message**."),
                    ("Take every text", "Tap **Sender** and choose **Message**. After **contains** type one space."),
                    ("Hand it over", "Search for **Send to my server** and add it. Tap **Text**, then **Select Variable**, then **Message**. Tap it once more and choose **Content**."),
                    ("Say who sent it", "Tap the arrow in the same box, then **Sender**. Choose **Message** again, tap it, and choose **Sender**. That is all: it runs alone, also when the phone is locked.")]
        }
        return [("Make a new automation", "In Shortcuts open **Automation**, tap **+** and choose **Message**."),
                ("Take every text", "Set **Message Contains** to one space, and choose **Run Immediately**."),
                ("Hand it over", "Tap **Next**, then **New Blank Automation**. Add the action **Send to my server**. Its text is **Shortcut Input**. For the sender choose **Shortcut Input** too, then **Sender**."),
                ("Save it", "Tap **Done**. The next text with a code goes to your server.")]
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text("Set it up once.").headline(34)
                Text("Bank, card, tax and ID messages go to your server too, and it drops them on arrival.").help()
                VStack(alignment: .leading, spacing: 22) {
                    ForEach(Array(steps.enumerated()), id: \.offset) { number, step in
                        HStack(alignment: .top, spacing: 14) {
                            Tile(icon: .letter("\(number + 1)"))
                            VStack(alignment: .leading, spacing: 4) {
                                Text(step.0).onest(18, 650, tracking: -0.01)
                                Rich(step.1, size: 16).onest(16, 450, height: 1.42).foregroundStyle(look.sub).fixedSize(horizontal: false, vertical: true)
                            }.padding(.top, 2)
                        }.accessibilityElement(children: .combine)
                    }
                }
                .padding(22).frame(maxWidth: .infinity, alignment: .leading).background(look.sheet, in: .rect(cornerRadius: 32, style: .continuous)).padding(.top, 24).padding(.horizontal, -8)
            }.padding(.horizontal, 24).padding(.bottom, 16)
        }
        .safeAreaInset(edge: .bottom) { Button("Open Shortcuts") { openURL(URL(string: "shortcuts://")!) }.buttonStyle(.main).padding(.horizontal, 24).padding(.vertical, 8).background { VStack(spacing: 0) { LinearGradient(colors: [look.sky.opacity(0), look.sky], startPoint: .top, endPoint: .bottom).frame(height: 24).offset(y: -24).padding(.bottom, -24); look.sky.ignoresSafeArea() } } }
    }
}
