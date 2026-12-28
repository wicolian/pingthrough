import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Screenshot, Share, Pingthrough. The QR code is read here and the accounts go to the server at once.
final class ShareViewController: UIViewController {
    private let model = Import()

    override func viewDidLoad() {
        super.viewDidLoad()
        let host = UIHostingController(rootView: ShareScreen(model: model) { [weak self] in self?.extensionContext?.completeRequest(returningItems: nil) }.modifier(Dressed()))
        addChild(host); view.addSubview(host.view)
        host.view.frame = view.bounds; host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        host.didMove(toParent: self)
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        Task {
            var pictures: [Data] = []
            for provider in providers { if let data = await provider.picture() { pictures.append(data) } }
            if pictures.isEmpty { await model.take([]) } else { await model.read(pictures) }
        }
    }
}

private struct ShareScreen: View {
    let model: Import
    let close: () -> Void
    private var tube: Tube {
        switch model.state {
        case .done: model.here > 0 ? .in : .empty
        case .stopped: .empty
        default: .busy
        }
    }
    var body: some View {
        Page(tube: tube, top: 0.3, lift: 96) {
            VStack(alignment: .leading, spacing: 0) {
                AccountsWords(model: model, server: Phone.link?.name ?? "your server", after: model.here > 0 ? "Your agents can get these codes now. The screenshot holds your keys, so delete it." : nil)
            }.words().arrives(model.state.stage)
            if model.state == .done { Sheet { AccountsList(model: model) }.padding(.top, 14).fixedSize(horizontal: false, vertical: true).arrives(0) }
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 0) {
                if model.state == .stopped(.unreachable) { Button("Try again") { Task { await model.send() } }.buttonStyle(.main); Button("Close", action: close).buttonStyle(.plainText) }
                else if model.state == .stopped(.paused) { Button("Turn on and send") { Phone.paused = false; Task { await model.send() } }.buttonStyle(.main); Button("Close", action: close).buttonStyle(.plainText) }
                else if model.state.stage < 3 { Button("Close", action: close).buttonStyle(.plainText) }
                else { Button("Done", action: close).buttonStyle(.main) }
            }
            .padding(.horizontal, 24).padding(.vertical, 10)
            .background { ShareBar(sheet: model.state == .done) }
        }
    }
}

private struct ShareBar: View {
    let sheet: Bool
    @Environment(\.look) private var look
    var body: some View { (sheet ? look.sheet : look.sky).ignoresSafeArea() }
}
