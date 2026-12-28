import SwiftUI

struct MoreView: View {
    let model: Model
    @State private var asking = false
    @Environment(\.look) private var look

    var body: some View {
        Page(tube: .peek, top: 0.355, lift: 150) {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).headline(34).padding(.horizontal, 24)
                Sheet {
                    go(.steps, .symbol("bubble.left"), "Texts", "How Shortcuts hands them over")
                    if model.hub { go(.topics, .symbol("bell"), "Who may ring this phone?", "Always, by day, or never") }
                    go(.accounts, .symbol("qrcode"), "Authenticator accounts", "Copy them from a QR code")
                    go(.lockScreen, .symbol("lock.iphone"), "Questions on the lock screen", "With the web app, on your Home Screen")
                    if !model.paused { Button { model.pause(true); model.pages = [] } label: { Row(icon: .symbol("pause"), title: "Pause", detail: "Nothing leaves this phone") }.buttonStyle(.plain) }
                    Button { asking = true } label: { Row(icon: .symbol("xmark"), title: "Disconnect", detail: "This phone forgets \(model.name)") }.buttonStyle(.plain)
                        .confirmationDialog("Disconnect from \(model.name)?", isPresented: $asking, titleVisibility: .visible) {
                            Button("Disconnect", role: .destructive) { model.disconnect() }
                        } message: { Text("This phone stops sending and forgets the link. To cut it off on the server too, run pingthrough remove there.") }
                    VStack(alignment: .leading, spacing: 10) {
                        Text("What this app cannot do").onest(16.5, 600)
                        Text("iPhone lets no app read your texts or the notifications of other apps. Only your own Shortcuts automation can hand them over.")
                        Text("This app cannot ring when it is closed. It shows questions while it is open.")
                        if let end = Install.ends { Text("This install works until \(end.formatted(date: .complete, time: .omitted)). Install it again from your Mac before that. Nothing gets lost.") }
                    }
                    .onest(15, 450, height: 1.42).foregroundStyle(look.sub).fixedSize(horizontal: false, vertical: true).padding(.top, 18).padding(.bottom, 24)
                }.padding(.top, 24)
            }
        }
    }

    private var title: String {
        if model.paused { return "Paused." }
        switch model.reach { case .yes, .asking: return "Connected to \(model.name)."; case .no: return "\(model.name) is not answering."; case .removed: return "Not connected." }
    }

    private func go(_ page: Model.Page, _ icon: Icon, _ title: String, _ detail: String) -> some View {
        Button { model.pages.append(page) } label: { Row(icon: icon, title: title, detail: detail, opens: true) }.buttonStyle(.plain)
    }
}

/// Only Apple's push can wake a closed app, and a free Apple ID has none. The web app on the Home Screen has it.
struct LockScreenView: View {
    let model: Model
    @Environment(\.openURL) private var openURL
    var body: some View {
        Page(tube: .on) {
            VStack(alignment: .leading, spacing: 0) {
                Text("Get questions when the phone is locked.").headline(34)
                Rich("Your own server does this with a web page. Open it in Safari, tap Share, then **Add to Home Screen**. Open it from there and turn on notifications.").help()
                Button("Open the page") { if let page = model.link?.questionsPage { openURL(page) } }.buttonStyle(.main).padding(.top, 24)
            }.words()
        }
    }
}

/// An app that was installed with a free Apple ID stops after 7 days. iOS puts the date into the app.
enum Install {
    static let ends: Date? = {
        guard let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"), let data = try? Data(contentsOf: url),
              let start = data.range(of: Data("<?xml".utf8)), let end = data.range(of: Data("</plist>".utf8), in: start.lowerBound..<data.endIndex),
              let plist = try? PropertyListSerialization.propertyList(from: data[start.lowerBound..<end.upperBound], format: nil) as? [String: Any] else { return nil }
        return plist["ExpirationDate"] as? Date
    }()
}
