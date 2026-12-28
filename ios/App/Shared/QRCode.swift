import CoreImage
import Foundation
import ImageIO
import Vision

/// Reads QR codes in a picture, on this phone. The picture never leaves it.
enum QRCode {
    static func read(_ picture: Data) -> [String] {
        guard let source = CGImageSourceCreateWithData(picture as CFData, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return [] }
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        try? VNImageRequestHandler(cgImage: image).perform([request])
        let seen = (request.results ?? []).compactMap(\.payloadStringValue)
        if !seen.isEmpty { return seen }
        // The older reader sometimes finds a dense code that Vision misses.
        let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
        return (detector?.features(in: CIImage(cgImage: image)) ?? []).compactMap { ($0 as? CIQRCodeFeature)?.messageString }
    }
}

/// One QR code from an authenticator app. It holds secrets: it is sent once, and never stored, logged or shown.
struct AccountCode: Hashable {
    let uri: String
    let accounts: Int
    /// Google Authenticator splits a long export over several QR codes.
    let batch: Int, part: Int, parts: Int

    init?(_ text: String) {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.lowercased().hasPrefix("otpauth://") { (uri, accounts, batch, part, parts) = (text, 1, 0, 0, 1); return }
        guard text.lowercased().hasPrefix("otpauth-migration://"), let start = text.range(of: "data=")?.upperBound else { return nil }
        var raw = (String(text[start...].prefix { $0 != "&" }).removingPercentEncoding ?? "").replacingOccurrences(of: " ", with: "+")
        raw += String(repeating: "=", count: (4 - raw.count % 4) % 4)
        guard let data = Data(base64Encoded: raw), let fields = AccountCode.fields([UInt8](data)) else { return nil }
        // MigrationPayload: 1 = an account (repeated), 3 = batch_size, 4 = batch_index, 5 = batch_id
        let number = { (key: Int) in fields.last { $0.key == key }?.number ?? 0 }
        (uri, accounts, batch, part, parts) = (text, fields.filter { $0.key == 1 }.count, number(5), number(4), max(1, number(3)))
        guard accounts > 0, parts <= 100 else { return nil }
    }

    /// The fields of a protobuf message, or nil if it is not one. Only the two kinds an export uses.
    private static func fields(_ data: [UInt8]) -> [(key: Int, number: Int)]? {
        var at = 0, out: [(Int, Int)] = []
        func varint() -> Int? {
            var value: UInt64 = 0, shift: UInt64 = 0
            while at < data.count, shift < 64 {
                let byte = data[at]; at += 1
                value |= UInt64(byte & 127) << shift; shift += 7
                if byte < 128 { return Int(truncatingIfNeeded: value) }
            }
            return nil
        }
        while at < data.count {
            guard let head = varint() else { return nil }
            switch head & 7 {
            case 0: guard let value = varint() else { return nil }; out.append((head >> 3, value))
            case 2: guard let size = varint(), size >= 0, size <= data.count - at else { return nil }; at += size; out.append((head >> 3, 0))
            default: return nil
            }
        }
        return out
    }
}

/// Keeps count of a split export. It remembers numbers only, not the codes.
struct Parts: Equatable {
    private var seen: [Int: (parts: Int, read: Set<Int>)] = [:]
    static func == (a: Parts, b: Parts) -> Bool { a.read == b.read && a.expected == b.expected }

    mutating func add(_ code: AccountCode) {
        guard code.parts > 1 else { return }
        seen[code.batch, default: (code.parts, [])].read.insert(code.part)
    }
    /// Over every export that is not complete yet.
    private var open: [(parts: Int, read: Set<Int>)] { seen.values.filter { $0.read.count < $0.parts } }
    var read: Int { open.reduce(0) { $0 + $1.read.count } }
    var expected: Int { open.reduce(0) { $0 + $1.parts } }
    var missing: Int { expected - read }
    /// "code 3", or "codes 2 and 3"
    var names: String {
        let left = open.flatMap { e in (0..<e.parts).filter { !e.read.contains($0) } }.map { $0 + 1 }.sorted()
        return (left.count == 1 ? "code " : "codes ") + left.map(String.init).formatted(.list(type: .and).locale(Locale(identifier: "en")))
    }
}
