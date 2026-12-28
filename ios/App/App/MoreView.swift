import SwiftUI

struct MoreView: View {
    let model: Model
    @State private var asking = false
    @Environment(\.look) private var look

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text("Connected to \(model.name).").headline(34).padding(.horizontal, 24)
                if let link = model.link { Text(link.host).help().padding(.horizontal, 24).textSelection(.enabled) }
                Sheet {
                    go(.steps, "message.fill", .message, "Texts", "How Shortcuts hands them over")
                    go(.accounts, "qrcode", .yellow, "Authenticator accounts", "Copy them from a QR code")
                    go(.lockScreen, "lock.iphone", .soft, "Questions on the lock screen", "With the web app, on your Home Screen")
                    Button { asking = true } label: { Row(symbol: "xmark", title: "Disconnect", detail: "This phone forgets \(model.name)") }.buttonStyle(.plain)
                    VStack(alignment: .leading, spacing: 10) {
                        Text("What this app cannot do").onest(16.5, 600)
                        Text("iPhone lets no app read your texts or the notifications of other apps. Only your own Shortcuts automation can hand them over.")
                        Text("This app cannot ring when it is closed. It shows questions while it is open.")
                        if let end = Install.ends { Text("This install works until \(end.formatted(date: .complete, time: .omitted)). Install it again from your Mac before that. Nothing gets lost.") }
                    }
                    .onest(15, 450, height: 1.42).foregroundStyle(look.sub).fixedSize(horizontal: false, vertical: true).padding(.top, 18).padding(.bottom, 24)
                }.padding(.top, 24)
            }
            .containerRelativeFrame(.vertical, alignment: .top) { h, _ in h }
            .frame(minHeight: 0)
        }
        .scrollClipDisabled()
        .confirmationDialog("Disconnect from \(model.name)?", isPresented: $asking, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) { model.disconnect() }
        } message: { Text("This phone stops sending and forgets the link. To cut it off on the server too, run pingthrough remove there.") }
    }

    private func go(_ page: Model.Page, _ symbol: String, _ kind: Tile.Kind, _ title: String, _ detail: String) -> some View {
        Button { model.pages.append(page) } label: { Row(symbol: symbol, kind: kind, title: title, detail: detail, opens: true) }.buttonStyle(.plain)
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
                Text("Your own server does this with a web page. Open it in Safari, tap Share, then **Add to Home Screen**. Open it from there and turn on notifications.").help()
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
