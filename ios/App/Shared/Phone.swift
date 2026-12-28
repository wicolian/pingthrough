import Foundation
import Security

/// What the app, its Shortcuts actions and its Share sheet must all know: the link, and whether the person paused.
/// Both live in the Keychain, readable after the first unlock (a text can come while the phone is locked) and never in a backup.
enum Phone {
    static var link: Link? {
        get { read("link").flatMap { Link($0) } }
        set { write("link", newValue?.url.absoluteString) }
    }

    static var paused: Bool {
        get { read("paused") != nil }
        set { write("paused", newValue ? "yes" : nil) }
    }

    /// iOS keeps the Keychain when an app is deleted. A new install must not come up with an old link.
    static func forgetIfNew(_ defaults: UserDefaults = .standard) {
        guard !defaults.bool(forKey: "installed") else { return }
        link = nil; paused = false
        defaults.set(true, forKey: "installed")
    }

    private static func query(_ key: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "pingthrough", kSecAttrAccount: key]
    }

    private static func read(_ key: String) -> String? {
        var found: CFTypeRef?
        let wanted = query(key).merging([kSecReturnData: true, kSecMatchLimit: kSecMatchLimitOne]) { $1 }
        guard SecItemCopyMatching(wanted as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    private static func write(_ key: String, _ value: String?) {
        SecItemDelete(query(key) as CFDictionary)
        guard let value else { return }
        let item = query(key).merging([kSecValueData: Data(value.utf8), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 }
        SecItemAdd(item as CFDictionary, nil)
    }
}
