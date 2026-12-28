import AVFoundation
import SwiftUI

/// The camera, for a QR code on another screen. It keeps looking until `found` says it is finished.
struct CameraView: View {
    enum Verdict { case finished, more(String), wrong(String) }
    let title: String
    let found: (String) -> Verdict
    @State private var allowed: Bool?
    @State private var said: String?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if allowed == true { Lens { look($0) }.ignoresSafeArea().accessibilityHidden(true) }
            VStack(alignment: .leading, spacing: 0) {
                HStack { Spacer(); Button { dismiss() } label: { Image(systemName: "xmark").font(.system(size: 17, weight: .semibold)).frame(width: 48, height: 48).background(.black.opacity(0.45), in: .circle) }.accessibilityLabel("Close") }
                Spacer()
                VStack(alignment: .leading, spacing: 0) {
                    Text(allowed == false ? "The camera is off for Pingthrough." : said ?? title).headline(30)
                    if allowed == false {
                        Text("Turn it on in Settings, or go back and use a screenshot or a link.").onest(17, 450, height: 1.42).opacity(0.85).padding(.top, 12)
                        Button("Open Settings") { openURL(URL(string: UIApplication.openSettingsURLString)!) }.buttonStyle(.main).padding(.top, 24)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 24).padding(.bottom, 24)
            .background(alignment: .bottom) { LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .top, endPoint: .bottom).frame(height: 320).ignoresSafeArea().allowsHitTesting(false) }
        }
        .foregroundStyle(.white).environment(\.look, .of(dark: true))
        .task { allowed = AVCaptureDevice.default(for: .video) == nil ? false : await AVCaptureDevice.requestAccess(for: .video) }
    }

    private func look(_ text: String) {
        switch found(text) {
        case .finished: dismiss()
        case .more(let words), .wrong(let words): if said != words { said = words; AccessibilityNotification.Announcement(words).post() }
        }
    }
}

private struct Lens: UIViewRepresentable {
    let found: (String) -> Void
    func makeCoordinator() -> Reader { Reader(found) }
    func makeUIView(context: Context) -> Preview { let view = Preview(); context.coordinator.start(view); return view }
    func updateUIView(_ view: Preview, context: Context) { context.coordinator.found = found }
    static func dismantleUIView(_ view: Preview, coordinator: Reader) { coordinator.stop() }

    final class Preview: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var video: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    final class Reader: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        var found: (String) -> Void
        private let session = AVCaptureSession(), queue = DispatchQueue(label: "camera")
        private var last = ""
        init(_ found: @escaping (String) -> Void) { self.found = found }
        func start(_ view: Preview) {
            view.video.session = session; view.video.videoGravity = .resizeAspectFill
            queue.async { [self] in
                guard let camera = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: camera), session.canAddInput(input) else { return }
                let output = AVCaptureMetadataOutput()
                session.addInput(input); session.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: .main); output.metadataObjectTypes = [.qr]
                session.startRunning()
            }
        }
        func stop() { queue.async { [session] in session.stopRunning() } }
        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            guard let text = objects.compactMap({ ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }).first, text != last else { return }
            last = text; found(text)
        }
    }
}
