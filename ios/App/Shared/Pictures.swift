import UIKit
import UniformTypeIdentifiers

extension NSItemProvider {
    /// The picture itself: from Photos it is a file, from the screenshot editor it can be an image in memory.
    func picture() async -> Data? {
        if hasItemConformingToTypeIdentifier(UTType.image.identifier) {
            let data: Data? = await withCheckedContinuation { done in
                _ = loadDataRepresentation(forTypeIdentifier: UTType.image.identifier) { data, _ in done.resume(returning: data) }
            }
            if let data { return data }
        }
        guard canLoadObject(ofClass: UIImage.self) else { return nil }
        return await withCheckedContinuation { done in
            _ = loadObject(ofClass: UIImage.self) { image, _ in done.resume(returning: (image as? UIImage)?.pngData()) }
        }
    }
}
