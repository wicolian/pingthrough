import SwiftUI
import UniformTypeIdentifiers

/// Apple's own paste button. iOS asks no question, because the person tapped "Paste".
struct PasteControl: UIViewRepresentable {
    let types: [String]
    /// On the sky it looks like the text button next to it.
    var bare = false
    let paste: ([NSItemProvider]) -> Void
    @Environment(\.look) private var look

    final class Target: UIView {
        var take: ([NSItemProvider]) -> Void = { _ in }
        override func paste(itemProviders: [NSItemProvider]) { take(itemProviders) }
        override func canPaste(_ itemProviders: [NSItemProvider]) -> Bool { true }
    }
    final class Box: UIView { let target = Target(); var control: UIPasteControl?; var dark: Bool? }

    func makeUIView(context: Context) -> Box { let box = Box(); box.addSubview(box.target); return box }

    func updateUIView(_ box: Box, context: Context) {
        box.target.pasteConfiguration = UIPasteConfiguration(acceptableTypeIdentifiers: types)
        box.target.take = paste
        guard box.dark != look.dark else { return }
        box.dark = look.dark; box.control?.removeFromSuperview()
        let c = UIPasteControl.Configuration()
        c.cornerStyle = .capsule; c.displayMode = .labelOnly
        c.baseBackgroundColor = bare ? UIColor(look.sky) : look.dark ? UIColor(Color(hex: 0x2a4470)) : UIColor(Color(hex: 0xd0e8f3)); c.baseForegroundColor = UIColor(look.ink)
        let control = UIPasteControl(configuration: c)
        control.target = box.target; control.frame = box.bounds; control.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        box.addSubview(control); box.control = control
    }
}

extension [NSItemProvider] {
    func text() async -> String? {
        for provider in self where provider.canLoadObject(ofClass: NSString.self) {
            if let text = await withCheckedContinuation({ (done: CheckedContinuation<String?, Never>) in _ = provider.loadObject(ofClass: NSString.self) { t, _ in done.resume(returning: t as? String) } }) { return text }
        }
        for provider in self where provider.canLoadObject(ofClass: NSURL.self) {
            if let url = await withCheckedContinuation({ (done: CheckedContinuation<URL?, Never>) in _ = provider.loadObject(ofClass: NSURL.self) { u, _ in done.resume(returning: u as? URL) } }) { return url.absoluteString }
        }
        return nil
    }
    func pictures() async -> [Data] {
        var out: [Data] = []
        for provider in self { if let data = await provider.picture() { out.append(data) } }
        return out
    }
}
